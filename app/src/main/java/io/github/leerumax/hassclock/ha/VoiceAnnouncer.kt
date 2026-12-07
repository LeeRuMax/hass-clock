package io.github.leerumax.hassclock.ha

import android.content.Context
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.model.HaConfig
import io.github.leerumax.hassclock.model.VoiceAnnounceConfig
import io.github.leerumax.hassclock.model.VoiceAnnounceMode
import io.github.leerumax.hassclock.util.LocaleHelper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class VoiceAnnounceResult(
    val ok: Boolean,
    val spoken: Boolean,
    val reason: String = "",
)

/**
 * Announces finished timers (or custom messages) on the right home speaker:
 * - WEBHOOK mode: posts {"text": "..."} to a local voice router webhook (e.g. Node-RED with room tracking)
 *   and reads {"ok": true, "spoken": true/false, "reason": "..."}.
 * - HA_SATELLITE mode: calls assist_satellite.announce on any Home Assistant Assist Satellite (e.g. Voice PE).
 * - HA_TTS mode: calls tts.speak on any Home Assistant TTS engine + media_player speaker/group.
 */
object VoiceAnnouncer {

    private const val CONNECT_TIMEOUT_MS = 2500
    private const val READ_TIMEOUT_MS = 5000

    fun formatTimerMessage(label: String, durationText: String): String {
        val clean = label.trim()
        val isGenericTime = clean.isEmpty() || clean == durationText ||
            Regex("""^\d+\s*(s|sec|sek|seg|m|min|u|h|std|uur)$""", RegexOption.IGNORE_CASE).matches(clean)
        return if (isGenericTime) {
            "Your $durationText timer is done."
        } else {
            "Your $clean timer is done."
        }
    }

    fun formatTimerMessage(context: Context, label: String, durationText: String): String {
        val lctx = LocaleHelper.localizedContext(context)
        val clean = label.trim()
        val isGenericTime = clean.isEmpty() || clean == durationText ||
            Regex("""^\d+\s*(s|sec|sek|seg|m|min|u|h|std|uur)$""", RegexOption.IGNORE_CASE).matches(clean)
        val subject = if (isGenericTime) durationText else clean
        return lctx.getString(R.string.voice_timer_done, subject)
    }

    fun announce(
        haConfig: HaConfig,
        voice: VoiceAnnounceConfig,
        text: String,
        haCache: io.github.leerumax.hassclock.model.HaCache = io.github.leerumax.hassclock.model.HaCache(),
    ): VoiceAnnounceResult {
        if (!voice.isReady || text.isBlank()) {
            return VoiceAnnounceResult(ok = false, spoken = false, reason = "not_configured")
        }
        return when (voice.mode) {
            VoiceAnnounceMode.OFF -> VoiceAnnounceResult(ok = false, spoken = false, reason = "off")
            VoiceAnnounceMode.WEBHOOK -> postWebhook(voice, text)
            VoiceAnnounceMode.HA_SATELLITE -> {
                if (!haConfig.isConfigured) return VoiceAnnounceResult(false, false, "ha_not_configured")
                val ok = HaClient.callService(
                    haConfig,
                    "assist_satellite",
                    "announce",
                    JSONObject().apply {
                        put("entity_id", voice.haSatelliteEntityId)
                        put("message", text)
                    },
                    allowExternal = false,
                )
                VoiceAnnounceResult(ok, spoken = ok, reason = if (ok) "satellite_announced" else "ha_unreachable")
            }
            VoiceAnnounceMode.HA_TTS -> {
                if (!haConfig.isConfigured) return VoiceAnnounceResult(false, false, "ha_not_configured")
                val targetSpeaker = resolveRoomSpeaker(haConfig, voice, haCache).ifBlank { voice.haSpeakerEntityId }
                if (targetSpeaker.isBlank()) return VoiceAnnounceResult(false, false, "no_speaker")
                val ok = HaClient.callService(
                    haConfig,
                    "tts",
                    "speak",
                    JSONObject().apply {
                        put("entity_id", voice.haTtsEntityId)
                        put("media_player_entity_id", targetSpeaker)
                        put("message", text)
                    },
                    allowExternal = false,
                )
                VoiceAnnounceResult(ok, spoken = ok, reason = if (ok) "tts_spoken:$targetSpeaker" else "ha_unreachable")
            }
        }
    }

    /**
     * Generic room-presence speaker routing for HA users with Bermuda / ESPresense:
     * reads the chosen room-presence sensor and finds an available speaker in that HA Area.
     */
    private fun resolveRoomSpeaker(
        haConfig: HaConfig,
        voice: VoiceAnnounceConfig,
        haCache: io.github.leerumax.hassclock.model.HaCache,
    ): String {
        if (voice.haRoomPresenceEntityId.isBlank() || haCache.speakers.isEmpty()) return ""
        val stateObj = HaClient.getEntityState(haConfig, voice.haRoomPresenceEntityId, allowExternal = false) ?: return ""
        val roomName = stateObj.optString("state", "").trim()
        if (roomName.isEmpty() || roomName.equals("unknown", true) || roomName.equals("unavailable", true)) return ""
        val match = haCache.speakers.firstOrNull { sp ->
            !sp.isGroup && sp.state != "unavailable" && sp.areaName.equals(roomName, ignoreCase = true)
        }
        return match?.entityId ?: ""
    }

    private fun postWebhook(voice: VoiceAnnounceConfig, text: String): VoiceAnnounceResult {
        val payload = JSONObject().put("text", text).toString()
        var lastReason = "unreachable"
        for (urlStr in voice.candidateWebhookUrls()) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    if (voice.webhookHeaderName.isNotBlank() && voice.webhookHeaderKey.isNotBlank()) {
                        setRequestProperty(voice.webhookHeaderName.trim(), voice.webhookHeaderKey.trim())
                    }
                    outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = if (stream != null) BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() } else ""
                if (code in 200..299) {
                    val obj = runCatching { JSONObject(body) }.getOrNull()
                    val spoken = obj?.optBoolean("spoken", true) ?: true
                    val reason = obj?.optString("reason", if (spoken) "spoken" else "suppressed") ?: "ok"
                    return VoiceAnnounceResult(ok = true, spoken = spoken, reason = reason)
                }
                lastReason = "HTTP $code"
                if (code == 401 || code == 403 || code == 400) {
                    return VoiceAnnounceResult(ok = false, spoken = false, reason = lastReason)
                }
            } catch (e: Exception) {
                lastReason = e.message ?: "network_error"
            } finally {
                conn?.disconnect()
            }
        }
        return VoiceAnnounceResult(ok = false, spoken = false, reason = lastReason)
    }
}
