package io.github.leerumax.hassclock.ha

import io.github.leerumax.hassclock.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class HaSyncResult(
    val ok: Boolean,
    val workingUrl: String = "",
    val discoveredExternalUrl: String = "",
    val version: String = "",
    val cache: HaCache? = null,
    val error: String = "",
)

/**
 * Pure local-first, 100% generic Home Assistant REST API client.
 * Dynamically discovers every user's rooms (Areas), lights per room, speaker groups, room speakers,
 * TTS engines, Assist Satellites, scenes, scripts, and input_booleans — with zero hardcoded entities.
 */
object HaClient {

    private const val CONNECT_TIMEOUT_MS = 2500
    private const val READ_TIMEOUT_MS = 8000

    fun testAndSync(config: HaConfig, existingCache: HaCache = HaCache()): HaSyncResult {
        val urls = config.candidateUrls()
        if (urls.isEmpty() || config.token.isBlank()) {
            return HaSyncResult(ok = false, error = "Home Assistant URL or token missing")
        }
        var lastErr = "Unreachable"
        for (base in urls) {
            val verResp = request("GET", "$base/api/config", config.token)
            if (verResp.code !in 200..299) {
                lastErr = if (verResp.code == 401) "Invalid access token (401)" else verResp.error
                continue
            }
            val cfgObj = runCatching { JSONObject(verResp.body) }.getOrNull()
            val version = cfgObj?.optString("version", "").orEmpty()
            val discoveredExt = cfgObj?.optString("external_url", "")?.takeIf { it.startsWith("http") }.orEmpty()
            val statesResp = request("GET", "$base/api/states", config.token)
            if (statesResp.code !in 200..299) {
                return HaSyncResult(ok = false, error = "Failed to fetch states (${statesResp.code})")
            }

            val tplBody = JSONObject().put("template", SYNC_TEMPLATE).toString()
            val tplResp = request("POST", "$base/api/template", config.token, tplBody)
            val baseParsed = parseSyncData(
                statesJson = statesResp.body,
                templateOutput = if (tplResp.code in 200..299) tplResp.body else "",
            )
            // Pre-populate Music Assistant playlists & radio stations when MA is installed
            val workingCfg = config.copy(lastKnownWorkingUrl = base)
            val maPlaylists = if (baseParsed.musicAssistantEntryId.isNotBlank()) {
                MusicAssistantClient.getLibrary(workingCfg, baseParsed.musicAssistantEntryId, "playlist", limit = 30)
                    .ifEmpty { existingCache.cachedMaPlaylists }
            } else emptyList()
            val maRadio = if (baseParsed.musicAssistantEntryId.isNotBlank()) {
                MusicAssistantClient.getLibrary(workingCfg, baseParsed.musicAssistantEntryId, "radio", limit = 30)
                    .ifEmpty { existingCache.cachedMaRadio }
            } else emptyList()

            val parsed = baseParsed.copy(
                // Preserve cached direct-Spotify items & Connect devices across HA syncs
                cachedPlaylists = existingCache.cachedPlaylists,
                cachedMaPlaylists = maPlaylists,
                cachedMaRadio = maRadio,
                spotifyDevices = existingCache.spotifyDevices,
            )

            return HaSyncResult(
                ok = true,
                workingUrl = base,
                discoveredExternalUrl = discoveredExt,
                version = version,
                cache = parsed,
            )
        }
        return HaSyncResult(ok = false, error = lastErr)
    }

    fun callService(
        config: HaConfig,
        domain: String,
        service: String,
        data: JSONObject,
        allowExternal: Boolean = true,
    ): Boolean {
        return callServiceCode(config, domain, service, data, allowExternal) in 200..299
    }

    internal fun callServiceCode(
        config: HaConfig,
        domain: String,
        service: String,
        data: JSONObject,
        allowExternal: Boolean = true,
    ): Int {
        val urls = config.candidateUrls(allowExternal = allowExternal)
        if (urls.isEmpty() || config.token.isBlank()) return -1
        var lastCode = -1
        for (base in urls) {
            val r = request("POST", "$base/api/services/$domain/$service", config.token, data.toString())
            if (r.code in 200..299) return r.code
            lastCode = r.code
            if (r.code == 401 || r.code == 400 || r.code == 404) return r.code
        }
        return lastCode
    }

    fun isLocalReachable(config: HaConfig): Boolean {
        val locals = config.localUrls()
        if (locals.isEmpty() || config.token.isBlank()) return false
        for (base in locals) {
            val r = request("GET", "$base/api/", config.token, readTimeoutMs = 2000)
            if (r.code in 200..299) return true
        }
        return false
    }

    /**
     * Checks whether the user is currently at home before firing home-only speakers or wake-up lights.
     * - If a Home Assistant person.* entity is configured and reports != "home", returns false immediately.
     * - If homeOnlyExternal is true and no local LAN HA URL responds, returns false (even if externalUrl works!).
     */
    fun isUserAtHome(
        config: HaConfig,
        personEntityId: String,
        homeOnlyExternal: Boolean,
    ): Boolean {
        if (!config.isConfigured) return false
        val localOk = isLocalReachable(config)
        if (homeOnlyExternal && !localOk) return false
        if (personEntityId.isNotBlank()) {
            val st = getEntityState(config, personEntityId, allowExternal = true)?.optString("state", "")?.lowercase()
            if (!st.isNullOrBlank() && st != "unknown" && st != "unavailable") {
                return st == "home"
            }
        }
        return localOk || !homeOnlyExternal
    }

    /**
     * Evaluates an alarm auto-skip condition against HA (e.g. input_select.house_mode == Vacation or input_boolean.workday == off).
     */
    fun evaluateConditionMatches(config: HaConfig, entityId: String, expectedValue: String): Boolean {
        if (entityId.isBlank() || expectedValue.isBlank() || !config.isConfigured) return false
        val st = getEntityState(config, entityId, allowExternal = true)?.optString("state", "")?.trim() ?: return false
        return matchesConditionValue(st, expectedValue)
    }

    internal fun matchesConditionValue(actualState: String, expectedValue: String): Boolean {
        if (actualState.isBlank() || expectedValue.isBlank()) return false
        return expectedValue.split(",").any { token ->
            token.trim().equals(actualState.trim(), ignoreCase = true)
        }
    }

    /**
     * Pushes the next scheduled alarm to a Home Assistant input_datetime.* helper and/or custom webhook.
     */
    fun pushNextAlarm(
        config: HaConfig,
        entityId: String,
        webhookUrl: String,
        triggerMillis: Long?,
        alarm: Alarm?,
    ) {
        if (entityId.startsWith("input_datetime.") && config.isConfigured && triggerMillis != null) {
            val dt = java.time.Instant.ofEpochMilli(triggerMillis).atZone(java.time.ZoneId.systemDefault())
            val fullDt = dt.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            val timeOnly = dt.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
            val dtBody = JSONObject().put("entity_id", entityId).put("datetime", fullDt)
            val code = callServiceCode(config, "input_datetime", "set_datetime", dtBody, allowExternal = true)
            if (code !in 200..299) {
                val timeBody = JSONObject().put("entity_id", entityId).put("time", timeOnly)
                callServiceCode(config, "input_datetime", "set_datetime", timeBody, allowExternal = true)
            }
        }
        val wh = webhookUrl.trim()
        if (wh.startsWith("http")) {
            val payload = JSONObject().apply {
                put("has_alarm", triggerMillis != null && alarm != null)
                if (triggerMillis != null && alarm != null) {
                    val dt = java.time.Instant.ofEpochMilli(triggerMillis).atZone(java.time.ZoneId.systemDefault())
                    put("epoch_ms", triggerMillis)
                    put("iso", dt.toOffsetDateTime().toString())
                    put("time", alarm.formattedTime())
                    put("label", alarm.label)
                    put("speaker", alarm.haSpeakerEntityId.ifBlank { alarm.speakerType.name.lowercase() })
                    put("wake_up_light", alarm.wakeUpLightEnabled)
                    put("wake_up_areas", JSONArray(alarm.wakeUpAreaIds))
                }
            }
            postWebhook(wh, payload.toString())
        }
    }

    private fun postWebhook(urlStr: String, body: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    internal fun callServiceWithResponse(config: HaConfig, domain: String, service: String, data: JSONObject): JSONObject? {
        val urls = config.candidateUrls()
        if (urls.isEmpty() || config.token.isBlank()) return null
        for (base in urls) {
            val r = request(
                method = "POST",
                urlStr = "$base/api/services/$domain/$service?return_response=true",
                token = config.token,
                body = data.toString(),
                readTimeoutMs = 12_000,
            )
            if (r.code in 200..299) return runCatching { JSONObject(r.body) }.getOrNull()
            if (r.code == 401 || r.code == 400 || r.code == 404) return null
        }
        return null
    }

    fun setLightsBrightness(
        config: HaConfig,
        entityIds: List<String>,
        brightnessPct: Int,
        transitionSec: Int = 15,
        kelvin: Int? = null,
        allowExternal: Boolean = false,
    ): Boolean {
        if (entityIds.isEmpty()) return false
        val body = JSONObject().apply {
            put("entity_id", JSONArray(entityIds))
            put("brightness_pct", brightnessPct.coerceIn(1, 100))
            if (transitionSec > 0) put("transition", transitionSec)
            if (kelvin != null) put("color_temp_kelvin", kelvin)
        }
        if (kelvin != null) {
            if (callService(config, "light", "turn_on", body, allowExternal = allowExternal)) return true
            body.remove("color_temp_kelvin")
        }
        return callService(config, "light", "turn_on", body, allowExternal = allowExternal)
    }

    fun setSpeakerVolume(config: HaConfig, entityId: String, volumePercent: Int): Boolean {
        val body = JSONObject().apply {
            put("entity_id", entityId)
            put("volume_level", (volumePercent.coerceIn(1, 100) / 100.0))
        }
        return callService(config, "media_player", "volume_set", body)
    }

    fun playOnHaSpeaker(
        config: HaConfig,
        speakerEntityId: String,
        isMusicAssistant: Boolean,
        mediaUri: String,
        mediaType: String = "playlist",
        shuffle: Boolean = false,
        radioMode: Boolean = false,
    ): Boolean {
        if (speakerEntityId.isBlank()) return false
        val trimmed = mediaUri.trim()
        if (trimmed.isEmpty()) return false
        val norm = ClockMath.normalizeSpotifyUri(trimmed)
        // Prefer Music Assistant service when playing on a Music Assistant speaker/group
        if (isMusicAssistant) {
            if (MusicAssistantClient.playMedia(config, speakerEntityId, norm, mediaType, shuffle, radioMode)) {
                return true
            }
        }
        // Standard Home Assistant media_player.play_media fallback (Sonos, Cast, etc.)
        val body = JSONObject().apply {
            put("entity_id", speakerEntityId)
            put("media_content_id", norm)
            put("media_content_type", mediaType.ifBlank { "music" })
        }
        return callService(config, "media_player", "play_media", body)
    }

    fun stopHaSpeaker(config: HaConfig, speakerEntityId: String): Boolean {
        if (speakerEntityId.isBlank()) return false
        val body = JSONObject().put("entity_id", speakerEntityId)
        return callService(config, "media_player", "media_stop", body) ||
            callService(config, "media_player", "media_pause", body)
    }

    fun executeActions(config: HaConfig, actions: List<HaEntityAction>, allowExternal: Boolean = true): Int {
        var succeeded = 0
        for (a in actions) {
            val domain = a.entityId.substringBefore('.', "")
            if (domain.isEmpty()) continue
            val service = when {
                domain == "scene" -> "turn_on"
                domain == "script" -> "turn_on"
                a.action == "turn_off" -> "turn_off"
                a.action == "toggle" -> "toggle"
                else -> "turn_on"
            }
            if (callService(config, domain, service, JSONObject().put("entity_id", a.entityId), allowExternal = allowExternal)) {
                succeeded++
            }
        }
        return succeeded
    }

    fun getEntityState(config: HaConfig, entityId: String, allowExternal: Boolean = true): JSONObject? {
        if (entityId.isBlank() || !config.isConfigured) return null
        for (base in config.candidateUrls(allowExternal = allowExternal)) {
            val r = request("GET", "$base/api/states/$entityId", config.token)
            if (r.code in 200..299) return runCatching { JSONObject(r.body) }.getOrNull()
        }
        return null
    }

    // --- Pure generic parser (unit-tested!) ---

    internal fun parseSyncData(statesJson: String, templateOutput: String): HaCache {
        val stateArr = JSONArray(statesJson)
        val friendlyById = HashMap<String, String>()
        val stateById = HashMap<String, String>()
        val allLightIds = mutableListOf<String>()
        val mediaPlayers = mutableListOf<JSONObject>()
        val routines = mutableListOf<HaRoutineTarget>()
        val ttsList = mutableListOf<HaRoutineTarget>()
        val satellites = mutableListOf<HaRoutineTarget>()
        val roomPresence = mutableListOf<HaRoutineTarget>()
        val persons = mutableListOf<HaRoutineTarget>()
        val buttons = mutableListOf<HaRoutineTarget>()
        val conditions = mutableListOf<HaRoutineTarget>()
        val dateTimes = mutableListOf<HaRoutineTarget>()

        for (i in 0 until stateArr.length()) {
            val obj = stateArr.getJSONObject(i)
            val eid = obj.optString("entity_id")
            val st = obj.optString("state")
            val attrs = obj.optJSONObject("attributes")
            val name = attrs?.optString("friendly_name").takeUnless { it.isNullOrBlank() } ?: eid
            friendlyById[eid] = name
            stateById[eid] = st

            when {
                eid.startsWith("light.") && !isIndicatorLight(eid) -> allLightIds += eid
                eid.startsWith("media_player.") -> mediaPlayers += obj
                eid.startsWith("tts.") -> ttsList += HaRoutineTarget(eid, name, "tts")
                eid.startsWith("assist_satellite.") -> satellites += HaRoutineTarget(eid, name, "assist_satellite")
                eid.startsWith("person.") -> persons += HaRoutineTarget(eid, name, "person")
                eid.startsWith("input_datetime.") -> dateTimes += HaRoutineTarget(eid, name, "input_datetime")
                eid.startsWith("event.") && !eid.endsWith("_backup") && eid != "event.repair" -> {
                    buttons += HaRoutineTarget(eid, name, "event")
                }
                eid.startsWith("input_button.") -> {
                    buttons += HaRoutineTarget(eid, name, "input_button")
                }
                eid.startsWith("sensor.") && eid.endsWith("_action") -> {
                    buttons += HaRoutineTarget(eid, name, "sensor")
                }
                eid.startsWith("scene.") || eid.startsWith("script.") -> {
                    routines += HaRoutineTarget(eid, name, eid.substringBefore('.'))
                }
                eid.startsWith("input_boolean.") -> {
                    routines += HaRoutineTarget(eid, name, "input_boolean")
                    conditions += HaRoutineTarget(eid, name, "input_boolean")
                }
                eid.startsWith("input_select.") || eid.startsWith("calendar.") -> {
                    conditions += HaRoutineTarget(eid, name, eid.substringBefore('.'))
                }
                eid.startsWith("binary_sensor.") && !eid.endsWith("_battery_plus_low") && !eid.endsWith("_update_available") -> {
                    conditions += HaRoutineTarget(eid, name, "binary_sensor")
                }
                eid.startsWith("sensor.") && isRoomPresenceSensor(eid, attrs) -> {
                    roomPresence += HaRoutineTarget(eid, name, "room_presence")
                }
            }
        }

        var maEntryId = ""
        val maEntities = mutableSetOf<String>()
        val areaByEntity = HashMap<String, String>()
        val areas = mutableListOf<HaArea>()
        val assignedLights = mutableSetOf<String>()

        for (rawLine in templateOutput.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("MA_ENTRY|") -> maEntryId = line.substringAfter("MA_ENTRY|").trim()
                line.startsWith("MA_ENTS|") -> {
                    line.substringAfter("MA_ENTS|").split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach {
                        maEntities += it
                    }
                }
                line.startsWith("MP_AREA|") -> {
                    val parts = line.split("|", limit = 3)
                    if (parts.size == 3 && parts[2].isNotBlank() && parts[2] != "None") {
                        areaByEntity[parts[1].trim()] = parts[2].trim()
                    }
                }
                line.startsWith("AREA|") -> {
                    val parts = line.split("|", limit = 4)
                    if (parts.size >= 3) {
                        val areaId = parts[1].trim()
                        val areaName = parts[2].trim().ifEmpty { areaId }
                        val lightIds = if (parts.size == 4) {
                            parts[3].split(",").map { it.trim() }.filter { it.startsWith("light.") && !isIndicatorLight(it) }
                        } else emptyList()
                        if (lightIds.isNotEmpty()) {
                            val areaLights = lightIds.map { lid ->
                                assignedLights += lid
                                HaLight(lid, friendlyById[lid] ?: lid, areaId, areaName)
                            }.sortedBy { it.name.lowercase() }
                            areas += HaArea(areaId, areaName, areaLights)
                        }
                    }
                }
            }
        }

        val ungroupedLights = allLightIds
            .filter { it !in assignedLights }
            .map { HaLight(it, friendlyById[it] ?: it) }
            .sortedBy { it.name.lowercase() }

        // 100% generic speaker & speaker-group detection (works with HA groups, Sonos, Cast, Music Assistant, HEOS, etc.)
        val speakers = mediaPlayers.map { obj ->
            val eid = obj.optString("entity_id")
            val attrs = obj.optJSONObject("attributes")
            val name = friendlyById[eid] ?: eid
            val st = stateById[eid] ?: ""
            val dc = attrs?.optString("device_class", "").orEmpty()
            val isMa = eid in maEntities
            val maPlayerType = attrs?.optString("mass_player_type", "").orEmpty()
            val hasGroupMembers = (attrs?.optJSONArray("group_members")?.length() ?: 0) > 0
            val hasEntityGroup = (attrs?.optJSONArray("entity_id")?.length() ?: 0) > 0
            val isGroup = when {
                maPlayerType.equals("group", ignoreCase = true) -> true
                maPlayerType.equals("player", ignoreCase = true) -> false
                else -> hasGroupMembers || hasEntityGroup
            }
            HaSpeaker(
                entityId = eid,
                name = name,
                state = st,
                isMusicAssistant = isMa,
                isGroup = isGroup,
                areaName = areaByEntity[eid].orEmpty(),
                deviceClass = dc,
            )
        }.sortedWith(
            compareByDescending<HaSpeaker> { it.isGroup }
                .thenByDescending { it.isMusicAssistant }
                .thenByDescending { it.deviceClass == "speaker" }
                .thenByDescending { it.state != "unavailable" }
                .thenBy { it.name.lowercase() }
        )

        return HaCache(
            areas = areas.sortedBy { it.name.lowercase() },
            ungroupedLights = ungroupedLights,
            speakers = speakers,
            routineTargets = routines.sortedWith(compareBy<HaRoutineTarget> { it.domain }.thenBy { it.name.lowercase() }),
            ttsEntities = ttsList.sortedBy { it.name.lowercase() },
            assistSatellites = satellites.sortedBy { it.name.lowercase() },
            roomPresenceSensors = roomPresence.sortedBy { it.name.lowercase() },
            persons = persons.sortedBy { it.name.lowercase() },
            buttonEntities = buttons.sortedWith(compareBy<HaRoutineTarget> { it.domain }.thenBy { it.name.lowercase() }),
            conditionEntities = conditions.sortedWith(compareBy<HaRoutineTarget> { it.domain }.thenBy { it.name.lowercase() }),
            dateTimeEntities = dateTimes.sortedBy { it.name.lowercase() },
            musicAssistantEntryId = maEntryId,
        )
    }

    internal fun isIndicatorLight(entityId: String): Boolean {
        val lower = entityId.lowercase()
        return lower.endsWith("_led") ||
            lower.endsWith("_led_ring") ||
            lower.endsWith("_status_led") ||
            lower.endsWith("_status_light") ||
            lower.endsWith("_indicator") ||
            lower.endsWith("_indicator_led") ||
            lower.endsWith("_backlight") ||
            lower.contains("_drum_light")
    }

    private fun isRoomPresenceSensor(entityId: String, attrs: JSONObject?): Boolean {
        if (attrs != null && attrs.has("area_id")) return true
        val lower = entityId.lowercase()
        return (lower.contains("bermuda") && lower.endsWith("_area")) ||
            lower.contains("espresense") ||
            lower.endsWith("_room_presence")
    }

    private data class HttpResp(val code: Int, val body: String, val error: String = "")

    private fun request(
        method: String,
        urlStr: String,
        token: String,
        body: String? = null,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): HttpResp {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() } else ""
            HttpResp(code, text, if (code in 200..299) "" else "HTTP $code")
        } catch (e: Exception) {
            HttpResp(-1, "", e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    private const val SYNC_TEMPLATE =
        "{% set ma = integration_entities('music_assistant') %}" +
        "MA_ENTRY|{{ config_entry_id(ma[0]) if ma else '' }}\n" +
        "MA_ENTS|{{ ma | select('match', '^media_player\\\\.') | list | join(',') }}\n" +
        "{% for s in states.media_player %}MP_AREA|{{ s.entity_id }}|{{ area_name(s.entity_id) or '' }}\n{% endfor %}" +
        "{% for a in areas() %}AREA|{{ a }}|{{ area_name(a) }}|{{ area_entities(a) | select('match', '^light\\\\.') | list | join(',') }}\n{% endfor %}"
}
