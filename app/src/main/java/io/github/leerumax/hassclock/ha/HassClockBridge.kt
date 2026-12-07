package io.github.leerumax.hassclock.ha

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import io.github.leerumax.hassclock.BuildConfig
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.alarm.AlarmService
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.HaConfig
import io.github.leerumax.hassclock.model.SpeakerType
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Bidirectional sync bridge between HassClock Android and the optional Home Assistant
 * companion integration (or any Home Assistant /api/webhook/<id> automation).
 *
 * Works for both admin and non-admin HA users (webhooks need no admin token) and degrades
 * silently when no webhook is configured so the app remains 100% standalone.
 */
object HassClockBridge {

    private const val TAG = "HassClockBridge"
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 5_000
    private val io = Executors.newSingleThreadExecutor()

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

    /** Pure payload builder (unit-tested). */
    internal fun buildPayload(
        state: ClockState,
        event: String,
        activeAlarmId: String = "",
        deviceName: String = Build.MODEL.orEmpty(),
        now: ZonedDateTime = ZonedDateTime.now(),
    ): JSONObject {
        val next = AlarmScheduler.findNextAlarm(state.alarms, now)
        val zone = now.zone
        val nowMs = now.toInstant().toEpochMilli()
        return JSONObject().apply {
            put("protocol", 1)
            put("event", event)
            put("person", state.settings.personEntityId)
            put("device_name", deviceName)
            put("app_version", BuildConfig.VERSION_NAME)
            put("bedtime_active", state.bedtime.sleepModeActiveNow)
            put("active_alarm_id", activeAlarmId)
            // Backwards-compatible flat next-alarm fields for simple HA webhook automations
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
            val arr = JSONArray()
            state.alarms.forEach { a ->
                arr.put(JSONObject().apply {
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
                    put("wake_up_light", a.wakeUpLightEnabled)
                    put("wake_up_duration", a.wakeUpDurationMinutes)
                    put("volume", a.volumePercent)
                    put("sound_title", a.spotifyTitle.ifBlank { a.ringtoneTitle })
                })
            }
            put("alarms", arr)
        }
    }

    /** Pure command applier (unit-tested). */
    internal fun applyCommands(
        currentAlarms: List<Alarm>,
        commands: JSONArray,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): CommandBatchResult {
        val list = currentAlarms.toMutableList()
        var changed = false
        var applied = 0
        val actions = mutableListOf<String>()

        for (i in 0 until commands.length()) {
            val cmd = commands.optJSONObject(i) ?: continue
            when (cmd.optString("type").lowercase()) {
                "set_enabled" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = list.indexOfFirst { it.id == id }
                    if (idx >= 0 && cmd.has("enabled")) {
                        val en = cmd.optBoolean("enabled")
                        if (list[idx].enabled != en) {
                            list[idx] = list[idx].copy(enabled = en, skipUntilEpochMs = if (en) list[idx].skipUntilEpochMs else 0L)
                            changed = true
                        }
                        applied++
                    }
                }
                "set_time" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = list.indexOfFirst { it.id == id }
                    if (idx >= 0 && cmd.has("hour") && cmd.has("minute")) {
                        val h = cmd.optInt("hour").coerceIn(0, 23)
                        val m = cmd.optInt("minute").coerceIn(0, 59)
                        if (list[idx].hour != h || list[idx].minute != m) {
                            list[idx] = list[idx].copy(hour = h, minute = m, skipUntilEpochMs = 0L)
                            changed = true
                        }
                        applied++
                    }
                }
                "set_label" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = list.indexOfFirst { it.id == id }
                    if (idx >= 0 && cmd.has("label")) {
                        val lbl = cmd.optString("label").take(64)
                        if (list[idx].label != lbl) {
                            list[idx] = list[idx].copy(label = lbl)
                            changed = true
                        }
                        applied++
                    }
                }
                "set_days" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = list.indexOfFirst { it.id == id }
                    val dArr = cmd.optJSONArray("days")
                    if (idx >= 0 && dArr != null) {
                        val days = (0 until dArr.length()).mapNotNull { j ->
                            dArr.optInt(j, -1).takeIf { it in 1..7 }
                        }.toSet()
                        if (list[idx].repeatDays != days) {
                            list[idx] = list[idx].copy(repeatDays = days)
                            changed = true
                        }
                        applied++
                    }
                }
                "skip_next" -> {
                    val id = cmd.optString("alarm_id")
                    val idx = list.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        val skip = cmd.optBoolean("skip", true)
                        val a = list[idx]
                        if (skip) {
                            if (a.repeatDays.isEmpty()) {
                                list[idx] = a.copy(enabled = false, skipUntilEpochMs = 0L)
                            } else {
                                val nextMs = AlarmScheduler.computeNextTriggerMillis(a.hour, a.minute, a.repeatDays, now, 0L)
                                list[idx] = a.copy(skipUntilEpochMs = nextMs)
                            }
                            changed = true
                        } else if (a.skipUntilEpochMs != 0L) {
                            list[idx] = a.copy(skipUntilEpochMs = 0L)
                            changed = true
                        }
                        applied++
                    }
                }
                "create_alarm" -> {
                    val h = cmd.optInt("hour", 7).coerceIn(0, 23)
                    val m = cmd.optInt("minute", 0).coerceIn(0, 59)
                    val dArr = cmd.optJSONArray("days")
                    val days = if (dArr != null) {
                        (0 until dArr.length()).mapNotNull { j -> dArr.optInt(j, -1).takeIf { it in 1..7 } }.toSet()
                    } else setOf(1, 2, 3, 4, 5)
                    val newId = cmd.optString("alarm_id").ifBlank { UUID.randomUUID().toString() }
                    if (list.none { it.id == newId }) {
                        list.add(
                            Alarm(
                                id = newId,
                                hour = h,
                                minute = m,
                                repeatDays = days,
                                enabled = cmd.optBoolean("enabled", true),
                                label = cmd.optString("label", "").take(64),
                            )
                        )
                        changed = true
                        applied++
                    }
                }
                "delete_alarm" -> {
                    val id = cmd.optString("alarm_id")
                    if (list.removeAll { it.id == id }) {
                        changed = true
                        applied++
                    }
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
        return CommandBatchResult(list, changed, applied, actions)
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

        val body = buildPayload(state, event, activeAlarmId).toString()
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
                        val batch = applyCommands(store.current.alarms, cmds)
                        applied = batch.appliedCount
                        if (batch.changed) {
                            store.replaceAlarms(batch.alarms)
                            AlarmScheduler.rescheduleAll(appCtx, skipBridgeSync = true)
                            if (allowFollowUpSync) {
                                pushEventBlocking(appCtx, "sync", activeAlarmId, allowFollowUpSync = false)
                            }
                        }
                        batch.requestedActions.forEach { act ->
                            when (act) {
                                "snooze" -> appCtx.startService(
                                    Intent(appCtx, AlarmService::class.java).setAction(AlarmService.ACTION_SNOOZE)
                                )
                                "dismiss" -> appCtx.startService(
                                    Intent(appCtx, AlarmService::class.java).setAction(AlarmService.ACTION_DISMISS)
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
