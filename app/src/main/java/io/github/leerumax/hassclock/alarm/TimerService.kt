package io.github.leerumax.hassclock.alarm

import io.github.leerumax.hassclock.compat.Compat
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import io.github.leerumax.hassclock.MainActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaButtonListener
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.ha.VoiceAnnouncer
import io.github.leerumax.hassclock.model.ButtonPressAction
import io.github.leerumax.hassclock.model.TimerItem
import io.github.leerumax.hassclock.util.LocaleHelper
import java.util.concurrent.Executors

/**
 * Keeps multiple countdown timers accurate in the background.
 * When a timer finishes, announces it on the user's current room speaker via Home Assistant / voice webhook
 * (if enabled & reachable), automatically falling back to the phone alarm tone if silent/away.
 */
class TimerService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var player: MediaPlayer? = null
    private var fallbackTone: ToneGenerator? = null
    private var fallbackBeepRunnable: Runnable? = null
    private var buttonListener: HaButtonListener? = null
    private val announcedTimerIds = mutableSetOf<String>()
    private val spokenSuccessfullyIds = mutableSetOf<String>()

    private val tick = object : Runnable {
        override fun run() {
            val store = ClockStore.get(this@TimerService)
            val now = System.currentTimeMillis()
            var anyRunning = false
            var anyRinging = false
            var changed = false
            val newlyFinished = mutableListOf<TimerItem>()

            val next = store.current.timers.map { t ->
                if (t.running && !t.ringing) {
                    val rem = t.endEpochMs - now
                    if (rem <= 0L) {
                        changed = true
                        anyRinging = true
                        val finished = t.copy(running = false, remainingMs = 0L, ringing = true, voiceAnnounced = false)
                        newlyFinished += finished
                        finished
                    } else {
                        anyRunning = true
                        t
                    }
                } else {
                    if (t.ringing) anyRinging = true
                    t
                }
            }
            if (changed) {
                store.updateTimers { next }
                HassClockBridge.pushEventDebounced(this@TimerService, "sync")
            }

            // Trigger Home Assistant / voice webhook speaker announcement for newly finished timers
            val voiceCfg = store.current.voiceConfig
            val haCfg = store.current.haConfig
            for (fin in newlyFinished) {
                if (fin.announceViaVoice && voiceCfg.isReady && announcedTimerIds.add(fin.id)) {
                    val durText = formatSpokenDuration(this@TimerService, fin.totalMs / 1000L)
                    val text = VoiceAnnouncer.formatTimerMessage(this@TimerService, fin.label, durText)
                    io.execute {
                        val res = VoiceAnnouncer.announce(haCfg, voiceCfg, text, store.current.haCache)
                        handler.post {
                            if (res.spoken) {
                                spokenSuccessfullyIds.add(fin.id)
                                store.updateTimers { list ->
                                    list.map { if (it.id == fin.id) it.copy(voiceAnnounced = true) else it }
                                }
                                if (voiceCfg.silencePhoneWhenSpoken) {
                                    // Keep notification visible, silence phone ringtone if all ringing timers were spoken
                                    val stillNeedPhoneSound = store.current.timers.any { it.ringing && it.id !in spokenSuccessfullyIds }
                                    if (!stillNeedPhoneSound) stopTimerSound()
                                }
                            } else {
                                // Voice router couldn't speak (e.g., away from home or sleeping) -> play on phone
                                if (store.current.timers.any { it.id == fin.id && it.ringing }) {
                                    startTimerSound()
                                }
                            }
                        }
                    }
                } else if (!fin.announceViaVoice || !voiceCfg.isReady) {
                    startTimerSound()
                }
            }

            val ringingIds = next.filter { it.ringing }.map { it.id }.toSet()
            announcedTimerIds.retainAll(ringingIds)
            spokenSuccessfullyIds.retainAll(ringingIds)

            if (anyRinging) {
                val needPhoneTone = next.any { t ->
                    t.ringing && (!t.announceViaVoice || !voiceCfg.isReady || (!voiceCfg.silencePhoneWhenSpoken) || (t.id !in announcedTimerIds && t.id !in spokenSuccessfullyIds))
                }
                if (needPhoneTone) startTimerSound()
                startButtonListenerIfNeeded(store)
            } else {
                announcedTimerIds.clear()
                spokenSuccessfullyIds.clear()
                stopTimerSound()
                stopButtonListener()
            }

            if (!anyRunning && !anyRinging) {
                Compat.stopForegroundRemove(this@TimerService)
                stopSelf()
                return
            }

            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(next, now, anyRinging))
            handler.postDelayed(this, 500L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels()
        when (intent?.action) {
            ACTION_STOP_RINGING -> {
                val store = ClockStore.get(this)
                store.updateTimers { list ->
                    list.map { if (it.ringing) it.copy(ringing = false, remainingMs = it.totalMs, running = false, voiceAnnounced = false) else it }
                }
                announcedTimerIds.clear()
                spokenSuccessfullyIds.clear()
                stopTimerSound()
                HassClockBridge.pushEventDebounced(this, "sync")
            }
            ACTION_ADD_MINUTE -> {
                val now = System.currentTimeMillis()
                val store = ClockStore.get(this)
                store.updateTimers { list ->
                    list.map {
                        if (it.ringing) {
                            announcedTimerIds.remove(it.id)
                            spokenSuccessfullyIds.remove(it.id)
                            it.copy(ringing = false, running = true, remainingMs = 60_000L, endEpochMs = now + 60_000L, voiceAnnounced = false)
                        } else it
                    }
                }
                stopTimerSound()
                HassClockBridge.pushEventDebounced(this, "sync")
            }
        }
        val timers = ClockStore.get(this).current.timers
        val anyRinging = timers.any { it.ringing }
        startForeground(NOTIF_ID, buildNotification(timers, System.currentTimeMillis(), anyRinging))
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    private fun startTimerSound() {
        if (player != null || fallbackTone != null) return
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val started = uri != null && runCatching {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(applicationContext, uri)
                isLooping = true
                prepare()
                start()
            }
            true
        }.getOrDefault(false)
        if (!started) {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_ALARM, 90)
                fallbackTone = tg
                val r = object : Runnable {
                    override fun run() {
                        if (fallbackTone !== tg) return
                        runCatching { tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600) }
                        handler.postDelayed(this, 1000L)
                    }
                }
                fallbackBeepRunnable = r
                handler.post(r)
            }
        }
    }

    private fun stopTimerSound() {
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        fallbackBeepRunnable?.let { handler.removeCallbacks(it) }
        fallbackBeepRunnable = null
        runCatching { fallbackTone?.release() }
        fallbackTone = null
    }

    private fun startButtonListenerIfNeeded(store: ClockStore) {
        if (buttonListener != null) return
        val btnCfg = store.current.settings.buttonConfig
        val haCfg = store.current.haConfig
        if (!btnCfg.enabled || !btnCfg.controlTimers || !haCfg.isConfigured) return
        buttonListener = HaButtonListener(haCfg, btnCfg) { action ->
            handler.post {
                when (action) {
                    ButtonPressAction.SNOOZE_SHORT -> {
                        startService(Intent(this, TimerService::class.java).apply { this.action = ACTION_ADD_MINUTE })
                    }
                    ButtonPressAction.DISMISS, ButtonPressAction.SNOOZE -> {
                        startService(Intent(this, TimerService::class.java).apply { this.action = ACTION_STOP_RINGING })
                    }
                    ButtonPressAction.OFF -> Unit
                }
            }
        }.also { it.start() }
    }

    private fun stopButtonListener() {
        buttonListener?.stop()
        buttonListener = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        stopTimerSound()
        stopButtonListener()
        super.onDestroy()
    }

    private fun ensureChannels() {
        val lctx = LocaleHelper.localizedContext(this)
        Compat.createChannel(this) {
            NotificationChannel(CHANNEL_RUNNING, lctx.getString(R.string.notif_channel_timers_running), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
            }
        }
        Compat.createChannel(this) {
            NotificationChannel(CHANNEL_RINGING, lctx.getString(R.string.notif_channel_timers_ringing), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                setBypassDnd(true)
            }
        }
    }

    private fun buildNotification(timers: List<TimerItem>, now: Long, ringing: Boolean): Notification {
        val lctx = LocaleHelper.localizedContext(this)
        val openPi = PendingIntent.getActivity(
            this, 7300,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_OPEN_TAB, 2)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val ch = if (ringing) CHANNEL_RINGING else CHANNEL_RUNNING
        val b = Compat.notificationBuilder(
            this, ch,
            if (ringing) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW,
        )
            .setSmallIcon(R.drawable.ic_notif_alarm)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openPi)

        if (ringing) {
            val done = timers.firstOrNull { it.ringing }
            val stopPi = PendingIntent.getService(
                this, 7301,
                Intent(this, TimerService::class.java).apply { action = ACTION_STOP_RINGING },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val addPi = PendingIntent.getService(
                this, 7302,
                Intent(this, TimerService::class.java).apply { action = ACTION_ADD_MINUTE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val detail = if (done?.voiceAnnounced == true) {
                lctx.getString(R.string.notif_timer_announced)
            } else {
                "00:00"
            }
            val fallbackTitle = lctx.getString(R.string.notif_timer_finished)
            b.setContentTitle(done?.label?.ifBlank { fallbackTitle } ?: fallbackTitle)
                .setContentText(detail)
                .setCategory(Notification.CATEGORY_ALARM)
                .addAction(Compat.action(lctx.getString(R.string.common_stop), stopPi))
                .addAction(Compat.action(lctx.getString(R.string.notif_action_add_min), addPi))
        } else {
            val soonest = timers.filter { it.running }.minByOrNull { it.endEpochMs }
            val remSec = ((soonest?.currentRemainingMs(now) ?: 0L) + 999L) / 1000L
            b.setContentTitle(soonest?.label?.ifBlank { lctx.getString(R.string.notif_timer_single) } ?: lctx.getString(R.string.tab_timers))
                .setContentText(formatDuration(remSec))
        }
        return b.build()
    }

    companion object {
        const val CHANNEL_RUNNING = "hassclock_timers_running"
        const val CHANNEL_RINGING = "hassclock_timers_ringing"
        const val NOTIF_ID = 4301
        const val ACTION_SYNC = "io.github.leerumax.hassclock.timer.SYNC"
        const val ACTION_STOP_RINGING = "io.github.leerumax.hassclock.timer.STOP"
        const val ACTION_ADD_MINUTE = "io.github.leerumax.hassclock.timer.ADD_MIN"

        fun sync(context: Context) {
            val appCtx = context.applicationContext
            val timers = ClockStore.get(appCtx).current.timers
            if (timers.any { it.running || it.ringing }) {
                Compat.startForegroundService(appCtx, Intent(appCtx, TimerService::class.java).apply { action = ACTION_SYNC })
            } else {
                appCtx.stopService(Intent(appCtx, TimerService::class.java))
            }
        }

        fun formatDuration(totalSeconds: Long): String {
            val s = totalSeconds.coerceAtLeast(0L)
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
        }

        fun formatSpokenDuration(totalSeconds: Long): String {
            val s = totalSeconds.coerceAtLeast(1L)
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return buildList {
                if (h > 0) add("$h ${if (h == 1L) "hour" else "hours"}")
                if (m > 0) add("$m ${if (m == 1L) "minute" else "minutes"}")
                if (sec > 0 && h == 0L) add("$sec ${if (sec == 1L) "second" else "seconds"}")
            }.joinToString(" ")
        }

        fun formatSpokenDuration(context: Context, totalSeconds: Long): String {
            val res = LocaleHelper.localizedContext(context).resources
            val s = totalSeconds.coerceAtLeast(1L)
            val h = (s / 3600).toInt()
            val m = ((s % 3600) / 60).toInt()
            val sec = (s % 60).toInt()
            return buildList {
                if (h > 0) add(res.getQuantityString(R.plurals.spoken_hours, h, h))
                if (m > 0) add(res.getQuantityString(R.plurals.spoken_minutes, m, m))
                if (sec > 0 && h == 0) add(res.getQuantityString(R.plurals.spoken_seconds, sec, sec))
            }.joinToString(" ")
        }
    }
}
