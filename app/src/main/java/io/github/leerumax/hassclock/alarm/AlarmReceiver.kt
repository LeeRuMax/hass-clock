package io.github.leerumax.hassclock.alarm

import io.github.leerumax.hassclock.compat.Compat
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.leerumax.hassclock.MainActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.sleep.SleepModeController
import io.github.leerumax.hassclock.util.LocaleHelper
import io.github.leerumax.hassclock.util.NetworkWakeHelper
import io.github.leerumax.hassclock.widget.ClockWidgets
import java.util.concurrent.Executors

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appCtx = context.applicationContext
        val alarmId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID) ?: ""

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> {
                AlarmScheduler.rescheduleAll(appCtx)
                ClockWidgets.updateAll(appCtx)
            }

            AlarmScheduler.ACTION_PRE_ALARM -> {
                if (alarmId.isEmpty()) return
                val store = ClockStore.get(appCtx)
                val alarm = store.findAlarm(alarmId) ?: return
                if (!alarm.enabled) return
                val haCfg = store.current.haConfig
                if (alarm.skipConditionEntityId.isNotBlank() && alarm.skipConditionValue.isNotBlank() && haCfg.isConfigured) {
                    val pending = goAsync()
                    io.execute {
                        try {
                            val shouldSkip = HaClient.evaluateConditionMatches(haCfg, alarm.skipConditionEntityId, alarm.skipConditionValue)
                            if (!shouldSkip) {
                                showPreAlarmNotification(appCtx, alarm)
                                HassClockBridge.pushEventBlocking(appCtx, "pre_alarm", alarm.id)
                            }
                        } finally {
                            pending.finish()
                        }
                    }
                } else {
                    showPreAlarmNotification(appCtx, alarm)
                    HassClockBridge.pushEvent(appCtx, "pre_alarm", alarm.id)
                }
            }

            AlarmScheduler.ACTION_COMPANION_SYNC -> {
                val pending = goAsync()
                io.execute {
                    try {
                        HassClockBridge.pushEventBlocking(appCtx, "sync")
                    } finally {
                        pending.finish()
                    }
                }
            }

            AlarmScheduler.ACTION_NET_WARMUP,
            AlarmScheduler.ACTION_WAKEUP_NET_WARMUP -> {
                val store = ClockStore.get(appCtx)
                val haCfg = store.current.haConfig
                val alarm = if (alarmId.isNotEmpty()) store.findAlarm(alarmId) else null
                if ((alarm == null || alarm.enabled) && haCfg.isConfigured) {
                    val pending = goAsync()
                    io.execute {
                        try {
                            NetworkWakeHelper.warmUpForHa(appCtx, haCfg)
                        } finally {
                            pending.finish()
                        }
                    }
                }
            }

            AlarmScheduler.ACTION_SKIP_NEXT_ALARM -> {
                if (alarmId.isEmpty()) return
                AlarmScheduler.skipNextOccurrence(appCtx, alarmId)
            }

            AlarmScheduler.ACTION_ALARM_TRIGGER,
            AlarmScheduler.ACTION_SNOOZE_TRIGGER -> {
                if (alarmId.isEmpty()) return
                val svc = Intent(appCtx, AlarmService::class.java).apply {
                    this.action = AlarmService.ACTION_START
                    putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
                    putExtra(AlarmScheduler.EXTRA_SNOOZE_COUNT, intent.getIntExtra(AlarmScheduler.EXTRA_SNOOZE_COUNT, 0))
                }
                Compat.startWakefulService(appCtx, svc, "AlarmTrigger")
            }

            AlarmScheduler.ACTION_STOP_ALARM -> {
                val svc = Intent(appCtx, AlarmService::class.java).apply {
                    this.action = AlarmService.ACTION_DISMISS
                    putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
                }
                appCtx.startService(svc)
            }

            AlarmScheduler.ACTION_SNOOZE_ALARM -> {
                val svc = Intent(appCtx, AlarmService::class.java).apply {
                    this.action = AlarmService.ACTION_SNOOZE
                    putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
                }
                appCtx.startService(svc)
            }

            AlarmScheduler.ACTION_SNOOZE_SHORT_ALARM -> {
                val svc = Intent(appCtx, AlarmService::class.java).apply {
                    this.action = AlarmService.ACTION_SNOOZE_SHORT
                    putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
                }
                appCtx.startService(svc)
            }

            AlarmScheduler.ACTION_WAKEUP_LIGHT -> {
                if (alarmId.isEmpty()) return
                val svc = Intent(appCtx, WakeUpLightService::class.java).apply {
                    this.action = WakeUpLightService.ACTION_START
                    putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
                }
                Compat.startWakefulService(appCtx, svc, "WakeUpTrigger")
            }

            AlarmScheduler.ACTION_CANCEL_WAKEUP -> {
                appCtx.stopService(Intent(appCtx, WakeUpLightService::class.java))
            }

            AlarmScheduler.ACTION_BEDTIME_START -> {
                SleepModeController.setSleepMode(appCtx, enable = true, runHaActions = true)
                AlarmScheduler.rescheduleAll(appCtx)
            }

            AlarmScheduler.ACTION_BEDTIME_END -> {
                SleepModeController.setSleepMode(appCtx, enable = false, runHaActions = true)
                AlarmScheduler.rescheduleAll(appCtx)
            }

            AlarmScheduler.ACTION_TOGGLE_SLEEP_MODE -> {
                val nowActive = SleepModeController.isEffectiveSleepModeActive(
                    appCtx,
                    ClockStore.get(appCtx).current.bedtime,
                )
                SleepModeController.setSleepMode(appCtx, enable = !nowActive, runHaActions = true)
            }
        }
    }

    private fun showPreAlarmNotification(context: Context, alarm: Alarm) {
        val lctx = LocaleHelper.localizedContext(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Compat.createChannel(context) {
            NotificationChannel(
                AlarmScheduler.PRE_ALARM_CHANNEL_ID,
                lctx.getString(R.string.notif_channel_pre_alarm),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setSound(null, null)
                enableVibration(false)
            }
        }
        val openPi = PendingIntent.getActivity(
            context,
            AlarmScheduler.preAlarmNotifId(alarm.id) + 1000,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val skipPi = PendingIntent.getBroadcast(
            context,
            AlarmScheduler.preAlarmNotifId(alarm.id) + 2000,
            Intent(context, AlarmReceiver::class.java).apply {
                action = AlarmScheduler.ACTION_SKIP_NEXT_ALARM
                putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = lctx.getString(R.string.notif_pre_alarm_title, alarm.formattedTime())
        val text = alarm.label.ifBlank {
            alarm.speakerDisplayName(lctx.getString(R.string.common_phone))
        }
        val notif = Compat.notificationBuilder(context, AlarmScheduler.PRE_ALARM_CHANNEL_ID, NotificationManager.IMPORTANCE_LOW)
            .setSmallIcon(R.drawable.ic_notif_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .addAction(Compat.action(lctx.getString(R.string.notif_action_skip), skipPi))
            .build()
        runCatching { nm.notify(AlarmScheduler.preAlarmNotifId(alarm.id), notif) }
    }

    companion object {
        private val io = Executors.newSingleThreadExecutor()
    }
}
