package io.github.leerumax.hassclock.widget

import android.content.Context
import android.content.SharedPreferences
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.model.WorldCity
import io.github.leerumax.hassclock.util.LocaleHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

enum class WidgetStyle {
    GOOGLE_PILL,
    HOME_ASSISTANT,
    TRANSPARENT,
    LIGHT,
}

enum class WidgetKind {
    DIGITAL,
    STACKED,
    ANALOG,
    ALARM,
    COMPACT,
    WORLD,
    DUAL_ANALOG,
    STOPWATCH,
}

data class WidgetConfig(
    val style: WidgetStyle = WidgetStyle.GOOGLE_PILL,
    val showSeconds: Boolean = false,
    val alarmId: String = "",
    val city1Zone: String = "",
    val city1Name: String = "",
    val city2Zone: String = "",
    val city2Name: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("style", style.name)
        put("showSeconds", showSeconds)
        put("alarmId", alarmId)
        put("city1Zone", city1Zone)
        put("city1Name", city1Name)
        put("city2Zone", city2Zone)
        put("city2Name", city2Name)
    }

    companion object {
        fun defaultFor(kind: WidgetKind): WidgetConfig = when (kind) {
            WidgetKind.DIGITAL,
            WidgetKind.STACKED,
            WidgetKind.WORLD,
            WidgetKind.STOPWATCH,
            -> WidgetConfig(style = WidgetStyle.GOOGLE_PILL)

            WidgetKind.ANALOG,
            WidgetKind.ALARM,
            WidgetKind.COMPACT,
            WidgetKind.DUAL_ANALOG,
            -> WidgetConfig(style = WidgetStyle.HOME_ASSISTANT)
        }

        fun fromJson(o: JSONObject?, kind: WidgetKind): WidgetConfig {
            val def = defaultFor(kind)
            if (o == null) return def
            val style = runCatching { WidgetStyle.valueOf(o.optString("style")) }.getOrDefault(def.style)
            return WidgetConfig(
                style = style,
                showSeconds = o.optBoolean("showSeconds", false),
                alarmId = o.optString("alarmId", ""),
                city1Zone = o.optString("city1Zone", ""),
                city1Name = o.optString("city1Name", ""),
                city2Zone = o.optString("city2Zone", ""),
                city2Name = o.optString("city2Name", ""),
            )
        }
    }
}

data class StopwatchLap(
    val index: Int,
    val lapMs: Long,
    val totalMs: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("lapMs", lapMs)
        put("totalMs", totalMs)
    }

    companion object {
        fun fromJson(o: JSONObject) = StopwatchLap(
            index = o.optInt("index", 1),
            lapMs = o.optLong("lapMs", 0L).coerceAtLeast(0L),
            totalMs = o.optLong("totalMs", 0L).coerceAtLeast(0L),
        )
    }
}

data class WidgetStopwatchState(
    val running: Boolean = false,
    val accumulatedMs: Long = 0L,
    val startedElapsedMs: Long = 0L,
    val laps: List<StopwatchLap> = emptyList(),
) {
    fun currentElapsedMs(nowElapsedMs: Long): Long {
        if (!running) return accumulatedMs.coerceAtLeast(0L)
        val delta = (nowElapsedMs - startedElapsedMs).coerceAtLeast(0L)
        return (accumulatedMs + delta).coerceAtLeast(0L)
    }

    fun chronometerBase(nowElapsedMs: Long): Long = nowElapsedMs - currentElapsedMs(nowElapsedMs)

    fun toggled(nowElapsedMs: Long): WidgetStopwatchState =
        if (running) {
            copy(
                running = false,
                accumulatedMs = currentElapsedMs(nowElapsedMs),
                startedElapsedMs = 0L,
            )
        } else {
            copy(
                running = true,
                accumulatedMs = accumulatedMs.coerceAtLeast(0L),
                startedElapsedMs = nowElapsedMs,
            )
        }

    fun withLap(nowElapsedMs: Long): WidgetStopwatchState {
        val total = currentElapsedMs(nowElapsedMs)
        val prevTotal = laps.firstOrNull()?.totalMs ?: 0L
        val lap = StopwatchLap(index = laps.size + 1, lapMs = (total - prevTotal).coerceAtLeast(0L), totalMs = total)
        return copy(laps = listOf(lap) + laps)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("running", running)
        put("accumulatedMs", accumulatedMs)
        put("startedElapsedMs", startedElapsedMs)
        put("laps", JSONArray().apply { laps.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject?): WidgetStopwatchState {
            if (o == null) return WidgetStopwatchState()
            val arr = o.optJSONArray("laps")
            val lapList = if (arr != null) List(arr.length()) { StopwatchLap.fromJson(arr.getJSONObject(it)) } else emptyList()
            return WidgetStopwatchState(
                running = o.optBoolean("running", false),
                accumulatedMs = o.optLong("accumulatedMs", 0L).coerceAtLeast(0L),
                startedElapsedMs = o.optLong("startedElapsedMs", 0L).coerceAtLeast(0L),
                laps = lapList,
            )
        }
    }
}

object WidgetFormatters {

    private val NL_DAY_LETTERS = mapOf(1 to "M", 2 to "D", 3 to "W", 4 to "D", 5 to "V", 6 to "Z", 7 to "Z")
    private val EN_DAY_LETTERS = mapOf(1 to "M", 2 to "T", 3 to "W", 4 to "T", 5 to "F", 6 to "S", 7 to "S")

    fun formatRepeatDaysStrip(repeatDays: Set<Int>, dutch: Boolean): String {
        if (repeatDays.isEmpty()) return if (dutch) "Eenmalig" else "Once"
        if (repeatDays.size == 7) return if (dutch) "Elke dag" else "Every day"
        val map = if (dutch) NL_DAY_LETTERS else EN_DAY_LETTERS
        return (1..7).filter { it in repeatDays }.joinToString(" ") { map[it] ?: "" }
    }

    fun formatRepeatDaysStrip(context: Context, repeatDays: Set<Int>): String {
        val lctx = LocaleHelper.localizedContext(context)
        if (repeatDays.isEmpty()) return lctx.getString(R.string.days_once)
        if (repeatDays.size == 7) return lctx.getString(R.string.days_every_day)
        val dayIds = intArrayOf(
            0,
            R.string.day_short_mon,
            R.string.day_short_tue,
            R.string.day_short_wed,
            R.string.day_short_thu,
            R.string.day_short_fri,
            R.string.day_short_sat,
            R.string.day_short_sun,
        )
        return (1..7).filter { it in repeatDays }.joinToString(" ") { d ->
            lctx.getString(dayIds[d])
        }
    }

    fun formatZoneOffset(zoneId: String, now: ZonedDateTime, dutch: Boolean): String {
        val target = runCatching { now.withZoneSameInstant(ZoneId.of(zoneId)) }.getOrElse { return "" }
        val diffMin = (target.offset.totalSeconds - now.offset.totalSeconds) / 60
        if (diffMin == 0) return if (dutch) "Lokaal" else "Local"
        val sign = if (diffMin > 0) "+" else "-"
        val absMin = abs(diffMin)
        val hours = absMin / 60
        val remMin = absMin % 60
        val unit = if (dutch) "u" else "h"
        return if (remMin == 0) "$sign$hours $unit" else "$sign$hours:${"%02d".format(remMin)} $unit"
    }

    fun formatZoneOffset(context: Context, zoneId: String, now: ZonedDateTime): String {
        val lctx = LocaleHelper.localizedContext(context)
        val target = runCatching { now.withZoneSameInstant(ZoneId.of(zoneId)) }.getOrElse { return "" }
        val diffMin = (target.offset.totalSeconds - now.offset.totalSeconds) / 60
        if (diffMin == 0) return lctx.getString(R.string.world_local_short)
        val sign = if (diffMin > 0) "+" else "-"
        val absMin = abs(diffMin)
        val hours = absMin / 60
        val remMin = absMin % 60
        val amount = if (remMin == 0) "$hours" else "$hours:${"%02d".format(remMin)}"
        return lctx.getString(R.string.widget_offset_format, sign, amount)
    }

    fun isDaytime(zoneId: String, now: ZonedDateTime): Boolean {
        val target = runCatching { now.withZoneSameInstant(ZoneId.of(zoneId)) }.getOrElse { now }
        return target.hour in 6..18
    }

    fun cityNameForZone(zoneId: String): String {
        if (zoneId == "UTC") return "UTC"
        return zoneId.substringAfterLast('/').replace('_', ' ').ifBlank { zoneId }
    }

    fun resolveDualCities(
        cfg: WidgetConfig,
        savedCities: List<WorldCity>,
        localZone: ZoneId = ZoneId.systemDefault(),
    ): Pair<WorldCity, WorldCity> {
        val localCity = WorldCity(localZone.id, cityNameForZone(localZone.id))
        val c1 = if (cfg.city1Zone.isNotBlank()) {
            WorldCity(cfg.city1Zone, cfg.city1Name.ifBlank { cityNameForZone(cfg.city1Zone) })
        } else {
            localCity
        }
        val c2 = if (cfg.city2Zone.isNotBlank()) {
            WorldCity(cfg.city2Zone, cfg.city2Name.ifBlank { cityNameForZone(cfg.city2Zone) })
        } else {
            val savedOther = savedCities.firstOrNull { it.zoneId != c1.zoneId }
            when {
                savedOther != null -> savedOther
                c1.zoneId != "Europe/London" -> WorldCity("Europe/London", "London")
                else -> WorldCity("America/New_York", "New York")
            }
        }
        return c1 to c2
    }
}

object WidgetPrefs {

    private const val PREFS_NAME = "hass_clock_widgets_v1"
    private const val KEY_PREFIX = "widget_"
    private const val KEY_STOPWATCH = "widget_stopwatch_state"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun get(context: Context, appWidgetId: Int, kind: WidgetKind): WidgetConfig {
        val raw = prefs(context).getString("$KEY_PREFIX$appWidgetId", null)
        val obj = if (raw.isNullOrBlank()) null else runCatching { JSONObject(raw) }.getOrNull()
        return WidgetConfig.fromJson(obj, kind)
    }

    fun save(context: Context, appWidgetId: Int, config: WidgetConfig) {
        prefs(context).edit().putString("$KEY_PREFIX$appWidgetId", config.toJson().toString()).apply()
    }

    fun delete(context: Context, appWidgetIds: IntArray) {
        val ed = prefs(context).edit()
        for (id in appWidgetIds) ed.remove("$KEY_PREFIX$id")
        ed.apply()
    }

    private val _stopwatchFlow = MutableStateFlow<WidgetStopwatchState?>(null)

    fun stopwatchFlow(context: Context): StateFlow<WidgetStopwatchState> {
        if (_stopwatchFlow.value == null) {
            _stopwatchFlow.value = getStopwatch(context)
        }
        @Suppress("UNCHECKED_CAST")
        return _stopwatchFlow as StateFlow<WidgetStopwatchState>
    }

    fun getStopwatch(context: Context): WidgetStopwatchState {
        val raw = prefs(context).getString(KEY_STOPWATCH, null)
        val obj = if (raw.isNullOrBlank()) null else runCatching { JSONObject(raw) }.getOrNull()
        return WidgetStopwatchState.fromJson(obj).also { _stopwatchFlow.value = it }
    }

    fun saveStopwatch(context: Context, state: WidgetStopwatchState) {
        prefs(context).edit().putString(KEY_STOPWATCH, state.toJson().toString()).apply()
        _stopwatchFlow.value = state
    }
}
