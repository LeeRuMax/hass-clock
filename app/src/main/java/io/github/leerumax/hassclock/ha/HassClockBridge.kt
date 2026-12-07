package io.github.leerumax.hassclock.ha

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import io.github.leerumax.hassclock.BuildConfig
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.alarm.AlarmService
import io.github.leerumax.hassclock.alarm.TimerService
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.AppSettings
import io.github.leerumax.hassclock.model.BedtimeConfig
import io.github.leerumax.hassclock.model.ButtonPressAction
import io.github.leerumax.hassclock.model.HaCache
import io.github.leerumax.hassclock.model.HaConfig
import io.github.leerumax.hassclock.model.HaEntityAction
import io.github.leerumax.hassclock.model.SoundSource
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.model.TimerItem
import io.github.leerumax.hassclock.model.WorldCity
import io.github.leerumax.hassclock.sleep.SleepModeController
import io.github.leerumax.hassclock.widget.ClockWidgets
import io.github.leerumax.hassclock.widget.WidgetFormatters
import io.github.leerumax.hassclock.widget.WidgetPrefs
import io.github.leerumax.hassclock.widget.WidgetStopwatchState
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Bidirectional sync bridge (Protocol v2, 100% backwards-compatible with v1) between HassClock
 * Android and the optional Home Assistant companion integration (or any /api/webhook/<id> automation).
 *
 * Works for both admin and non-admin HA users (webhooks need no admin token) and degrades
 * silently when no webhook is configured so the app remains 100% standalone.
 */
object HassClockBridge {

    private const val TAG = "HassClockBridge"
    private const val PROTOCOL_VERSION = 2
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 5_000
    private val io = Executors.newSingleThreadScheduledExecutor()
    private val pendingDebouncedSync = AtomicReference<ScheduledFuture<*>?>(null)

    data class SyncResult(
        val ok: Boolean,
        val appliedCommands: Int = 0,
        val error: String = "",
    )

    data class CommandBatchResult(
        val alarms: List<Alarm>,
        val changed: Boolean,
        val appliedCount: Int,
        val requestedActions: List<String>, // "snooze", "dismiss"
    )

    data class StateCommandBatchResult(
        val alarms: List<Alarm>,
        val alarmsChanged: Boolean,
        val settings: AppSettings,
        val settingsChanged: Boolean,
        val timers: List<TimerItem>,
        val timersChanged: Boolean,
        val worldCities: List<WorldCity>,
        val worldCitiesChanged: Boolean,
        val stopwatch: WidgetStopwatchState,
        val stopwatchChanged: Boolean,
        val bedtime: BedtimeConfig = BedtimeConfig(),
        val bedtimeChanged: Boolean = false,
        val appliedCount: Int,
        val requestedActions: List<String>, // "snooze", "dismiss", "bedtime_on", "bedtime_off"
    ) {
        val anyChanged: Boolean
            get() = alarmsChanged || settingsChanged || timersChanged || worldCitiesChanged || stopwatchChanged || bedtimeChanged
    }

    private fun safeElapsedRealtime(): Long =
        runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)

    /**
     * Resolves candidate webhook URLs. Accepts either a full URL (http(s)://.../api/webhook/<id> or
     * any custom webhook) or a bare Home Assistant webhook ID. When a /api/webhook/<id> path is
     * detected, also falls back across haConfig's local/fallback/external URLs seamlessly.
     */
    internal fun resolveCandidateUrls(rawWebhook: String, haConfig: HaConfig): List<String> {
        val raw = rawWebhook.trim()
        if (raw.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        val webhookPathRegex = Regex("""/api/webhook/([^/?#]+)""")
        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            out.add(raw)
            val m = webhookPathRegex.find(raw)
            if (m != null) {
                val whId = m.groupValues[1]
                haConfig.candidateUrls(allowExternal = true).forEach { base ->
                    out.add("$base/api/webhook/$whId")
                }
            }
        } else if (!raw.contains(' ') && !raw.contains('/')) {
            haConfig.candidateUrls(allowExternal = true).forEach { base ->
                out.add("$base/api/webhook/$raw")
            }
        }
        return out.toList()
    }

    /** Pure Protocol v2 payload builder (unit-tested, 100% backwards-compatible with v1). */
    internal fun buildPayload(
        state: ClockState,
        event: String,
        activeAlarmId: String = "",
        deviceName: String = Build.MODEL.orEmpty(),
        now: ZonedDateTime = ZonedDateTime.now(),
        stopwatch: WidgetStopwatchState? = null,
        nowElapsedMs: Long = safeElapsedRealtime(),
        effectiveBedtimeActive: Boolean? = null,
    ): JSONObject {
        val next = AlarmScheduler.findNextAlarm(state.alarms, now)
        val zone = now.zone
        val nowMs = now.toInstant().toEpochMilli()
        val sw = stopwatch ?: WidgetStopwatchState()
        val swElapsedMs = if (sw.running) sw.currentElapsedMs(nowElapsedMs) else sw.accumulatedMs.coerceAtLeast(0L)
        val swStartedAtMs = if (sw.running) (nowMs - swElapsedMs).coerceAtLeast(0L) else 0L
        val bed = state.bedtime
        val isBedtimeActive = effectiveBedtimeActive ?: bed.sleepModeActiveNow

        return JSONObject().apply {
            put("protocol", PROTOCOL_VERSION)
            put("event", event)
            put("person", state.settings.personEntityId)
            put("device_name", deviceName)
            put("app_version", BuildConfig.VERSION_NAME)
            put("bedtime_active", isBedtimeActive)
            put("active_alarm_id", activeAlarmId)

            // Backwards-compatible flat next-alarm fields for simple HA webhook automations & protocol v1
            put("has_alarm", next != null)
            if (next != null) {
                val dt = Instant.ofEpochMilli(next.triggerMillis).atZone(zone)
                put("epoch_ms", next.triggerMillis)
                put("iso", dt.toOffsetDateTime().toString())
                put("time", next.alarm.formattedTime())
                put("label", next.alarm.label)
                put("speaker", next.alarm.haSpeakerEntityId.ifBlank { next.alarm.speakerType.name.lowercase() })
                put("wake_up_light", next.alarm.wakeUpLightEnabled)
                put("wake_up_areas", JSONArray(next.alarm.wakeUpAreaIds))
            }
            put("next_alarm", JSONObject().apply {
                put("has_alarm", next != null)
                if (next != null) {
                    val dt = Instant.ofEpochMilli(next.triggerMillis).atZone(zone)
                    put("alarm_id", next.alarm.id)
                    put("epoch_ms", next.triggerMillis)
                    put("iso", dt.toOffsetDateTime().toString())
                    put("time", next.alarm.formattedTime())
                    put("label", next.alarm.label)
                    put("speaker", next.alarm.haSpeakerName.ifBlank { next.alarm.haSpeakerEntityId.ifBlank { next.alarm.speakerType.name.lowercase() } })
                    put("speaker_entity_id", next.alarm.haSpeakerEntityId)
                    put("wake_up_light", next.alarm.wakeUpLightEnabled)
                }
            })

            // Protocol v2: full editable alarm settings
            val alarmsArr = JSONArray()
            state.alarms.forEach { a ->
                val soundUri = when (a.soundSource) {
                    SoundSource.SYSTEM_ALARM -> a.ringtoneUri
                    SoundSource.MUSIC_ASSISTANT, SoundSource.SPOTIFY -> a.spotifyUri
                }
                val soundTitle = when (a.soundSource) {
                    SoundSource.SYSTEM_ALARM -> a.ringtoneTitle
                    SoundSource.MUSIC_ASSISTANT, SoundSource.SPOTIFY -> a.spotifyTitle
                }.ifBlank { a.spotifyTitle.ifBlank { a.ringtoneTitle } }

                alarmsArr.put(JSONObject().apply {
                    put("id", a.id)
                    put("hour", a.hour)
                    put("minute", a.minute)
                    put("time", a.formattedTime())
                    put("days", JSONArray(a.repeatDays.sorted()))
                    put("enabled", a.enabled)
                    put("label", a.label)
                    put("skip_next", a.skipUntilEpochMs > nowMs)
                    put("speaker_type", a.speakerType.name.lowercase())
                    put("speaker", when (a.speakerType) {
                        SpeakerType.HA_SPEAKER -> a.haSpeakerName.ifBlank { a.haSpeakerEntityId }
                        SpeakerType.SPOTIFY_CONNECT -> a.spotifyDeviceName
                        SpeakerType.PHONE -> "Phone"
                    })
                    put("speaker_entity_id", a.haSpeakerEntityId)
                    put("volume", a.volumePercent)
                    put("volume_ramp_seconds", a.fadeInSeconds)
                    put("sound_source", a.soundSource.name.lowercase())
                    put("sound_uri", soundUri)
                    put("sound_title", soundTitle)
                    put("sound_media_type", a.spotifyMediaType)
                    put("shuffle", a.spotifyShuffle)
                    put("wake_up_light", a.wakeUpLightEnabled)
                    put("wake_up_duration", a.wakeUpDurationMinutes)
                    put("wake_up_lights", JSONArray(a.wakeUpLightEntityIds))
                    put("wake_up_areas", JSONArray(a.wakeUpAreaIds))
                    put("wake_up_ct_enabled", a.wakeUpWarmToCool)
                    put("wake_up_start_kelvin", a.wakeUpStartKelvin)
                    put("wake_up_end_kelvin", a.wakeUpEndKelvin)
                    put("snooze_minutes", a.snoozeMinutes)
                    put("pre_alarm_minutes", if (a.preAlarmMinutes >= 0) a.preAlarmMinutes else state.settings.preAlarmMinutes)
                    put("only_when_home", a.wakeUpOnlyOnLocalHa)
                    put("skip_condition_entity", a.skipConditionEntityId)
                    put("skip_condition_state", a.skipConditionValue)
                    put("ha_on_ring_entity", a.haActionsOnRing.firstOrNull()?.entityId.orEmpty())
                    put("ha_on_dismiss_entity", a.haActionsOnDismiss.firstOrNull()?.entityId.orEmpty())
                    put("nfc_tag_id", a.requireNfcTagId)
                })
            }
            put("alarms", alarmsArr)

            // Protocol v2: device settings (DND, person, physical HA button)
            val btn = state.settings.buttonConfig
            put("device_settings", JSONObject().apply {
                put("turn_off_dnd_on_alarm", state.settings.turnOffDndOnAlarm)
                put("person_entity", state.settings.personEntityId)
                put("physical_button_enabled", btn.enabled)
                put("physical_button_entity", btn.entityId)
                put("physical_button_single", btn.singleAction.name.lowercase())
                put("physical_button_double", btn.doubleAction.name.lowercase())
                put("physical_button_long", btn.longAction.name.lowercase())
                put("physical_button_timers", btn.controlTimers)
            })

            // Protocol v2: timers
            val timersArr = JSONArray()
            state.timers.forEach { t ->
                val tState = when {
                    t.ringing -> "ringing"
                    t.running -> "running"
                    t.remainingMs in 1L until t.totalMs -> "paused"
                    else -> "idle"
                }
                val remSec = if (t.ringing) 0L else ((t.currentRemainingMs(nowMs) + 999L) / 1000L).coerceAtLeast(0L)
                timersArr.put(JSONObject().apply {
                    put("id", t.id)
                    put("label", t.label)
                    put("duration_sec", (t.totalMs / 1000L).coerceAtLeast(0L))
                    put("remaining_sec", remSec)
                    put("state", tState)
                    put("ends_at_ms", if (t.running && !t.ringing) t.endEpochMs else 0L)
                })
            }
            put("timers", timersArr)

            // Protocol v2: world clocks
            val worldArr = JSONArray()
            state.worldCities.forEach { c ->
                worldArr.put(JSONObject().apply {
                    put("id", c.zoneId)
                    put("city", c.cityName)
                    put("zone_id", c.zoneId)
                })
            }
            put("world_clocks", worldArr)

            // Protocol v2: stopwatch
            val lapsArr = JSONArray()
            sw.laps.sortedBy { it.index }.forEach { lap -> lapsArr.put(lap.totalMs) }
            put("stopwatch", JSONObject().apply {
                put("running", sw.running)
                put("elapsed_ms", swElapsedMs)
                put("started_at_ms", swStartedAtMs)
                put("laps", lapsArr)
            })

            // Protocol v2: full editable bedtime routine
            put("bedtime", JSONObject().apply {
                put("enabled", bed.enabled)
                put("active", isBedtimeActive)
                put("bedtime_hour", bed.bedtimeHour)
                put("bedtime_minute", bed.bedtimeMinute)
                put("wake_hour", bed.wakeHour)
                put("wake_minute", bed.wakeMinute)
                put("days", JSONArray(bed.activeDays.sorted()))
                put("wake_alarm_enabled", bed.wakeAlarmEnabled)
                put("enable_dnd", bed.enableDnd)
                put("enable_grayscale", bed.enableGrayscale)
                put("enable_dark_mode", bed.enableDarkMode)
                put("enable_dim_wallpaper", bed.enableDimWallpaper)
                put("suppress_ambient_display", bed.suppressAmbientDisplay)
                put("samsung_routine_bridge", bed.samsungRoutineBridge)
                put("ha_bedtime_entity", bed.haBedtimeActions.firstOrNull()?.entityId.orEmpty())
                put("ha_wake_entity", bed.haWakeActions.firstOrNull()?.entityId.orEmpty())
                put("sleep_sound_uri", bed.sleepSoundUri)
                put("sleep_sound_title", bed.sleepSoundTitle)
                put("sleep_sound_media_type", bed.sleepSoundMediaType)
                put("sleep_sound_speaker_entity_id", bed.sleepSoundSpeakerEntityId)
                put("sleep_sound_speaker_name", bed.sleepSoundSpeakerName)
                put("sleep_timer_minutes", bed.sleepTimerMinutes)
            })
        }
    }

    /** Backwards-compatible v1 pure alarm command applier (unit-tested). */
    internal fun applyCommands(
        currentAlarms: List<Alarm>,
        commands: JSONArray,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): CommandBatchResult {
        val res = applyStateCommands(ClockState(alarms = currentAlarms), commands, now = now)
        return CommandBatchResult(
            alarms = res.alarms,
            changed = res.alarmsChanged,
            appliedCount = res.appliedCount,
            requestedActions = res.requestedActions,
        )
    }

    /** Pure Protocol v2 state command applier (unit-tested). */
    internal fun applyStateCommands(
        state: ClockState,
        commands: JSONArray,
        stopwatch: WidgetStopwatchState = WidgetStopwatchState(),
        now: ZonedDateTime = ZonedDateTime.now(),
        nowElapsedMs: Long = safeElapsedRealtime(),
    ): StateCommandBatchResult {
        val alarms = state.alarms.toMutableList()
        var settings = state.settings
        val timers = state.timers.toMutableList()
        val worldCities = state.worldCities.toMutableList()
        var sw = stopwatch
        var bedtime = state.bedtime
        val haCache = state.haCache
        val nowMs = now.toInstant().toEpochMilli()

        var alarmsChanged = false
        var settingsChanged = false
        var timersChanged = false
        var worldCitiesChanged = false
        var stopwatchChanged = false
        var bedtimeChanged = false
        var applied = 0
        val actions = mutableListOf<String>()

        for (i in 0 until commands.length()) {
            val cmd = commands.optJSONObject(i) ?: continue
            when (cmd.optString("type").lowercase()) {
                "set_enabled" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = alarms.indexOfFirst { it.id == id }
                    if (idx >= 0 && cmd.has("enabled")) {
                        val en = cmd.optBoolean("enabled")
                        if (alarms[idx].enabled != en) {
                            alarms[idx] = alarms[idx].copy(enabled = en, skipUntilEpochMs = if (en) alarms[idx].skipUntilEpochMs else 0L)
                            alarmsChanged = true
                        }
                        applied++
                    }
                }
                "set_time" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = alarms.indexOfFirst { it.id == id }
                    if (idx >= 0 && cmd.has("hour") && cmd.has("minute")) {
                        val h = cmd.optInt("hour").coerceIn(0, 23)
                        val m = cmd.optInt("minute").coerceIn(0, 59)
                        if (alarms[idx].hour != h || alarms[idx].minute != m) {
                            alarms[idx] = alarms[idx].copy(hour = h, minute = m, skipUntilEpochMs = 0L)
                            alarmsChanged = true
                        }
                        applied++
                    }
                }
                "set_label" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = alarms.indexOfFirst { it.id == id }
                    if (idx >= 0 && cmd.has("label")) {
                        val lbl = cmd.optString("label").take(64)
                        if (alarms[idx].label != lbl) {
                            alarms[idx] = alarms[idx].copy(label = lbl)
                            alarmsChanged = true
                        }
                        applied++
                    }
                }
                "set_days" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = alarms.indexOfFirst { it.id == id }
                    val dArr = cmd.optJSONArray("days")
                    if (idx >= 0 && dArr != null) {
                        val days = parseDaysArray(dArr)
                        if (alarms[idx].repeatDays != days) {
                            alarms[idx] = alarms[idx].copy(repeatDays = days)
                            alarmsChanged = true
                        }
                        applied++
                    }
                }
                "skip_next" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = alarms.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        val skip = cmd.optBoolean("skip", true)
                        val updated = applySkipNext(alarms[idx], skip, now)
                        if (updated != alarms[idx]) {
                            alarms[idx] = updated
                            alarmsChanged = true
                        }
                        applied++
                    }
                }
                "update_alarm" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = alarms.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        val updated = applyAlarmFields(alarms[idx], cmd, haCache, now)
                        if (updated != alarms[idx]) {
                            alarms[idx] = updated
                            alarmsChanged = true
                        }
                        applied++
                    }
                }
                "create_alarm" -> {
                    val h = cmd.optInt("hour", 7).coerceIn(0, 23)
                    val m = cmd.optInt("minute", 0).coerceIn(0, 59)
                    val dArr = cmd.optJSONArray("days")
                    val days = if (dArr != null) parseDaysArray(dArr) else setOf(1, 2, 3, 4, 5)
                    val newId = cmd.optString("alarm_id").ifBlank { UUID.randomUUID().toString() }
                    if (alarms.none { it.id == newId }) {
                        val base = Alarm(
                            id = newId,
                            hour = h,
                            minute = m,
                            repeatDays = days,
                            enabled = cmd.optBoolean("enabled", true),
                            label = cmd.optString("label", "").take(64),
                        )
                        alarms.add(applyAlarmFields(base, cmd, haCache, now))
                        alarmsChanged = true
                        applied++
                    }
                }
                "delete_alarm" -> {
                    val id = cmd.optString("alarm_id")
                    if (alarms.removeAll { it.id == id }) {
                        alarmsChanged = true
                        applied++
                    }
                }
                "update_settings" -> {
                    val updated = applySettingsFields(settings, cmd, haCache)
                    if (updated != settings) {
                        settings = updated
                        settingsChanged = true
                    }
                    applied++
                }
                "timer_start" -> {
                    val id = cmd.optString("timer_id").trim()
                    val durSec = cmd.optLong("duration_sec", 0L).coerceAtLeast(0L)
                    val hasLabel = cmd.has("label")
                    val lbl = if (hasLabel) cmd.optString("label").trim().take(64) else ""
                    val idx = if (id.isNotEmpty()) timers.indexOfFirst { it.id == id } else -1
                    if (idx >= 0) {
                        val cur = timers[idx]
                        val nextTimer = if (durSec > 0L) {
                            val totalMs = durSec * 1000L
                            cur.copy(
                                label = if (hasLabel) lbl else cur.label,
                                totalMs = totalMs,
                                remainingMs = totalMs,
                                running = true,
                                endEpochMs = nowMs + totalMs,
                                ringing = false,
                                voiceAnnounced = false,
                            )
                        } else {
                            val rem = cur.remainingMs.takeIf { it > 0L && !cur.ringing } ?: cur.totalMs
                            cur.copy(
                                label = if (hasLabel) lbl else cur.label,
                                remainingMs = rem,
                                running = true,
                                endEpochMs = nowMs + rem,
                                ringing = false,
                                voiceAnnounced = false,
                            )
                        }
                        if (nextTimer != cur) {
                            timers[idx] = nextTimer
                            timersChanged = true
                        }
                        applied++
                    } else if (durSec > 0L) {
                        val totalMs = durSec * 1000L
                        val newId = id.ifBlank { UUID.randomUUID().toString() }
                        val finalLabel = lbl.ifBlank { TimerService.formatDuration(durSec) }
                        timers.add(
                            TimerItem(
                                id = newId,
                                label = finalLabel,
                                totalMs = totalMs,
                                remainingMs = totalMs,
                                running = true,
                                endEpochMs = nowMs + totalMs,
                                ringing = false,
                                announceViaVoice = state.voiceConfig.announceTimersByDefault,
                            )
                        )
                        timersChanged = true
                        applied++
                    }
                }
                "timer_pause" -> {
                    val id = cmd.optString("timer_id").trim()
                    val idx = if (id.isNotEmpty()) {
                        timers.indexOfFirst { it.id == id }
                    } else {
                        timers.indexOfFirst { it.running }
                    }
                    if (idx >= 0) {
                        val cur = timers[idx]
                        if (cur.running) {
                            val rem = cur.currentRemainingMs(nowMs)
                            timers[idx] = cur.copy(running = false, remainingMs = rem, endEpochMs = 0L)
                            timersChanged = true
                        }
                        applied++
                    }
                }
                "timer_cancel" -> {
                    val id = cmd.optString("timer_id").trim()
                    if (id.isNotEmpty()) {
                        val idx = timers.indexOfFirst { it.id == id }
                        if (idx >= 0) {
                            val cur = timers[idx]
                            val reset = cur.copy(
                                running = false,
                                ringing = false,
                                remainingMs = cur.totalMs,
                                endEpochMs = 0L,
                                voiceAnnounced = false,
                            )
                            if (reset != cur) {
                                timers[idx] = reset
                                timersChanged = true
                            }
                            applied++
                        }
                    } else {
                        var touched = false
                        for (j in timers.indices) {
                            val cur = timers[j]
                            if (cur.running || cur.ringing || cur.remainingMs != cur.totalMs) {
                                timers[j] = cur.copy(
                                    running = false,
                                    ringing = false,
                                    remainingMs = cur.totalMs,
                                    endEpochMs = 0L,
                                    voiceAnnounced = false,
                                )
                                touched = true
                            }
                        }
                        if (touched) timersChanged = true
                        applied++
                    }
                }
                "timer_delete" -> {
                    val id = cmd.optString("timer_id").trim()
                    if (id.isNotEmpty() && timers.removeAll { it.id == id }) {
                        timersChanged = true
                        applied++
                    }
                }
                "world_clock_add" -> {
                    val zid = cmd.optString("zone_id").trim()
                    val validZone = zid.isNotEmpty() && runCatching { ZoneId.of(zid) }.isSuccess
                    if (validZone) {
                        if (worldCities.none { it.zoneId == zid }) {
                            val city = cmd.optString("city").trim().ifBlank { WidgetFormatters.cityNameForZone(zid) }
                            val country = cmd.optString("country").trim()
                            worldCities.add(WorldCity(zoneId = zid, cityName = city, country = country))
                            worldCitiesChanged = true
                        }
                        applied++
                    }
                }
                "world_clock_remove" -> {
                    val zid = cmd.optString("zone_id").trim()
                    if (zid.isNotEmpty() && worldCities.removeAll { it.zoneId == zid }) {
                        worldCitiesChanged = true
                        applied++
                    }
                }
                "stopwatch_action" -> {
                    when (cmd.optString("action").trim().lowercase()) {
                        "start" -> {
                            if (!sw.running) {
                                sw = sw.toggled(nowElapsedMs)
                                stopwatchChanged = true
                            }
                            applied++
                        }
                        "pause" -> {
                            if (sw.running) {
                                sw = sw.toggled(nowElapsedMs)
                                stopwatchChanged = true
                            }
                            applied++
                        }
                        "lap" -> {
                            if (sw.running || sw.accumulatedMs > 0L) {
                                sw = sw.withLap(nowElapsedMs)
                                stopwatchChanged = true
                            }
                            applied++
                        }
                        "reset" -> {
                            val fresh = WidgetStopwatchState()
                            if (sw != fresh) {
                                sw = fresh
                                stopwatchChanged = true
                            }
                            applied++
                        }
                    }
                }
                "set_bedtime_active" -> {
                    val active = cmd.optBoolean("active", false)
                    actions.add(if (active) "bedtime_on" else "bedtime_off")
                    applied++
                }
                "update_bedtime" -> {
                    var b = bedtime
                    if (cmd.has("enabled")) b = b.copy(enabled = cmd.optBoolean("enabled", b.enabled))
                    if (cmd.has("bedtime_hour")) b = b.copy(bedtimeHour = cmd.optInt("bedtime_hour", b.bedtimeHour).coerceIn(0, 23))
                    if (cmd.has("bedtime_minute")) b = b.copy(bedtimeMinute = cmd.optInt("bedtime_minute", b.bedtimeMinute).coerceIn(0, 59))
                    if (cmd.has("wake_hour")) b = b.copy(wakeHour = cmd.optInt("wake_hour", b.wakeHour).coerceIn(0, 23))
                    if (cmd.has("wake_minute")) b = b.copy(wakeMinute = cmd.optInt("wake_minute", b.wakeMinute).coerceIn(0, 59))
                    cmd.optJSONArray("days")?.let { dArr -> b = b.copy(activeDays = parseDaysArray(dArr)) }
                    if (cmd.has("wake_alarm_enabled")) b = b.copy(wakeAlarmEnabled = cmd.optBoolean("wake_alarm_enabled", b.wakeAlarmEnabled))
                    if (cmd.has("enable_dnd")) b = b.copy(enableDnd = cmd.optBoolean("enable_dnd", b.enableDnd))
                    if (cmd.has("enable_grayscale")) b = b.copy(enableGrayscale = cmd.optBoolean("enable_grayscale", b.enableGrayscale))
                    if (cmd.has("enable_dark_mode")) b = b.copy(enableDarkMode = cmd.optBoolean("enable_dark_mode", b.enableDarkMode))
                    if (cmd.has("enable_dim_wallpaper")) b = b.copy(enableDimWallpaper = cmd.optBoolean("enable_dim_wallpaper", b.enableDimWallpaper))
                    if (cmd.has("suppress_ambient_display")) b = b.copy(suppressAmbientDisplay = cmd.optBoolean("suppress_ambient_display", b.suppressAmbientDisplay))
                    if (cmd.has("samsung_routine_bridge")) b = b.copy(samsungRoutineBridge = cmd.optBoolean("samsung_routine_bridge", b.samsungRoutineBridge))
                    if (cmd.has("ha_bedtime_entity")) {
                        val eid = cmd.optString("ha_bedtime_entity").trim()
                        val nextActs = if (eid.isEmpty()) emptyList() else {
                            val existing = b.haBedtimeActions.firstOrNull { it.entityId == eid }
                            val friendly = existing?.friendlyName ?: haCache.routineTargets.firstOrNull { it.entityId == eid }?.name ?: eid
                            listOf(HaEntityAction(eid, friendly, existing?.action ?: "turn_on"))
                        }
                        b = b.copy(haBedtimeActions = nextActs)
                    }
                    if (cmd.has("ha_wake_entity")) {
                        val eid = cmd.optString("ha_wake_entity").trim()
                        val nextActs = if (eid.isEmpty()) emptyList() else {
                            val existing = b.haWakeActions.firstOrNull { it.entityId == eid }
                            val friendly = existing?.friendlyName ?: haCache.routineTargets.firstOrNull { it.entityId == eid }?.name ?: eid
                            listOf(HaEntityAction(eid, friendly, existing?.action ?: "turn_on"))
                        }
                        b = b.copy(haWakeActions = nextActs)
                    }
                    if (cmd.has("sleep_sound_uri")) b = b.copy(sleepSoundUri = cmd.optString("sleep_sound_uri").trim())
                    if (cmd.has("sleep_sound_title")) b = b.copy(sleepSoundTitle = cmd.optString("sleep_sound_title").trim().take(128))
                    if (cmd.has("sleep_sound_media_type")) {
                        val mt = cmd.optString("sleep_sound_media_type").trim().lowercase()
                        if (mt.isNotEmpty()) b = b.copy(sleepSoundMediaType = mt)
                    }
                    if (cmd.has("sleep_sound_speaker_entity_id")) {
                        val eid = cmd.optString("sleep_sound_speaker_entity_id").trim()
                        if (eid.isEmpty()) {
                            b = b.copy(
                                sleepSoundSpeakerType = SpeakerType.PHONE,
                                sleepSoundSpeakerEntityId = "",
                                sleepSoundSpeakerName = "",
                                sleepSoundSpeakerIsMa = false,
                            )
                        } else {
                            val cached = haCache.speakers.firstOrNull { it.entityId == eid }
                            val name = cmd.optString("sleep_sound_speaker_name").trim().ifBlank { cached?.name ?: eid }
                            b = b.copy(
                                sleepSoundSpeakerType = SpeakerType.HA_SPEAKER,
                                sleepSoundSpeakerEntityId = eid,
                                sleepSoundSpeakerName = name,
                                sleepSoundSpeakerIsMa = cached?.isMusicAssistant ?: false,
                            )
                        }
                    }
                    if (cmd.has("sleep_timer_minutes")) {
                        b = b.copy(sleepTimerMinutes = cmd.optInt("sleep_timer_minutes", b.sleepTimerMinutes).coerceIn(5, 180))
                    }
                    if (b != bedtime) {
                        bedtime = b
                        bedtimeChanged = true
                    }
                    if (cmd.has("active")) {
                        val active = cmd.optBoolean("active", false)
                        actions.add(if (active) "bedtime_on" else "bedtime_off")
                    }
                    applied++
                }
                "snooze" -> {
                    actions.add("snooze")
                    applied++
                }
                "dismiss" -> {
                    actions.add("dismiss")
                    applied++
                }
            }
        }
        return StateCommandBatchResult(
            alarms = alarms,
            alarmsChanged = alarmsChanged,
            settings = settings,
            settingsChanged = settingsChanged,
            timers = timers,
            timersChanged = timersChanged,
            worldCities = worldCities,
            worldCitiesChanged = worldCitiesChanged,
            stopwatch = sw,
            stopwatchChanged = stopwatchChanged,
            bedtime = bedtime,
            bedtimeChanged = bedtimeChanged,
            appliedCount = applied,
            requestedActions = actions,
        )
    }

    private fun parseDaysArray(arr: JSONArray): Set<Int> =
        (0 until arr.length()).mapNotNull { j -> arr.optInt(j, -1).takeIf { it in 1..7 } }.toSet()

    private fun parseStringArray(arr: JSONArray): List<String> =
        (0 until arr.length()).mapNotNull { j -> arr.optString(j).trim().takeIf { it.isNotEmpty() } }.distinct()

    private fun parseButtonPressAction(raw: String, fallback: ButtonPressAction): ButtonPressAction =
        when (raw.trim().lowercase()) {
            "off" -> ButtonPressAction.OFF
            "snooze" -> ButtonPressAction.SNOOZE
            "snooze_short" -> ButtonPressAction.SNOOZE_SHORT
            "dismiss" -> ButtonPressAction.DISMISS
            else -> fallback
        }

    private fun applySkipNext(alarm: Alarm, skip: Boolean, now: ZonedDateTime): Alarm =
        if (skip) {
            if (alarm.repeatDays.isEmpty()) {
                alarm.copy(enabled = false, skipUntilEpochMs = 0L)
            } else {
                val nextMs = AlarmScheduler.computeNextTriggerMillis(alarm.hour, alarm.minute, alarm.repeatDays, now, 0L)
                alarm.copy(skipUntilEpochMs = nextMs)
            }
        } else {
            alarm.copy(skipUntilEpochMs = 0L)
        }

    private fun applyAlarmFields(
        initial: Alarm,
        cmd: JSONObject,
        haCache: HaCache,
        now: ZonedDateTime,
    ): Alarm {
        var a = initial

        // Time
        val nextHour = if (cmd.has("hour")) cmd.optInt("hour", a.hour).coerceIn(0, 23) else a.hour
        val nextMin = if (cmd.has("minute")) cmd.optInt("minute", a.minute).coerceIn(0, 59) else a.minute
        if (nextHour != a.hour || nextMin != a.minute) {
            a = a.copy(hour = nextHour, minute = nextMin, skipUntilEpochMs = 0L)
        }

        // Repeat days
        cmd.optJSONArray("days")?.let { dArr ->
            a = a.copy(repeatDays = parseDaysArray(dArr))
        }

        // Enabled
        if (cmd.has("enabled")) {
            val en = cmd.optBoolean("enabled", a.enabled)
            a = a.copy(enabled = en, skipUntilEpochMs = if (en) a.skipUntilEpochMs else 0L)
        }

        // Label
        if (cmd.has("label")) {
            a = a.copy(label = cmd.optString("label", "").take(64))
        }

        // Skip next (apply after time/days/enabled so computed trigger uses updated schedule)
        if (cmd.has("skip_next")) {
            a = applySkipNext(a, cmd.optBoolean("skip_next", false), now)
        }

        // Speaker routing
        val hasSpeakerType = cmd.has("speaker_type")
        val hasSpeakerEntity = cmd.has("speaker_entity_id")
        val hasSpeakerName = cmd.has("speaker")
        if (hasSpeakerType || hasSpeakerEntity || hasSpeakerName) {
            val nextType = when {
                hasSpeakerType -> when (cmd.optString("speaker_type").trim().lowercase()) {
                    "phone" -> SpeakerType.PHONE
                    "ha_speaker" -> SpeakerType.HA_SPEAKER
                    "spotify_connect" -> SpeakerType.SPOTIFY_CONNECT
                    else -> a.speakerType
                }
                hasSpeakerEntity -> {
                    if (cmd.optString("speaker_entity_id").trim().isNotEmpty()) SpeakerType.HA_SPEAKER
                    else SpeakerType.PHONE
                }
                else -> a.speakerType
            }
            a = when (nextType) {
                SpeakerType.PHONE -> a.copy(
                    speakerType = SpeakerType.PHONE,
                    haSpeakerEntityId = "",
                    haSpeakerName = "",
                    haSpeakerIsMusicAssistant = false,
                    spotifyDeviceId = "",
                    spotifyDeviceName = "",
                )
                SpeakerType.HA_SPEAKER -> {
                    val eid = if (hasSpeakerEntity) cmd.optString("speaker_entity_id").trim() else a.haSpeakerEntityId
                    val cached = haCache.speakers.firstOrNull { it.entityId == eid }
                    val explicitName = if (hasSpeakerName) cmd.optString("speaker").trim() else ""
                    val spkName = when {
                        explicitName.isNotEmpty() -> explicitName
                        cached != null -> cached.name
                        eid != a.haSpeakerEntityId -> eid
                        else -> a.haSpeakerName
                    }
                    val isMa = when {
                        cached != null -> cached.isMusicAssistant
                        eid != a.haSpeakerEntityId -> false
                        else -> a.haSpeakerIsMusicAssistant
                    }
                    a.copy(
                        speakerType = SpeakerType.HA_SPEAKER,
                        haSpeakerEntityId = eid,
                        haSpeakerName = spkName,
                        haSpeakerIsMusicAssistant = isMa,
                    )
                }
                SpeakerType.SPOTIFY_CONNECT -> {
                    val devName = if (hasSpeakerName) cmd.optString("speaker").trim() else a.spotifyDeviceName
                    val cachedDev = haCache.spotifyDevices.firstOrNull { it.name.equals(devName, ignoreCase = true) }
                    a.copy(
                        speakerType = SpeakerType.SPOTIFY_CONNECT,
                        spotifyDeviceName = devName,
                        spotifyDeviceId = cachedDev?.id ?: a.spotifyDeviceId,
                    )
                }
            }
        }

        // Volume & ramp
        if (cmd.has("volume")) {
            a = a.copy(volumePercent = cmd.optInt("volume", a.volumePercent).coerceIn(5, 100))
        }
        if (cmd.has("volume_ramp_seconds")) {
            a = a.copy(fadeInSeconds = cmd.optInt("volume_ramp_seconds", a.fadeInSeconds).coerceIn(0, 120))
        }

        // Sound source / URI / title / media type / shuffle
        val rawSoundUri = if (cmd.has("sound_uri")) cmd.optString("sound_uri").trim() else null
        val nextSoundSource = if (cmd.has("sound_source")) {
            when (cmd.optString("sound_source").trim().lowercase()) {
                "system_alarm" -> SoundSource.SYSTEM_ALARM
                "music_assistant", "ha_media" -> SoundSource.MUSIC_ASSISTANT
                "spotify" -> SoundSource.SPOTIFY
                else -> a.soundSource
            }
        } else if (!rawSoundUri.isNullOrBlank()) {
            when {
                rawSoundUri.startsWith("spotify:", ignoreCase = true) ||
                    rawSoundUri.contains("open.spotify.com", ignoreCase = true) -> SoundSource.SPOTIFY
                rawSoundUri.startsWith("media-source://", ignoreCase = true) ||
                    rawSoundUri.startsWith("library://", ignoreCase = true) ||
                    rawSoundUri.startsWith("radiobrowser://", ignoreCase = true) ||
                    rawSoundUri.startsWith("http://", ignoreCase = true) ||
                    rawSoundUri.startsWith("https://", ignoreCase = true) -> SoundSource.MUSIC_ASSISTANT
                else -> a.soundSource
            }
        } else a.soundSource
        if (nextSoundSource != a.soundSource) {
            a = a.copy(soundSource = nextSoundSource)
        }
        if (rawSoundUri != null) {
            a = if (nextSoundSource == SoundSource.SYSTEM_ALARM) {
                a.copy(ringtoneUri = rawSoundUri)
            } else {
                a.copy(spotifyUri = rawSoundUri)
            }
        }
        if (cmd.has("sound_title")) {
            val title = cmd.optString("sound_title").trim().take(128)
            a = if (nextSoundSource == SoundSource.SYSTEM_ALARM) {
                a.copy(ringtoneTitle = title)
            } else {
                a.copy(spotifyTitle = title)
            }
        }
        if (cmd.has("sound_media_type")) {
            val mt = cmd.optString("sound_media_type").trim().lowercase()
            if (mt.isNotEmpty()) a = a.copy(spotifyMediaType = mt)
        }
        if (cmd.has("shuffle")) {
            a = a.copy(spotifyShuffle = cmd.optBoolean("shuffle", a.spotifyShuffle))
        }

        // Wake-up light
        if (cmd.has("wake_up_light")) {
            a = a.copy(wakeUpLightEnabled = cmd.optBoolean("wake_up_light", a.wakeUpLightEnabled))
        }
        if (cmd.has("wake_up_duration")) {
            a = a.copy(wakeUpDurationMinutes = cmd.optInt("wake_up_duration", a.wakeUpDurationMinutes).coerceIn(1, 60))
        }
        cmd.optJSONArray("wake_up_lights")?.let { arr ->
            a = a.copy(wakeUpLightEntityIds = parseStringArray(arr))
        }
        cmd.optJSONArray("wake_up_areas")?.let { arr ->
            a = a.copy(wakeUpAreaIds = parseStringArray(arr))
        }
        if (cmd.has("wake_up_ct_enabled")) {
            a = a.copy(wakeUpWarmToCool = cmd.optBoolean("wake_up_ct_enabled", a.wakeUpWarmToCool))
        }
        if (cmd.has("wake_up_start_kelvin")) {
            a = a.copy(wakeUpStartKelvin = cmd.optInt("wake_up_start_kelvin", a.wakeUpStartKelvin).coerceIn(1800, 6500))
        }
        if (cmd.has("wake_up_end_kelvin")) {
            a = a.copy(wakeUpEndKelvin = cmd.optInt("wake_up_end_kelvin", a.wakeUpEndKelvin).coerceIn(1800, 6500))
        }

        // Snooze, pre-alarm, home guard, skip condition
        if (cmd.has("snooze_minutes")) {
            a = a.copy(snoozeMinutes = cmd.optInt("snooze_minutes", a.snoozeMinutes).coerceIn(1, 60))
        }
        if (cmd.has("pre_alarm_minutes")) {
            a = a.copy(preAlarmMinutes = cmd.optInt("pre_alarm_minutes", 30).coerceIn(0, 120))
        }
        if (cmd.has("only_when_home")) {
            a = a.copy(wakeUpOnlyOnLocalHa = cmd.optBoolean("only_when_home", a.wakeUpOnlyOnLocalHa))
        }
        if (cmd.has("skip_condition_entity")) {
            val eid = cmd.optString("skip_condition_entity").trim()
            val name = if (eid.isEmpty()) "" else haCache.conditionEntities.firstOrNull { it.entityId == eid }?.name ?: eid
            a = a.copy(skipConditionEntityId = eid, skipConditionEntityName = name)
        }
        if (cmd.has("skip_condition_state")) {
            a = a.copy(skipConditionValue = cmd.optString("skip_condition_state").trim())
        }

        // Home Assistant on-ring & on-dismiss entity actions
        if (cmd.has("ha_on_ring_entity")) {
            val eid = cmd.optString("ha_on_ring_entity").trim()
            val nextActions = if (eid.isEmpty()) {
                emptyList()
            } else {
                val existing = a.haActionsOnRing.firstOrNull { it.entityId == eid }
                val friendly = existing?.friendlyName
                    ?: haCache.routineTargets.firstOrNull { it.entityId == eid }?.name
                    ?: eid
                listOf(HaEntityAction(eid, friendly, existing?.action ?: "turn_on"))
            }
            a = a.copy(haActionsOnRing = nextActions)
        }
        if (cmd.has("ha_on_dismiss_entity")) {
            val eid = cmd.optString("ha_on_dismiss_entity").trim()
            val nextActions = if (eid.isEmpty()) {
                emptyList()
            } else {
                val existing = a.haActionsOnDismiss.firstOrNull { it.entityId == eid }
                val friendly = existing?.friendlyName
                    ?: haCache.routineTargets.firstOrNull { it.entityId == eid }?.name
                    ?: eid
                listOf(HaEntityAction(eid, friendly, existing?.action ?: "turn_on"))
            }
            a = a.copy(haActionsOnDismiss = nextActions)
        }

        return a
    }

    private fun applySettingsFields(
        initial: AppSettings,
        cmd: JSONObject,
        haCache: HaCache,
    ): AppSettings {
        var s = initial
        var btn = s.buttonConfig

        if (cmd.has("turn_off_dnd_on_alarm")) {
            s = s.copy(turnOffDndOnAlarm = cmd.optBoolean("turn_off_dnd_on_alarm", s.turnOffDndOnAlarm))
        }
        if (cmd.has("person_entity")) {
            s = s.copy(personEntityId = cmd.optString("person_entity").trim())
        }
        if (cmd.has("pre_alarm_minutes")) {
            s = s.copy(preAlarmMinutes = cmd.optInt("pre_alarm_minutes", s.preAlarmMinutes).coerceIn(0, 120))
        }
        if (cmd.has("physical_button_enabled")) {
            btn = btn.copy(enabled = cmd.optBoolean("physical_button_enabled", btn.enabled))
        }
        if (cmd.has("physical_button_entity")) {
            val eid = cmd.optString("physical_button_entity").trim()
            val name = if (eid.isEmpty()) "" else haCache.buttonEntities.firstOrNull { it.entityId == eid }?.name ?: eid
            btn = btn.copy(entityId = eid, friendlyName = name)
        }
        if (cmd.has("physical_button_single")) {
            btn = btn.copy(singleAction = parseButtonPressAction(cmd.optString("physical_button_single"), btn.singleAction))
        }
        if (cmd.has("physical_button_double")) {
            btn = btn.copy(doubleAction = parseButtonPressAction(cmd.optString("physical_button_double"), btn.doubleAction))
        }
        if (cmd.has("physical_button_long")) {
            btn = btn.copy(longAction = parseButtonPressAction(cmd.optString("physical_button_long"), btn.longAction))
        }
        if (cmd.has("physical_button_timers")) {
            btn = btn.copy(controlTimers = cmd.optBoolean("physical_button_timers", btn.controlTimers))
        }

        if (btn != s.buttonConfig) {
            s = s.copy(buttonConfig = btn)
        }
        return s
    }

    /** Asynchronous fire-and-forget event push + inbound command pull. */
    fun pushEvent(
        context: Context,
        event: String,
        activeAlarmId: String = "",
        onDone: ((SyncResult) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext
        io.execute {
            val res = pushEventBlocking(appCtx, event, activeAlarmId)
            onDone?.invoke(res)
        }
    }

    /**
     * Debounced fire-and-forget sync for UI / timer / world-clock / stopwatch / settings mutations.
     * Returns immediately with zero overhead when no Companion Webhook is configured.
     */
    fun pushEventDebounced(
        context: Context,
        event: String = "sync",
        delayMs: Long = 350L,
    ) {
        val appCtx = context.applicationContext
        if (ClockStore.get(appCtx).current.settings.nextAlarmWebhookUrl.isBlank()) return
        val scheduled = io.schedule(
            { pushEventBlocking(appCtx, event) },
            delayMs.coerceAtLeast(0L),
            TimeUnit.MILLISECONDS,
        )
        pendingDebouncedSync.getAndSet(scheduled)?.cancel(false)
    }

    fun pushEventBlocking(
        context: Context,
        event: String,
        activeAlarmId: String = "",
        allowFollowUpSync: Boolean = true,
    ): SyncResult {
        val appCtx = context.applicationContext
        val store = ClockStore.get(appCtx)
        val state = store.current
        val urls = resolveCandidateUrls(state.settings.nextAlarmWebhookUrl, state.haConfig)
        if (urls.isEmpty()) return SyncResult(ok = false, error = "No webhook configured")

        val sw = WidgetPrefs.getStopwatch(appCtx)
        val effectiveBedActive = SleepModeController.isEffectiveSleepModeActive(appCtx, state.bedtime)
        val body = buildPayload(
            state = state,
            event = event,
            activeAlarmId = activeAlarmId,
            stopwatch = sw,
            nowElapsedMs = safeElapsedRealtime(),
            effectiveBedtimeActive = effectiveBedActive,
        ).toString()

        var lastErr = "Unreachable"
        for (u in urls) {
            val resp = postJson(u, body)
            if (resp.first in 200..299) {
                var applied = 0
                val respBody = resp.second.trim()
                if (respBody.startsWith("{")) {
                    val root = runCatching { JSONObject(respBody) }.getOrNull()
                    val cmds = root?.optJSONArray("commands")
                    if (cmds != null && cmds.length() > 0) {
                        val batch = applyStateCommands(
                            state = store.current,
                            commands = cmds,
                            stopwatch = WidgetPrefs.getStopwatch(appCtx),
                            nowElapsedMs = safeElapsedRealtime(),
                        )
                        applied = batch.appliedCount
                        if (batch.alarmsChanged) {
                            store.replaceAlarms(batch.alarms)
                        }
                        if (batch.settingsChanged) {
                            store.updateSettings { batch.settings }
                        }
                        if (batch.timersChanged) {
                            store.updateTimers { batch.timers }
                            TimerService.sync(appCtx)
                        }
                        if (batch.worldCitiesChanged) {
                            store.updateWorldCities { batch.worldCities }
                        }
                        if (batch.stopwatchChanged) {
                            WidgetPrefs.saveStopwatch(appCtx, batch.stopwatch)
                        }
                        if (batch.bedtimeChanged) {
                            store.updateBedtime(syncToBridge = false) { batch.bedtime }
                        }
                        if (batch.alarmsChanged || batch.settingsChanged || batch.bedtimeChanged) {
                            AlarmScheduler.rescheduleAll(appCtx, skipBridgeSync = true)
                        } else if (batch.worldCitiesChanged || batch.stopwatchChanged) {
                            ClockWidgets.updateAll(appCtx)
                        }
                        if (batch.anyChanged && allowFollowUpSync) {
                            pushEventBlocking(appCtx, "sync", activeAlarmId, allowFollowUpSync = false)
                        }
                        batch.requestedActions.forEach { act ->
                            when (act) {
                                "snooze" -> appCtx.startService(
                                    Intent(appCtx, AlarmService::class.java).setAction(AlarmService.ACTION_SNOOZE)
                                )
                                "dismiss" -> appCtx.startService(
                                    Intent(appCtx, AlarmService::class.java).setAction(AlarmService.ACTION_DISMISS)
                                )
                                "bedtime_on" -> SleepModeController.setSleepMode(
                                    appCtx, enable = true, runHaActions = true
                                )
                                "bedtime_off" -> SleepModeController.setSleepMode(
                                    appCtx, enable = false, runHaActions = true
                                )
                            }
                        }
                    }
                }
                return SyncResult(ok = true, appliedCommands = applied)
            }
            lastErr = if (resp.first > 0) "HTTP ${resp.first}" else resp.second.ifBlank { "Network error" }
        }
        Log.w(TAG, "Bridge sync ($event) failed: $lastErr")
        return SyncResult(ok = false, error = lastErr)
    }

    private fun postJson(urlStr: String, body: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } catch (e: Exception) {
            -1 to (e.message ?: "error")
        } finally {
            conn?.disconnect()
        }
    }
}
