package io.github.leerumax.hassclock.data

import io.github.leerumax.hassclock.model.*
import org.json.JSONArray
import org.json.JSONObject

data class BackupRestoreResult(
    val ok: Boolean,
    val alarmCount: Int = 0,
    val timerCount: Int = 0,
    val cityCount: Int = 0,
    val error: String = "",
    val invalidFile: Boolean = false,
)

/**
 * Clean JSON export/import of HassClock alarms, bedtime, world cities, timers, and settings.
 * Credentials (HA token, webhook key) are optional and excluded by default for safe sharing.
 */
object BackupManager {

    private const val SCHEMA_VERSION = 1

    fun exportToJson(state: ClockState, includeSecrets: Boolean = false): String {
        val root = JSONObject().apply {
            put("app", "HassClock")
            put("schemaVersion", SCHEMA_VERSION)
            put("exportedAtEpochMs", System.currentTimeMillis())
            put("alarms", JSONArray().apply { state.alarms.forEach { put(it.toJson()) } })
            put("bedtime", state.bedtime.toJson())
            put("worldCities", JSONArray().apply { state.worldCities.forEach { put(it.toJson()) } })
            put("timers", JSONArray().apply {
                state.timers.forEach { t ->
                    put(t.copy(running = false, ringing = false, remainingMs = t.totalMs, voiceAnnounced = false).toJson())
                }
            })
            put("settings", state.settings.toJson())
            if (includeSecrets) {
                put("haConfig", state.haConfig.toJson())
                put("voiceConfig", state.voiceConfig.toJson())
            } else {
                put("haConfig", state.haConfig.copy(token = "").toJson())
                put("voiceConfig", state.voiceConfig.copy(webhookHeaderKey = "").toJson())
            }
        }
        return root.toString(2)
    }

    fun importFromJson(rawJson: String, store: ClockStore): BackupRestoreResult {
        return runCatching {
            val root = JSONObject(rawJson)
            if (root.optString("app") != "HassClock" && !root.has("alarms")) {
                return BackupRestoreResult(ok = false, error = "Invalid HassClock backup file", invalidFile = true)
            }
            val alarmsArr = root.optJSONArray("alarms")
            val alarms = if (alarmsArr != null) {
                List(alarmsArr.length()) { Alarm.fromJson(alarmsArr.getJSONObject(it)) }
            } else store.current.alarms

            val bedtime = if (root.has("bedtime")) BedtimeConfig.fromJson(root.optJSONObject("bedtime")) else store.current.bedtime

            val citiesArr = root.optJSONArray("worldCities")
            val cities = if (citiesArr != null) {
                List(citiesArr.length()) { WorldCity.fromJson(citiesArr.getJSONObject(it)) }
            } else store.current.worldCities

            val timersArr = root.optJSONArray("timers")
            val timers = if (timersArr != null) {
                List(timersArr.length()) { TimerItem.fromJson(timersArr.getJSONObject(it)) }
            } else store.current.timers

            val settings = if (root.has("settings")) AppSettings.fromJson(root.optJSONObject("settings")) else store.current.settings

            // Preserve existing secret tokens if the backup omitted them
            val curHa = store.current.haConfig
            val haCfg = root.optJSONObject("haConfig")?.let { o ->
                val parsed = HaConfig.fromJson(o)
                parsed.copy(
                    token = parsed.token.ifBlank { curHa.token },
                    lastKnownWorkingUrl = curHa.lastKnownWorkingUrl,
                    lastSyncEpochMs = curHa.lastSyncEpochMs,
                    haVersion = curHa.haVersion,
                )
            }

            val curVoice = store.current.voiceConfig
            val voiceCfg = root.optJSONObject("voiceConfig")?.let { o ->
                val parsed = VoiceAnnounceConfig.fromJson(o)
                parsed.copy(webhookHeaderKey = parsed.webhookHeaderKey.ifBlank { curVoice.webhookHeaderKey })
            }

            store.restoreFromBackup(
                alarms = alarms,
                bedtime = bedtime,
                worldCities = cities,
                timers = timers,
                settings = settings,
                haConfig = haCfg,
                voiceConfig = voiceCfg,
            )
            BackupRestoreResult(ok = true, alarmCount = alarms.size, timerCount = timers.size, cityCount = cities.size)
        }.getOrElse { e ->
            BackupRestoreResult(ok = false, error = e.message ?: "Parse error")
        }
    }
}
