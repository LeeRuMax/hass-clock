package io.github.leerumax.hassclock.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.github.leerumax.hassclock.MainActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.alarm.AlarmReceiver
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.util.LocaleHelper
import java.time.ZonedDateTime

object ClockWidgets {

    const val ACTION_WIDGET_TOGGLE_ALARM = "io.github.leerumax.hassclock.action.WIDGET_TOGGLE_ALARM"
    const val ACTION_WIDGET_SW_TOGGLE = "io.github.leerumax.hassclock.action.WIDGET_SW_TOGGLE"
    const val ACTION_WIDGET_SW_RESET = "io.github.leerumax.hassclock.action.WIDGET_SW_RESET"

    private val PROVIDERS: Map<WidgetKind, Class<out AppWidgetProvider>> = mapOf(
        WidgetKind.DIGITAL to DigitalClockWidgetProvider::class.java,
        WidgetKind.STACKED to StackedClockWidgetProvider::class.java,
        WidgetKind.ANALOG to AnalogClockWidgetProvider::class.java,
        WidgetKind.ALARM to AlarmToggleWidgetProvider::class.java,
        WidgetKind.COMPACT to CompactClockWidgetProvider::class.java,
        WidgetKind.WORLD to WorldClockWidgetProvider::class.java,
        WidgetKind.DUAL_ANALOG to DualAnalogClockWidgetProvider::class.java,
        WidgetKind.STOPWATCH to StopwatchWidgetProvider::class.java,
    )

    fun kindForClassName(className: String?): WidgetKind {
        if (className == null) return WidgetKind.DIGITAL
        return PROVIDERS.entries.firstOrNull { it.value.name == className }?.key ?: WidgetKind.DIGITAL
    }

    fun updateAll(context: Context) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)
        for ((kind, cls) in PROVIDERS) {
            val ids = mgr.getAppWidgetIds(ComponentName(appCtx, cls))
            if (ids.isNotEmpty()) {
                updateByIds(appCtx, mgr, kind, ids)
            }
        }
    }

    fun updateSingle(context: Context, appWidgetId: Int) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)
        val info = mgr.getAppWidgetInfo(appWidgetId) ?: return
        val kind = kindForClassName(info.provider?.className)
        updateByIds(appCtx, mgr, kind, intArrayOf(appWidgetId))
    }

    internal fun updateByIds(
        context: Context,
        mgr: AppWidgetManager,
        kind: WidgetKind,
        widgetIds: IntArray,
    ) {
        if (widgetIds.isEmpty()) return
        val appCtx = context.applicationContext
        for (id in widgetIds) {
            val cfg = WidgetPrefs.get(appCtx, id, kind)
            val views = when (kind) {
                WidgetKind.DIGITAL -> buildDigital(appCtx, cfg)
                WidgetKind.STACKED -> buildStacked(appCtx, cfg)
                WidgetKind.ANALOG -> buildAnalog(appCtx, cfg)
                WidgetKind.ALARM -> buildAlarmCard(appCtx, id, cfg)
                WidgetKind.COMPACT -> buildCompact(appCtx, cfg)
                WidgetKind.WORLD -> buildWorld(appCtx, cfg)
                WidgetKind.DUAL_ANALOG -> buildDualAnalog(appCtx, cfg)
                WidgetKind.STOPWATCH -> buildStopwatch(appCtx, cfg)
            }
            mgr.updateAppWidget(id, views)
        }
    }

    private data class WidgetPalette(
        val pillBgRes: Int,
        val cardBgRes: Int,
        val primaryText: Int,
        val secondaryText: Int,
        val mutedText: Int,
        val accentText: Int,
        val alarmIconRes: Int,
        val isLight: Boolean,
    )

    private fun paletteFor(style: WidgetStyle): WidgetPalette = when (style) {
        WidgetStyle.GOOGLE_PILL -> WidgetPalette(
            pillBgRes = R.drawable.widget_bg_pill_google,
            cardBgRes = R.drawable.widget_bg_card_google,
            primaryText = Color.parseColor("#DCE6FF"),
            secondaryText = Color.parseColor("#D0DCF4"),
            mutedText = Color.parseColor("#9EB4C8"),
            accentText = Color.parseColor("#29B6F6"),
            alarmIconRes = R.drawable.ic_widget_alarm,
            isLight = false,
        )
        WidgetStyle.HOME_ASSISTANT -> WidgetPalette(
            pillBgRes = R.drawable.widget_bg_pill_ha,
            cardBgRes = R.drawable.widget_bg_card_ha,
            primaryText = Color.parseColor("#EDF2FC"),
            secondaryText = Color.parseColor("#C5D2E0"),
            mutedText = Color.parseColor("#9EB4C8"),
            accentText = Color.parseColor("#29B6F6"),
            alarmIconRes = R.drawable.ic_widget_alarm,
            isLight = false,
        )
        WidgetStyle.TRANSPARENT -> WidgetPalette(
            pillBgRes = R.drawable.widget_bg_transparent,
            cardBgRes = R.drawable.widget_bg_transparent,
            primaryText = Color.parseColor("#FFFFFF"),
            secondaryText = Color.parseColor("#EEF3FF"),
            mutedText = Color.parseColor("#DCE4F5"),
            accentText = Color.parseColor("#29B6F6"),
            alarmIconRes = R.drawable.ic_widget_alarm,
            isLight = false,
        )
        WidgetStyle.LIGHT -> WidgetPalette(
            pillBgRes = R.drawable.widget_bg_pill_light,
            cardBgRes = R.drawable.widget_bg_card_light,
            primaryText = Color.parseColor("#1A2433"),
            secondaryText = Color.parseColor("#4A5A70"),
            mutedText = Color.parseColor("#607085"),
            accentText = Color.parseColor("#0288D1"),
            alarmIconRes = R.drawable.ic_widget_alarm_dark,
            isLight = true,
        )
    }

    private fun openAppIntent(context: Context, tab: Int, reqCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            reqCode,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(MainActivity.EXTRA_OPEN_TAB, tab)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun bindNextAlarmRow(context: Context, views: RemoteViews, pal: WidgetPalette, accentAlarmText: Boolean = false) {
        val next = AlarmScheduler.findNextAlarm(ClockStore.get(context).current.alarms)
        if (next != null) {
            views.setViewVisibility(R.id.widget_alarm_row, View.VISIBLE)
            views.setImageViewResource(R.id.widget_alarm_icon, pal.alarmIconRes)
            views.setTextViewText(
                R.id.widget_alarm_text,
                AlarmScheduler.formatWidgetAlarmLabel(next.triggerMillis, LocaleHelper.activeLocale(context)),
            )
            views.setTextColor(R.id.widget_alarm_text, if (accentAlarmText) pal.accentText else pal.secondaryText)
        } else {
            views.setViewVisibility(R.id.widget_alarm_row, View.GONE)
        }
    }

    private fun buildDigital(context: Context, cfg: WidgetConfig): RemoteViews {
        val pal = paletteFor(cfg.style)
        val views = RemoteViews(context.packageName, R.layout.widget_digital)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 0, 8101))
        views.setInt(R.id.widget_card, "setBackgroundResource", pal.pillBgRes)
        views.setTextColor(R.id.widget_date, pal.secondaryText)
        views.setTextColor(R.id.widget_time, pal.primaryText)

        if (cfg.showSeconds) {
            views.setCharSequence(R.id.widget_time, "setFormat24Hour", "HH:mm:ss")
            views.setCharSequence(R.id.widget_time, "setFormat12Hour", "h:mm:ss")
            views.setTextViewTextSize(R.id.widget_time, TypedValue.COMPLEX_UNIT_SP, 34f)
        } else {
            views.setCharSequence(R.id.widget_time, "setFormat24Hour", "HH:mm")
            views.setCharSequence(R.id.widget_time, "setFormat12Hour", "h:mm")
            views.setTextViewTextSize(R.id.widget_time, TypedValue.COMPLEX_UNIT_SP, 48f)
        }

        bindNextAlarmRow(context, views, pal)
        return views
    }

    private fun buildStacked(context: Context, cfg: WidgetConfig): RemoteViews {
        val pal = paletteFor(cfg.style)
        val views = RemoteViews(context.packageName, R.layout.widget_stacked)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 0, 8102))
        views.setInt(R.id.widget_card, "setBackgroundResource", pal.pillBgRes)
        views.setTextColor(R.id.widget_date, pal.secondaryText)
        views.setTextColor(R.id.widget_hour, pal.primaryText)
        views.setTextColor(R.id.widget_minute, pal.accentText)
        bindNextAlarmRow(context, views, pal)
        return views
    }

    private fun buildAnalog(context: Context, cfg: WidgetConfig): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_analog)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 0, 8103))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val isLight = cfg.style == WidgetStyle.LIGHT
            runCatching {
                views.setIcon(
                    R.id.widget_analog_clock,
                    "setDial",
                    Icon.createWithResource(context, if (isLight) R.drawable.ic_analog_dial_light else R.drawable.ic_analog_dial_dark),
                )
                views.setIcon(
                    R.id.widget_analog_clock,
                    "setHourHand",
                    Icon.createWithResource(context, if (isLight) R.drawable.ic_analog_hand_hour_light else R.drawable.ic_analog_hand_hour_dark),
                )
            }
        }
        return views
    }

    private fun buildAlarmCard(context: Context, widgetId: Int, cfg: WidgetConfig): RemoteViews {
        val lctx = LocaleHelper.localizedContext(context)
        val pal = paletteFor(cfg.style)
        val views = RemoteViews(context.packageName, R.layout.widget_alarm)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 0, 8104))
        views.setInt(R.id.widget_card, "setBackgroundResource", pal.cardBgRes)

        val alarms = ClockStore.get(context).current.alarms
        val target = alarms.firstOrNull { it.id == cfg.alarmId }
            ?: AlarmScheduler.findNextAlarm(alarms)?.alarm
            ?: alarms.firstOrNull()

        if (target == null) {
            views.setTextViewText(R.id.widget_alarm_name, lctx.getString(R.string.widget_no_alarm))
            views.setTextViewText(R.id.widget_alarm_big_time, "--:--")
            views.setTextViewText(R.id.widget_alarm_days, "")
            views.setTextColor(R.id.widget_alarm_name, pal.mutedText)
            views.setTextColor(R.id.widget_alarm_big_time, pal.mutedText)
            views.setInt(R.id.widget_alarm_toggle_btn, "setBackgroundResource", R.drawable.widget_btn_circle_off)
            return views
        }

        val name = target.label.ifBlank { lctx.getString(R.string.alarm_single) }
        views.setTextViewText(R.id.widget_alarm_name, name)
        views.setTextViewText(R.id.widget_alarm_big_time, target.formattedTime())
        views.setTextViewText(R.id.widget_alarm_days, WidgetFormatters.formatRepeatDaysStrip(lctx, target.repeatDays))

        views.setTextColor(R.id.widget_alarm_name, pal.mutedText)
        views.setTextColor(R.id.widget_alarm_big_time, if (target.enabled) pal.primaryText else pal.mutedText)
        views.setTextColor(R.id.widget_alarm_days, if (target.enabled) pal.accentText else pal.mutedText)
        views.setInt(
            R.id.widget_alarm_toggle_btn,
            "setBackgroundResource",
            if (target.enabled) R.drawable.widget_btn_circle_on else R.drawable.widget_btn_circle_off,
        )
        views.setImageViewResource(
            R.id.widget_alarm_toggle_icon,
            if (pal.isLight && !target.enabled) R.drawable.ic_widget_alarm_dark else R.drawable.ic_widget_alarm,
        )

        val toggleIntent = Intent(context, AlarmToggleWidgetProvider::class.java).apply {
            action = ACTION_WIDGET_TOGGLE_ALARM
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, target.id)
        }
        val togglePi = PendingIntent.getBroadcast(
            context,
            8200 + (widgetId and 0x3FF),
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        views.setOnClickPendingIntent(R.id.widget_alarm_toggle_btn, togglePi)
        return views
    }

    private fun buildCompact(context: Context, cfg: WidgetConfig): RemoteViews {
        val lctx = LocaleHelper.localizedContext(context)
        val pal = paletteFor(cfg.style)
        val sleepOn = io.github.leerumax.hassclock.sleep.SleepModeController.isEffectiveSleepModeActive(
            context,
            ClockStore.get(context).current.bedtime,
        )
        val views = RemoteViews(context.packageName, R.layout.widget_compact)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 0, 8105))
        views.setInt(R.id.widget_card, "setBackgroundResource", pal.pillBgRes)
        views.setTextColor(R.id.widget_time, pal.primaryText)
        views.setTextColor(R.id.widget_date, pal.secondaryText)

        if (cfg.showSeconds) {
            views.setCharSequence(R.id.widget_time, "setFormat24Hour", "HH:mm:ss")
            views.setCharSequence(R.id.widget_time, "setFormat12Hour", "h:mm:ss")
            views.setTextViewTextSize(R.id.widget_time, TypedValue.COMPLEX_UNIT_SP, 24f)
        } else {
            views.setCharSequence(R.id.widget_time, "setFormat24Hour", "HH:mm")
            views.setCharSequence(R.id.widget_time, "setFormat12Hour", "h:mm")
            views.setTextViewTextSize(R.id.widget_time, TypedValue.COMPLEX_UNIT_SP, 32f)
        }

        bindNextAlarmRow(context, views, pal, accentAlarmText = true)

        val label = lctx.getString(if (sleepOn) R.string.widget_sleep_on else R.string.sleep_short)
        views.setTextViewText(R.id.widget_sleep_btn, label)
        val chipBg = when {
            sleepOn -> R.drawable.widget_chip_bg_active
            pal.isLight -> R.drawable.widget_chip_bg_light
            else -> R.drawable.widget_chip_bg
        }
        views.setInt(R.id.widget_sleep_btn, "setBackgroundResource", chipBg)
        views.setTextColor(
            R.id.widget_sleep_btn,
            if (sleepOn) Color.WHITE else if (pal.isLight) pal.primaryText else Color.parseColor("#E8F4FD"),
        )
        val sleepPi = PendingIntent.getBroadcast(
            context,
            9102,
            Intent(context, AlarmReceiver::class.java).apply { action = AlarmScheduler.ACTION_TOGGLE_SLEEP_MODE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        views.setOnClickPendingIntent(R.id.widget_sleep_btn, sleepPi)
        return views
    }

    private fun buildWorld(context: Context, cfg: WidgetConfig): RemoteViews {
        val lctx = LocaleHelper.localizedContext(context)
        val pal = paletteFor(cfg.style)
        val now = ZonedDateTime.now()
        val (c1, c2) = WidgetFormatters.resolveDualCities(cfg, ClockStore.get(context).current.worldCities)

        val views = RemoteViews(context.packageName, R.layout.widget_world)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 1, 8106))
        views.setInt(R.id.widget_world_card_1, "setBackgroundResource", pal.cardBgRes)
        views.setInt(R.id.widget_world_card_2, "setBackgroundResource", pal.cardBgRes)

        val fmt24 = if (cfg.showSeconds) "HH:mm:ss" else "HH:mm"
        val fmt12 = if (cfg.showSeconds) "h:mm:ss" else "h:mm"
        val sizeSp = if (cfg.showSeconds) 25f else 36f

        views.setTextViewText(R.id.widget_world_city_1, c1.cityName)
        views.setTextColor(R.id.widget_world_city_1, pal.secondaryText)
        views.setString(R.id.widget_world_time_1, "setTimeZone", c1.zoneId)
        views.setCharSequence(R.id.widget_world_time_1, "setFormat24Hour", fmt24)
        views.setCharSequence(R.id.widget_world_time_1, "setFormat12Hour", fmt12)
        views.setTextViewTextSize(R.id.widget_world_time_1, TypedValue.COMPLEX_UNIT_SP, sizeSp)
        views.setTextColor(R.id.widget_world_time_1, pal.primaryText)
        views.setTextViewText(R.id.widget_world_sub_1, WidgetFormatters.formatZoneOffset(lctx, c1.zoneId, now))
        views.setTextColor(R.id.widget_world_sub_1, pal.mutedText)

        views.setTextViewText(R.id.widget_world_city_2, c2.cityName)
        views.setTextColor(R.id.widget_world_city_2, pal.secondaryText)
        views.setString(R.id.widget_world_time_2, "setTimeZone", c2.zoneId)
        views.setCharSequence(R.id.widget_world_time_2, "setFormat24Hour", fmt24)
        views.setCharSequence(R.id.widget_world_time_2, "setFormat12Hour", fmt12)
        views.setTextViewTextSize(R.id.widget_world_time_2, TypedValue.COMPLEX_UNIT_SP, sizeSp)
        views.setTextColor(R.id.widget_world_time_2, pal.primaryText)
        views.setTextViewText(R.id.widget_world_sub_2, WidgetFormatters.formatZoneOffset(lctx, c2.zoneId, now))
        views.setTextColor(R.id.widget_world_sub_2, pal.mutedText)

        return views
    }

    private fun buildDualAnalog(context: Context, cfg: WidgetConfig): RemoteViews {
        val lctx = LocaleHelper.localizedContext(context)
        val pal = paletteFor(cfg.style)
        val now = ZonedDateTime.now()
        val (c1, c2) = WidgetFormatters.resolveDualCities(cfg, ClockStore.get(context).current.worldCities)

        val views = RemoteViews(context.packageName, R.layout.widget_dual_analog)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 1, 8107))
        views.setInt(R.id.widget_dual_card_1, "setBackgroundResource", pal.cardBgRes)
        views.setInt(R.id.widget_dual_card_2, "setBackgroundResource", pal.cardBgRes)

        views.setTextViewText(R.id.widget_dual_city_1, c1.cityName)
        views.setTextColor(R.id.widget_dual_city_1, pal.primaryText)
        views.setTextViewText(R.id.widget_dual_sub_1, WidgetFormatters.formatZoneOffset(lctx, c1.zoneId, now))
        views.setTextColor(R.id.widget_dual_sub_1, pal.mutedText)

        views.setTextViewText(R.id.widget_dual_city_2, c2.cityName)
        views.setTextColor(R.id.widget_dual_city_2, pal.primaryText)
        views.setTextViewText(R.id.widget_dual_sub_2, WidgetFormatters.formatZoneOffset(lctx, c2.zoneId, now))
        views.setTextColor(R.id.widget_dual_sub_2, pal.mutedText)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fun bindClock(clockId: Int, zoneId: String) {
                val day = WidgetFormatters.isDaytime(zoneId, now)
                runCatching {
                    views.setString(clockId, "setTimeZone", zoneId)
                    views.setIcon(
                        clockId,
                        "setDial",
                        Icon.createWithResource(context, if (day) R.drawable.ic_analog_dial_light else R.drawable.ic_analog_dial_dark),
                    )
                    views.setIcon(
                        clockId,
                        "setHourHand",
                        Icon.createWithResource(context, if (day) R.drawable.ic_analog_hand_hour_light else R.drawable.ic_analog_hand_hour_dark),
                    )
                }
            }
            bindClock(R.id.widget_dual_analog_1, c1.zoneId)
            bindClock(R.id.widget_dual_analog_2, c2.zoneId)
        }
        return views
    }

    private fun buildStopwatch(context: Context, cfg: WidgetConfig): RemoteViews {
        val lctx = LocaleHelper.localizedContext(context)
        val pal = paletteFor(cfg.style)
        val sw = WidgetPrefs.getStopwatch(context)
        val nowElapsed = SystemClock.elapsedRealtime()

        val views = RemoteViews(context.packageName, R.layout.widget_stopwatch)
        views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 3, 8108))
        views.setInt(R.id.widget_card, "setBackgroundResource", pal.cardBgRes)
        views.setTextViewText(R.id.widget_sw_title, lctx.getString(R.string.widget_stopwatch_label))
        views.setTextColor(R.id.widget_sw_title, pal.mutedText)
        views.setTextColor(R.id.widget_sw_chrono, pal.primaryText)
        views.setChronometer(R.id.widget_sw_chrono, sw.chronometerBase(nowElapsed), null, sw.running)

        views.setImageViewResource(
            R.id.widget_sw_toggle_icon,
            if (sw.running) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
        )
        views.setInt(
            R.id.widget_sw_toggle_btn,
            "setBackgroundResource",
            if (sw.running) R.drawable.widget_btn_circle_on else R.drawable.widget_btn_circle_on,
        )

        val togglePi = PendingIntent.getBroadcast(
            context,
            8301,
            Intent(context, StopwatchWidgetProvider::class.java).apply { action = ACTION_WIDGET_SW_TOGGLE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val resetPi = PendingIntent.getBroadcast(
            context,
            8302,
            Intent(context, StopwatchWidgetProvider::class.java).apply { action = ACTION_WIDGET_SW_RESET },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        views.setOnClickPendingIntent(R.id.widget_sw_toggle_btn, togglePi)
        views.setOnClickPendingIntent(R.id.widget_sw_reset_btn, resetPi)
        return views
    }
}

abstract class BaseClockWidgetProvider(private val kind: WidgetKind) : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        ClockWidgets.updateByIds(context, appWidgetManager, kind, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        ClockWidgets.updateByIds(context, appWidgetManager, kind, intArrayOf(appWidgetId))
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        WidgetPrefs.delete(context, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            "android.app.action.NEXT_ALARM_CLOCK_CHANGED" -> ClockWidgets.updateAll(context)

            ClockWidgets.ACTION_WIDGET_TOGGLE_ALARM -> {
                val alarmId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID) ?: return
                val store = ClockStore.get(context)
                val target = store.findAlarm(alarmId) ?: return
                val nextEnabled = !target.enabled
                if (target.isBedtimeWakeAlarm) {
                    store.updateBedtime { it.copy(wakeAlarmEnabled = nextEnabled) }
                } else {
                    store.upsertAlarm(target.copy(enabled = nextEnabled))
                }
                AlarmScheduler.rescheduleAll(context)
                ClockWidgets.updateAll(context)
            }

            ClockWidgets.ACTION_WIDGET_SW_TOGGLE -> {
                val next = WidgetPrefs.getStopwatch(context).toggled(SystemClock.elapsedRealtime())
                WidgetPrefs.saveStopwatch(context, next)
                ClockWidgets.updateAll(context)
                HassClockBridge.pushEventDebounced(context, "sync")
            }

            ClockWidgets.ACTION_WIDGET_SW_RESET -> {
                WidgetPrefs.saveStopwatch(context, WidgetStopwatchState())
                ClockWidgets.updateAll(context)
                HassClockBridge.pushEventDebounced(context, "sync")
            }
        }
    }
}

class DigitalClockWidgetProvider : BaseClockWidgetProvider(WidgetKind.DIGITAL)
class StackedClockWidgetProvider : BaseClockWidgetProvider(WidgetKind.STACKED)
class AnalogClockWidgetProvider : BaseClockWidgetProvider(WidgetKind.ANALOG)
class AlarmToggleWidgetProvider : BaseClockWidgetProvider(WidgetKind.ALARM)
class CompactClockWidgetProvider : BaseClockWidgetProvider(WidgetKind.COMPACT)
class WorldClockWidgetProvider : BaseClockWidgetProvider(WidgetKind.WORLD)
class DualAnalogClockWidgetProvider : BaseClockWidgetProvider(WidgetKind.DUAL_ANALOG)
class StopwatchWidgetProvider : BaseClockWidgetProvider(WidgetKind.STOPWATCH)
