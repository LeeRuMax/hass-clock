package io.github.leerumax.hassclock.alarm

import io.github.leerumax.hassclock.compat.Compat
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.leerumax.hassclock.MainActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.BedtimeConfig
import io.github.leerumax.hassclock.util.LocaleHelper
import io.github.leerumax.hassclock.widget.ClockWidgets
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

data class ScheduledAlarm(val alarm: Alarm, val triggerMillis: Long)

object AlarmScheduler {

    const val ACTION_ALARM_TRIGGER = "io.github.leerumax.hassclock.ACTION_ALARM_TRIGGER"
    const val ACTION_PRE_ALARM = "io.github.leerumax.hassclock.ACTION_PRE_ALARM"
    const val ACTION_SKIP_NEXT_ALARM = "io.github.leerumax.hassclock.ACTION_SKIP_NEXT_ALARM"
    const val ACTION_SNOOZE_SHORT_ALARM = "io.github.leerumax.hassclock.ACTION_SNOOZE_SHORT_ALARM"
    const val ACTION_WAKEUP_LIGHT = "io.github.leerumax.hassclock.ACTION_WAKEUP_LIGHT"
    const val ACTION_BEDTIME_START = "io.github.leerumax.hassclock.ACTION_BEDTIME_START"
    const val ACTION_BEDTIME_END = "io.github.leerumax.hassclock.ACTION_BEDTIME_END"
    const val ACTION_SNOOZE_TRIGGER = "io.github.leerumax.hassclock.ACTION_SNOOZE_TRIGGER"
    const val ACTION_TOGGLE_SLEEP_MODE = "io.github.leerumax.hassclock.ACTION_TOGGLE_SLEEP_MODE"
    const val ACTION_STOP_ALARM = "io.github.leerumax.hassclock.ACTION_STOP_ALARM"
    const val ACTION_SNOOZE_ALARM = "io.github.leerumax.hassclock.ACTION_SNOOZE_ALARM"
    const val ACTION_CANCEL_WAKEUP = "io.github.leerumax.hassclock.ACTION_CANCEL_WAKEUP"
    const val ACTION_COMPANION_SYNC = "io.github.leerumax.hassclock.ACTION_COMPANION_SYNC"
    const val ACTION_NET_WARMUP = "io.github.leerumax.hassclock.ACTION_NET_WARMUP"
    const val ACTION_WAKEUP_NET_WARMUP = "io.github.leerumax.hassclock.ACTION_WAKEUP_NET_WARMUP"
    const val EXTRA_ALARM_ID = "alarm_id"
    const val EXTRA_SNOOZE_COUNT = "snooze_count"
    const val PRE_ALARM_CHANNEL_ID = "hassclock_pre_alarm"

    private val syncExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var lastSyncedSignature: String = ""

    /** Pure scheduling calculation (unit-tested). */
    fun computeNextTriggerMillis(
        hour: Int,
        minute: Int,
        repeatDays: Set<Int>,
        now: ZonedDateTime = ZonedDateTime.now(),
        skipUntilEpochMs: Long = 0L,
    ): Long {
        val nowMs = now.toInstant().toEpochMilli()
        val effectiveNow = if (skipUntilEpochMs > nowMs) {
            Instant.ofEpochMilli(skipUntilEpochMs).atZone(now.zone)
        } else {
            now
        }
        var candidate = effectiveNow.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!candidate.isAfter(effectiveNow)) {
            candidate = candidate.plusDays(1)
        }
        if (repeatDays.isEmpty()) {
            return candidate.toInstant().toEpochMilli()
        }
        for (i in 0..7) {
            val d = candidate.plusDays(i.toLong())
            if (d.dayOfWeek.value in repeatDays) {
                return d.toInstant().toEpochMilli()
            }
        }
        return candidate.toInstant().toEpochMilli()
    }

    fun findNextAlarm(
        alarms: List<Alarm>,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): ScheduledAlarm? {
        return alarms
            .filter { it.enabled }
            .map { a -> ScheduledAlarm(a, computeNextTriggerMillis(a.hour, a.minute, a.repeatDays, now, a.skipUntilEpochMs)) }
            .minByOrNull { it.triggerMillis }
    }

    fun preAlarmNotifId(alarmId: String): Int = 4600 + ((alarmId.hashCode() and 0x7FFFFFFF) % 400)

    fun cancelPreAlarmNotification(context: Context, alarmId: String) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(preAlarmNotifId(alarmId))
        }
    }

    fun skipNextOccurrence(context: Context, alarmId: String) {
        val appCtx = context.applicationContext
        val store = ClockStore.get(appCtx)
        val alarm = store.findAlarm(alarmId) ?: return
        cancelPreAlarmNotification(appCtx, alarmId)
        appCtx.stopService(Intent(appCtx, WakeUpLightService::class.java))
        if (alarm.repeatDays.isEmpty()) {
            store.upsertAlarm(alarm.copy(enabled = false, skipUntilEpochMs = 0L))
        } else {
            val now = ZonedDateTime.now()
            val nextMs = computeNextTriggerMillis(alarm.hour, alarm.minute, alarm.repeatDays, now, 0L)
            store.upsertAlarm(alarm.copy(skipUntilEpochMs = nextMs))
        }
        rescheduleAll(appCtx)
    }

    fun clearSkip(context: Context, alarmId: String) {
        val appCtx = context.applicationContext
        val store = ClockStore.get(appCtx)
        val alarm = store.findAlarm(alarmId) ?: return
        store.upsertAlarm(alarm.copy(skipUntilEpochMs = 0L))
        rescheduleAll(appCtx)
    }

    fun formatWidgetAlarmLabel(triggerMillis: Long, locale: Locale = Locale.getDefault(), zone: ZoneId = ZoneId.systemDefault()): String {
        val dt = Instant.ofEpochMilli(triggerMillis).atZone(zone)
        val dayFmt = DateTimeFormatter.ofPattern("EEE", locale)
        val day = dt.format(dayFmt).trimEnd('.').lowercase(locale)
        return "$day %02d:%02d".format(dt.hour, dt.minute)
    }

    fun formatTimeUntil(triggerMillis: Long, nowMillis: Long = System.currentTimeMillis(), dutch: Boolean = false): String {
        val diffMin = ((triggerMillis - nowMillis).coerceAtLeast(0L) + 59_999L) / 60_000L
        val days = diffMin / (24 * 60)
        val hours = (diffMin % (24 * 60)) / 60
        val mins = diffMin % 60
        return if (dutch) {
            when {
                days > 0 -> "${days} d ${hours} u ${mins} min"
                hours > 0 -> "${hours} u ${mins} min"
                else -> "${mins} min"
            }
        } else {
            when {
                days > 0 -> "${days}d ${hours}h ${mins}m"
                hours > 0 -> "${hours}h ${mins}m"
                else -> "${mins}m"
            }
        }
    }

    fun formatTimeUntil(context: Context, triggerMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val lctx = LocaleHelper.localizedContext(context)
        val diffMin = ((triggerMillis - nowMillis).coerceAtLeast(0L) + 59_999L) / 60_000L
        val days = (diffMin / (24 * 60)).toInt()
        val hours = ((diffMin % (24 * 60)) / 60).toInt()
        val mins = (diffMin % 60).toInt()
        return when {
            days > 0 -> lctx.getString(R.string.time_until_days_hours_mins, days, hours, mins)
            hours > 0 -> lctx.getString(R.string.time_until_hours_mins, hours, mins)
            else -> lctx.getString(R.string.time_until_mins, mins)
        }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.canScheduleExactAlarms() else true
    }

    fun rescheduleAll(context: Context, skipBridgeSync: Boolean = false) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val store = ClockStore.get(appCtx)
        val now = ZonedDateTime.now()
        val nowMs = now.toInstant().toEpochMilli()
        val settings = store.current.settings

        // Clear any expired 1x skips cleanly
        val expiredSkips = store.current.alarms.filter { it.skipUntilEpochMs in 1L..nowMs }
        for (a in expiredSkips) {
            store.upsertAlarm(a.copy(skipUntilEpochMs = 0L))
        }

        // Cancel & reschedule all alarms, wake-up lights, pre-alarm notifications, and 60s HA Wi-Fi warmups
        val haConfigured = store.current.haConfig.isConfigured && store.current.haConfig.localUrls().isNotEmpty()
        for (alarm in store.current.alarms) {
            cancelAlarm(appCtx, am, alarm.id)
            if (alarm.enabled) {
                val triggerMs = computeNextTriggerMillis(alarm.hour, alarm.minute, alarm.repeatDays, now, alarm.skipUntilEpochMs)
                scheduleExactAlarmClock(appCtx, am, alarm.id, triggerMs)
                val hasWakeLight = alarm.wakeUpLightEnabled && (alarm.wakeUpAreaIds.isNotEmpty() || alarm.wakeUpLightEntityIds.isNotEmpty())
                val wakeMs = if (hasWakeLight) triggerMs - alarm.wakeUpDurationMinutes * 60_000L else triggerMs
                if (hasWakeLight && wakeMs > nowMs + 5_000L) {
                    schedulePreAlarm(appCtx, am, ACTION_WAKEUP_LIGHT, alarm.id, wakeMs)
                    if (haConfigured && wakeMs - 60_000L > nowMs + 5_000L) {
                        schedulePreAlarm(appCtx, am, ACTION_WAKEUP_NET_WARMUP, alarm.id, wakeMs - 60_000L)
                    }
                }
                val needsHaAtRing = haConfigured && (
                    alarm.speakerType != io.github.leerumax.hassclock.model.SpeakerType.PHONE ||
                        alarm.haActionsOnRing.isNotEmpty() ||
                        alarm.haActionsOnDismiss.isNotEmpty() ||
                        alarm.skipConditionEntityId.isNotBlank() ||
                        settings.buttonConfig.enabled
                    )
                if (needsHaAtRing && triggerMs - 60_000L > nowMs + 5_000L) {
                    schedulePreAlarm(appCtx, am, ACTION_NET_WARMUP, alarm.id, triggerMs - 60_000L)
                }
                val preMin = if (alarm.preAlarmMinutes >= 0) alarm.preAlarmMinutes else settings.preAlarmMinutes
                if (preMin > 0) {
                    val preMs = minOf(
                        triggerMs - preMin * 60_000L,
                        if (hasWakeLight) wakeMs - 5 * 60_000L else Long.MAX_VALUE,
                    )
                    if (preMs > nowMs + 5_000L) {
                        schedulePreAlarm(appCtx, am, ACTION_PRE_ALARM, alarm.id, preMs)
                    }
                }
            }
        }

        // Bedtime start & end alarms
        scheduleBedtime(appCtx, am, store.current.bedtime, now)

        // Refresh Home Screen widgets immediately
        ClockWidgets.updateAll(appCtx)

        // Direct Next Alarm sync to Home Assistant (input_datetime + bidirectional companion webhook)
        val syncEntity = settings.nextAlarmSyncEntityId.trim()
        val syncWebhook = settings.nextAlarmWebhookUrl.trim()
        val next = findNextAlarm(store.current.alarms, now)
        if (syncEntity.isNotBlank()) {
            val sig = "$syncEntity|${next?.alarm?.id.orEmpty()}|${next?.triggerMillis ?: 0L}"
            if (sig != lastSyncedSignature) {
                lastSyncedSignature = sig
                val haCfg = store.current.haConfig
                syncExecutor.execute {
                    HaClient.pushNextAlarm(haCfg, syncEntity, "", next?.triggerMillis, next?.alarm)
                }
            }
        }
        if (syncWebhook.isNotBlank()) {
            if (!skipBridgeSync) {
                HassClockBridge.pushEvent(appCtx, "sync")
            }
            scheduleCompanionSync(appCtx, am, enabled = true)
        } else {
            scheduleCompanionSync(appCtx, am, enabled = false)
        }
    }

    private fun scheduleCompanionSync(context: Context, am: AlarmManager, enabled: Boolean) {
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode("companion_sync"),
            Intent(context, AlarmReceiver::class.java).apply { action = ACTION_COMPANION_SYNC },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        am.cancel(pi)
        if (enabled) {
            am.setInexactRepeating(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                pi,
            )
        }
    }

    fun scheduleSnooze(context: Context, alarmId: String, minutes: Int, snoozeCount: Int) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerMs = System.currentTimeMillis() + minutes * 60_000L
        val pi = PendingIntent.getBroadcast(
            appCtx,
            requestCode("snooze:$alarmId"),
            Intent(appCtx, AlarmReceiver::class.java).apply {
                action = ACTION_SNOOZE_TRIGGER
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_SNOOZE_COUNT, snoozeCount)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val showPi = PendingIntent.getActivity(
            appCtx,
            requestCode("show:$alarmId"),
            Intent(appCtx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerMs, showPi), pi)
        }
    }

    fun cancelSnooze(context: Context, alarmId: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode("snooze:$alarmId"),
            Intent(context, AlarmReceiver::class.java).apply { action = ACTION_SNOOZE_TRIGGER },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pi != null) am.cancel(pi)
    }

    private fun scheduleExactAlarmClock(context: Context, am: AlarmManager, alarmId: String, triggerMs: Long) {
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode("alarm:$alarmId"),
            Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_ALARM_TRIGGER
                putExtra(EXTRA_ALARM_ID, alarmId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val showPi = PendingIntent.getActivity(
            context,
            requestCode("show:$alarmId"),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerMs, showPi), pi)
        }
    }

    private fun schedulePreAlarm(context: Context, am: AlarmManager, action: String, id: String, triggerMs: Long) {
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode("$action:$id"),
            Intent(context, AlarmReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_ALARM_ID, id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                Compat.setAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerMs, pi)
            } else {
                Compat.setExactAllowWhileIdle(am, AlarmManager.RTC_WAKEUP, triggerMs, pi)
            }
        }
    }

    private fun cancelAlarm(context: Context, am: AlarmManager, alarmId: String) {
        for ((prefix, action) in listOf(
            "alarm:" to ACTION_ALARM_TRIGGER,
            "$ACTION_WAKEUP_LIGHT:" to ACTION_WAKEUP_LIGHT,
            "$ACTION_PRE_ALARM:" to ACTION_PRE_ALARM,
            "$ACTION_NET_WARMUP:" to ACTION_NET_WARMUP,
            "$ACTION_WAKEUP_NET_WARMUP:" to ACTION_WAKEUP_NET_WARMUP,
        )) {
            val pi = PendingIntent.getBroadcast(
                context,
                requestCode("$prefix$alarmId"),
                Intent(context, AlarmReceiver::class.java).apply { this.action = action },
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            if (pi != null) am.cancel(pi)
        }
    }

    private fun scheduleBedtime(context: Context, am: AlarmManager, cfg: BedtimeConfig, now: ZonedDateTime) {
        for (action in listOf(ACTION_BEDTIME_START, ACTION_BEDTIME_END)) {
            val pi = PendingIntent.getBroadcast(
                context,
                requestCode("bedtime:$action"),
                Intent(context, AlarmReceiver::class.java).apply { this.action = action },
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            if (pi != null) am.cancel(pi)
        }
        if (!cfg.enabled) return

        // Bedtime start evening days correspond to active wake days shifted back if bedtime > wake time
        val bedMinutes = cfg.bedtimeHour * 60 + cfg.bedtimeMinute
        val wakeMinutes = cfg.wakeHour * 60 + cfg.wakeMinute
        val startDays = if (bedMinutes > wakeMinutes) {
            cfg.activeDays.map { d -> if (d == 1) 7 else d - 1 }.toSet()
        } else {
            cfg.activeDays
        }
        val startMs = computeNextTriggerMillis(cfg.bedtimeHour, cfg.bedtimeMinute, startDays, now)
        val endMs = computeNextTriggerMillis(cfg.wakeHour, cfg.wakeMinute, cfg.activeDays, now)
        schedulePreAlarm(context, am, ACTION_BEDTIME_START, "bedtime", startMs)
        schedulePreAlarm(context, am, ACTION_BEDTIME_END, "bedtime", endMs)
    }

    private fun requestCode(key: String): Int = (key.hashCode() and 0x7FFFFFFF) % 1_000_000 + 10_000

    fun dayShortLabel(isoDay: Int, dutch: Boolean): String = if (dutch) {
        when (isoDay) {
            1 -> "M"; 2 -> "D"; 3 -> "W"; 4 -> "D"; 5 -> "V"; 6 -> "Z"; 7 -> "Z"; else -> "?"
        }
    } else {
        when (isoDay) {
            1 -> "M"; 2 -> "T"; 3 -> "W"; 4 -> "T"; 5 -> "F"; 6 -> "S"; 7 -> "S"; else -> "?"
        }
    }

    fun dayShortLabel(context: Context, isoDay: Int): String {
        val lctx = LocaleHelper.localizedContext(context)
        return when (isoDay) {
            1 -> lctx.getString(R.string.day_short_mon)
            2 -> lctx.getString(R.string.day_short_tue)
            3 -> lctx.getString(R.string.day_short_wed)
            4 -> lctx.getString(R.string.day_short_thu)
            5 -> lctx.getString(R.string.day_short_fri)
            6 -> lctx.getString(R.string.day_short_sat)
            7 -> lctx.getString(R.string.day_short_sun)
            else -> "?"
        }
    }

    fun formatDaysSummary(days: Set<Int>, dutch: Boolean): String {
        if (days.isEmpty()) return if (dutch) "Eenmalig" else "Once"
        if (days.size == 7) return if (dutch) "Elke dag" else "Every day"
        if (days == setOf(1, 2, 3, 4, 5)) return if (dutch) "Werkdagen" else "Weekdays"
        if (days == setOf(6, 7)) return if (dutch) "Weekend" else "Weekends"
        val names = if (dutch) arrayOf("", "Ma", "Di", "Wo", "Do", "Vr", "Za", "Zo")
        else arrayOf("", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        return days.sorted().joinToString(", ") { names.getOrElse(it) { "" } }
    }

    fun formatDaysSummary(context: Context, days: Set<Int>): String {
        val lctx = LocaleHelper.localizedContext(context)
        if (days.isEmpty()) return lctx.getString(R.string.days_once)
        if (days.size == 7) return lctx.getString(R.string.days_every_day)
        if (days == setOf(1, 2, 3, 4, 5)) return lctx.getString(R.string.days_weekdays)
        if (days == setOf(6, 7)) return lctx.getString(R.string.days_weekends)
        val abbrIds = intArrayOf(
            0,
            R.string.day_abbr_mon,
            R.string.day_abbr_tue,
            R.string.day_abbr_wed,
            R.string.day_abbr_thu,
            R.string.day_abbr_fri,
            R.string.day_abbr_sat,
            R.string.day_abbr_sun,
        )
        return days.sorted().joinToString(", ") { d ->
            abbrIds.getOrNull(d)?.takeIf { it != 0 }?.let { lctx.getString(it) }.orEmpty()
        }
    }
}
