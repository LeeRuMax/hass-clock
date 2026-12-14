package io.github.leerumax.hassclock.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.HaLight
import io.github.leerumax.hassclock.util.LocaleHelper
import io.github.leerumax.hassclock.util.NetworkWakeHelper
import java.util.concurrent.Executors

/**
 * Gradually fades chosen Home Assistant lights up over [Alarm.wakeUpDurationMinutes] using
 * a smooth sunrise gamma curve and optional warm-to-daylight Kelvin ramp.
 */
class WakeUpLightService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val alarmId = intent?.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID) ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        val store = ClockStore.get(this)
        val alarm = store.findAlarm(alarmId)
        val haCfg = store.current.haConfig
        if (alarm == null || !alarm.enabled || !alarm.wakeUpLightEnabled || !haCfg.isConfigured) {
            stopSelf()
            return START_NOT_STICKY
        }
        val initialLights = store.current.haCache.resolveLightObjects(alarm.wakeUpAreaIds, alarm.wakeUpLightEntityIds)
        if (initialLights.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        cancelled = false
        handler.removeCallbacksAndMessages(null)
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification(alarm, 0))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HassClock:WakeUpLight").apply {
            acquire((alarm.wakeUpDurationMinutes + 2) * 60_000L)
        }
        NetworkWakeHelper.releaseQuietly(wifiLock)
        wifiLock = NetworkWakeHelper.acquireWifiLock(this, "HassClock:WakeUpLightWifi")

        val totalSeconds = (alarm.wakeUpDurationMinutes * 60).coerceAtLeast(60)
        val stepIntervalSec = 30
        val totalSteps = (totalSeconds / stepIntervalSec).coerceAtLeast(2)
        val settings = store.current.settings
        val requireHome = alarm.wakeUpOnlyOnLocalHa || settings.homeOnlyExternalSpeakers
        var activeLights: List<HaLight> = initialLights

        fun runStep(step: Int) {
            if (cancelled) return
            val progress = (step.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f)
            val pct = ClockMath.sunriseBrightnessPct(progress, alarm.wakeUpTargetBrightnessPct, minPct = 1)
            val rgb = ClockMath.sunriseRgb(progress)
            val kelvin = if (alarm.wakeUpWarmToCool) {
                ClockMath.sunriseKelvin(progress, alarm.wakeUpStartKelvin, alarm.wakeUpEndKelvin)
            } else {
                null
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(alarm, pct))

            val stepLights = activeLights
            io.execute {
                val ok = HaClient.setWakeUpLights(
                    config = haCfg,
                    lights = stepLights,
                    brightnessPct = pct,
                    transitionSec = if (step == 0) 2 else stepIntervalSec,
                    rgbColor = rgb,
                    kelvin = kelvin,
                    allowExternal = !requireHome,
                )
                // If step 0 cannot reach local HA (e.g., user is away from home), abort cleanly
                if (!ok && step == 0 && requireHome) {
                    handler.post {
                        cancelled = true
                        stopSelf()
                    }
                }
            }

            if (step < totalSteps) {
                handler.postDelayed({ runStep(step + 1) }, stepIntervalSec * 1000L)
            } else {
                handler.postDelayed({ stopSelf() }, 5_000L)
            }
        }

        // Pre-flight guard: check HA auto-skip condition, home presence, and refresh legacy light capabilities
        io.execute {
            val shouldSkip = alarm.skipConditionEntityId.isNotBlank() &&
                alarm.skipConditionValue.isNotBlank() &&
                HaClient.evaluateConditionMatches(haCfg, alarm.skipConditionEntityId, alarm.skipConditionValue)
            val atHome = !requireHome || HaClient.isUserAtHome(haCfg, settings.personEntityId, homeOnlyExternal = true)
            val hydrated = if (!cancelled && !shouldSkip && atHome) {
                initialLights.map { light ->
                    HaClient.refreshLightCapabilities(haCfg, light, allowExternal = !requireHome)
                }
            } else {
                initialLights
            }
            handler.post {
                if (cancelled || shouldSkip || !atHome) {
                    cancelled = true
                    stopSelf()
                } else {
                    activeLights = hydrated
                    runStep(0)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        stopSelf()
    }

    override fun onDestroy() {
        cancelled = true
        handler.removeCallbacksAndMessages(null)
        NetworkWakeHelper.releaseQuietly(wifiLock)
        wifiLock = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        val lctx = LocaleHelper.localizedContext(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, lctx.getString(R.string.notif_channel_wakeup), NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(alarm: Alarm, currentPct: Int): Notification {
        val lctx = LocaleHelper.localizedContext(this)
        val cancelPi = PendingIntent.getBroadcast(
            this, 7201,
            Intent(this, AlarmReceiver::class.java).apply { action = AlarmScheduler.ACTION_CANCEL_WAKEUP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = lctx.getString(R.string.notif_wakeup_title, alarm.formattedTime())
        val text = lctx.getString(R.string.notif_wakeup_progress, alarm.wakeUpTargetBrightnessPct, currentPct)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setProgress(100, currentPct, false)
            .addAction(Notification.Action.Builder(null, lctx.getString(R.string.notif_action_cancel), cancelPi).build())
            .build()
    }

    companion object {
        const val CHANNEL_ID = "hassclock_wakeup_light"
        const val NOTIF_ID = 4201
        const val ACTION_START = "io.github.leerumax.hassclock.svc.WAKEUP_START"
    }
}
