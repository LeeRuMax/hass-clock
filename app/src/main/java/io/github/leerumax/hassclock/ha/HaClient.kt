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

data class HaServiceResult(
    val code: Int,
    val errorMessage: String = "",
) {
    val ok: Boolean get() = code in 200..299
}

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
            // Non-admin Home Assistant users receive 401/403 from /api/template; fall back to
            // non-admin WebSocket registry calls so rooms, lights, and Music Assistant still sync fully.
            val templateOut = if (tplResp.code in 200..299) {
                tplResp.body
            } else {
                HaRegistrySync.fetchRegistryTemplate(base, config.token)
            }
            val baseParsed = parseSyncData(
                statesJson = statesResp.body,
                templateOutput = templateOut,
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
    ): Int = callServiceDetailed(config, domain, service, data, allowExternal).code

    internal fun callServiceDetailed(
        config: HaConfig,
        domain: String,
        service: String,
        data: JSONObject,
        allowExternal: Boolean = true,
    ): HaServiceResult {
        val urls = config.candidateUrls(allowExternal = allowExternal)
        if (urls.isEmpty() || config.token.isBlank()) return HaServiceResult(-1, "HA not configured")
        var last = HaServiceResult(-1, "HA unreachable")
        for (base in urls) {
            val r = request("POST", "$base/api/services/$domain/$service", config.token, data.toString())
            if (r.code in 200..299) return HaServiceResult(r.code)
            val detail = extractHaErrorMessage(r.body, r.error)
            last = HaServiceResult(r.code, detail)
            // Stop immediately when HA itself answered and rejected the call (do not hammer other URLs to the same HA instance).
            // Only fall over to another URL on network failure (-1) or reverse-proxy/gateway errors (502/503/504).
            if (r.code == 400 || r.code == 401 || r.code == 403 || r.code == 404 || r.code == 500) {
                return last
            }
        }
        return last
    }

    internal fun extractHaErrorMessage(body: String, fallback: String): String {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) {
            val msg = runCatching { JSONObject(trimmed).optString("message", "").trim() }.getOrDefault("")
            if (msg.isNotEmpty()) return msg
        }
        return trimmed.take(120).ifBlank { fallback }
    }

    fun isLocalReachable(
        config: HaConfig,
        attempts: Int = 3,
        retryDelayMs: Long = 1200L,
    ): Boolean {
        val locals = config.localUrls()
        if (locals.isEmpty() || config.token.isBlank()) return false
        return retryUntilTrue(attempts = attempts, retryDelayMs = retryDelayMs) {
            locals.any { base ->
                request("GET", "$base/api/", config.token, readTimeoutMs = 2500).code in 200..299
            }
        }
    }

    internal fun retryUntilTrue(
        attempts: Int,
        retryDelayMs: Long,
        sleepFn: (Long) -> Unit = { ms -> runCatching { Thread.sleep(ms) } },
        probe: () -> Boolean,
    ): Boolean {
        val maxAttempts = attempts.coerceAtLeast(1)
        for (i in 1..maxAttempts) {
            if (probe()) return true
            if (i < maxAttempts && retryDelayMs > 0L) {
                sleepFn(retryDelayMs)
            }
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

    /**
     * Capability-aware wake-up light update:
     * - Color lights (rgb/rgbw/rgbww/hs/xy): ramp brightness + fixed sunrise RGB progression.
     * - Tunable-white lights (color_temp only): ramp brightness + optional clamped Kelvin ramp.
     * - Dimmer/on-off lights: ramp brightness only (never rejected by unsupported color fields).
     * - Unsynced legacy lights: fall back to [setLightsBrightness] graceful retry.
     */
    fun setWakeUpLights(
        config: HaConfig,
        lights: List<HaLight>,
        brightnessPct: Int,
        transitionSec: Int = 15,
        rgbColor: Triple<Int, Int, Int>? = null,
        kelvin: Int? = null,
        allowExternal: Boolean = false,
    ): Boolean {
        if (lights.isEmpty()) return false
        val bri = brightnessPct.coerceIn(1, 100)
        var anyOk = false

        val colorLights = lights.filter { it.capabilitiesSynced && it.supportsColor }
        val ctOnlyLights = lights.filter { it.capabilitiesSynced && !it.supportsColor && it.supportsColorTemp }
        val simpleLights = lights.filter { it.capabilitiesSynced && !it.supportsColor && !it.supportsColorTemp }
        val legacyLights = lights.filter { !it.capabilitiesSynced }

        if (colorLights.isNotEmpty()) {
            val body = JSONObject().apply {
                put("entity_id", JSONArray(colorLights.map { it.entityId }))
                put("brightness_pct", bri)
                if (transitionSec > 0) put("transition", transitionSec)
                if (rgbColor != null) {
                    put("rgb_color", JSONArray().apply {
                        put(rgbColor.first.coerceIn(0, 255))
                        put(rgbColor.second.coerceIn(0, 255))
                        put(rgbColor.third.coerceIn(0, 255))
                    })
                }
            }
            val ok = if (rgbColor != null) {
                callService(config, "light", "turn_on", body, allowExternal = allowExternal) || run {
                    body.remove("rgb_color")
                    callService(config, "light", "turn_on", body, allowExternal = allowExternal)
                }
            } else {
                callService(config, "light", "turn_on", body, allowExternal = allowExternal)
            }
            if (ok) anyOk = true
        }

        if (ctOnlyLights.isNotEmpty()) {
            if (kelvin != null) {
                val grouped = ctOnlyLights.groupBy { light ->
                    ClockMath.clampKelvin(kelvin, light.minColorTempKelvin, light.maxColorTempKelvin)
                }
                for ((clampedK, groupLights) in grouped) {
                    if (setLightsBrightness(
                            config = config,
                            entityIds = groupLights.map { it.entityId },
                            brightnessPct = bri,
                            transitionSec = transitionSec,
                            kelvin = clampedK,
                            allowExternal = allowExternal,
                        )
                    ) {
                        anyOk = true
                    }
                }
            } else {
                if (setLightsBrightness(
                        config = config,
                        entityIds = ctOnlyLights.map { it.entityId },
                        brightnessPct = bri,
                        transitionSec = transitionSec,
                        kelvin = null,
                        allowExternal = allowExternal,
                    )
                ) {
                    anyOk = true
                }
            }
        }

        if (simpleLights.isNotEmpty()) {
            if (setLightsBrightness(
                    config = config,
                    entityIds = simpleLights.map { it.entityId },
                    brightnessPct = bri,
                    transitionSec = transitionSec,
                    kelvin = null,
                    allowExternal = allowExternal,
                )
            ) {
                anyOk = true
            }
        }

        if (legacyLights.isNotEmpty()) {
            if (setLightsBrightness(
                    config = config,
                    entityIds = legacyLights.map { it.entityId },
                    brightnessPct = bri,
                    transitionSec = transitionSec,
                    kelvin = kelvin,
                    allowExternal = allowExternal,
                )
            ) {
                anyOk = true
            }
        }

        return anyOk
    }

    /** Refresh color/Kelvin capabilities for a single light via /api/states when cached without capabilities. */
    fun refreshLightCapabilities(config: HaConfig, light: HaLight, allowExternal: Boolean = false): HaLight {
        if (light.capabilitiesSynced) return light
        val obj = getEntityState(config, light.entityId, allowExternal = allowExternal) ?: return light
        val attrs = obj.optJSONObject("attributes") ?: return light
        return applyLightCapabilities(light, attrs)
    }

    internal fun applyLightCapabilities(base: HaLight, attrs: JSONObject?): HaLight {
        if (attrs == null) return base.copy(capabilitiesSynced = true)
        val modesArr = attrs.optJSONArray("supported_color_modes")
        val modes = mutableSetOf<String>()
        if (modesArr != null) {
            for (j in 0 until modesArr.length()) {
                val m = modesArr.optString(j).trim().lowercase()
                if (m.isNotEmpty()) modes += m
            }
        }
        val supportsColor = modes.any { it in COLOR_MODES }
        val supportsColorTemp = "color_temp" in modes
        val minK = attrs.optInt("min_color_temp_kelvin", 0).takeIf { it > 0 }
            ?: attrs.optInt("max_mireds", 0).takeIf { it > 0 }?.let { 1_000_000 / it }
            ?: 2000
        val maxK = attrs.optInt("max_color_temp_kelvin", 0).takeIf { it > 0 }
            ?: attrs.optInt("min_mireds", 0).takeIf { it > 0 }?.let { 1_000_000 / it }
            ?: 6500
        val lo = minOf(minK, maxK).coerceIn(1000, 10000)
        val hi = maxOf(minK, maxK).coerceIn(1000, 10000)
        return base.copy(
            supportsColor = supportsColor,
            supportsColorTemp = supportsColorTemp,
            minColorTempKelvin = lo,
            maxColorTempKelvin = hi,
            capabilitiesSynced = true,
        )
    }

    private val COLOR_MODES = setOf("rgb", "rgbw", "rgbww", "hs", "xy")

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
    ): Boolean = playOnHaSpeakerDetailed(
        config, speakerEntityId, isMusicAssistant, mediaUri, mediaType, shuffle, radioMode
    ).ok

    fun playOnHaSpeakerDetailed(
        config: HaConfig,
        speakerEntityId: String,
        isMusicAssistant: Boolean,
        mediaUri: String,
        mediaType: String = "playlist",
        shuffle: Boolean = false,
        radioMode: Boolean = false,
    ): HaServiceResult {
        if (speakerEntityId.isBlank()) return HaServiceResult(-1, "No speaker selected")
        val trimmed = mediaUri.trim()
        if (trimmed.isEmpty()) return HaServiceResult(-1, "No media selected")
        val norm = ClockMath.normalizeSpotifyUri(trimmed)
        val lowerPath = norm.substringBefore('?').lowercase()
        val isMediaSource = lowerPath.startsWith("media-source://")
        val isAudioFile = lowerPath.endsWith(".mp3") || lowerPath.endsWith(".wav") ||
            lowerPath.endsWith(".ogg") || lowerPath.endsWith(".flac") ||
            lowerPath.endsWith(".m4a") || lowerPath.endsWith(".aac")
        val isHttpUrl = lowerPath.startsWith("http://") || lowerPath.startsWith("https://")
        val effectiveType = when {
            mediaType.isBlank() -> if (isMediaSource || isAudioFile || isHttpUrl) "music" else "playlist"
            mediaType.equals("playlist", ignoreCase = true) && (isMediaSource || isAudioFile || isHttpUrl) -> "music"
            else -> mediaType
        }
        // Prefer Music Assistant service when playing non-media-source items on a Music Assistant speaker/group.
        // Local HA /media and Radio Browser media-source:// URIs are resolved natively by media_player.play_media.
        if (isMusicAssistant && !isMediaSource) {
            val maRes = MusicAssistantClient.playMediaDetailed(config, speakerEntityId, norm, effectiveType, shuffle, radioMode)
            if (maRes.ok) return maRes
            // If MA itself explicitly rejected the item (HTTP 500 e.g. "There is nothing to play here" / provider auth expired),
            // do not repeat the exact same failing call via media_player.play_media on the same MA entity.
            if (maRes.code == 500) return maRes
        }
        // Standard Home Assistant media_player.play_media (works with Cast, Sonos, ESPHome, VLC, DLNA, and HA /media!)
        val body = JSONObject().apply {
            put("entity_id", speakerEntityId)
            put("media_content_id", norm)
            put("media_content_type", effectiveType)
        }
        return callServiceDetailed(config, "media_player", "play_media", body)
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

    /** Like [getEntityState], but also returns the base URL that answered (to resolve relative entity_picture). */
    fun getEntityStateWithBase(config: HaConfig, entityId: String, allowExternal: Boolean = true): Pair<String, JSONObject>? {
        if (entityId.isBlank() || !config.isConfigured) return null
        for (base in config.candidateUrls(allowExternal = allowExternal)) {
            val r = request("GET", "$base/api/states/$entityId", config.token)
            if (r.code in 200..299) {
                val json = runCatching { JSONObject(r.body) }.getOrNull() ?: return null
                return base to json
            }
        }
        return null
    }

    // --- Pure generic parser (unit-tested!) ---

    internal fun parseSyncData(statesJson: String, templateOutput: String): HaCache {
        val stateArr = JSONArray(statesJson)
        val friendlyById = HashMap<String, String>()
        val stateById = HashMap<String, String>()
        val lightAttrsById = HashMap<String, JSONObject?>()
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
                eid.startsWith("light.") && !isIndicatorLight(eid) -> {
                    allLightIds += eid
                    lightAttrsById[eid] = attrs
                }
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
                                applyLightCapabilities(
                                    HaLight(lid, friendlyById[lid] ?: lid, areaId, areaName),
                                    lightAttrsById[lid],
                                )
                            }.sortedBy { it.name.lowercase() }
                            areas += HaArea(areaId, areaName, areaLights)
                        }
                    }
                }
            }
        }

        val ungroupedLights = allLightIds
            .filter { it !in assignedLights }
            .map { lid ->
                applyLightCapabilities(
                    HaLight(lid, friendlyById[lid] ?: lid),
                    lightAttrsById[lid],
                )
            }
            .sortedBy { it.name.lowercase() }

        // 100% generic speaker & speaker-group detection (works with HA groups, Sonos, Cast, Music Assistant, HEOS, etc.)
        val speakers = mediaPlayers.map { obj ->
            val eid = obj.optString("entity_id")
            val attrs = obj.optJSONObject("attributes")
            val name = friendlyById[eid] ?: eid
            val st = stateById[eid] ?: ""
            val dc = attrs?.optString("device_class", "").orEmpty()
            val maPlayerType = attrs?.optString("mass_player_type", "").orEmpty()
            val isMa = (eid in maEntities) || maPlayerType.isNotBlank() || !attrs?.optString("active_queue").isNullOrBlank()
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
