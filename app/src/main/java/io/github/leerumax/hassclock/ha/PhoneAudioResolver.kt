package io.github.leerumax.hassclock.ha

import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Resolves radio stations (from Music Assistant RadioBrowser / library radio items or direct HTTP URLs)
 * to a direct streamable HTTPS audio URL so HassClock can play Music Assistant radio stations directly
 * on the phone over 4G/5G/Wi-Fi — even when away from home.
 */
object PhoneAudioResolver {

    /** Station name + logo found while resolving a stream URL (for the "now playing" screen). */
    data class StationInfo(val name: String, val faviconUrl: String)

    private val stationInfoByStreamUrl = java.util.concurrent.ConcurrentHashMap<String, StationInfo>()

    /** Station info remembered for a stream URL returned by [resolveDirectStreamUrl], if any. */
    fun stationInfoFor(streamUrl: String): StationInfo? = stationInfoByStreamUrl[streamUrl]

    private val RB_SERVERS = listOf(
        "https://de1.api.radio-browser.info",
        "https://nl1.api.radio-browser.info",
    )

    fun resolveDirectStreamUrl(uri: String, title: String, mediaType: String): String? {
        val clean = uri.trim()
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            return clean
        }

        // 1. Direct radiobrowser://radio/<uuid> lookup
        val uuidMatch = Regex("""radiobrowser://[^/]+/([0-9a-fA-F-]{12,})""").find(clean)
        if (uuidMatch != null) {
            val uuid = uuidMatch.groupValues[1]
            for (srv in RB_SERVERS) {
                val url = queryRadioBrowserFirstStream("$srv/json/stations/byuuid/$uuid")
                if (url != null) return url
            }
        }

        // 2. Music Assistant library radio item (library://radio/...) or radio mediaType -> search RadioBrowser by exact station name
        val isRadio = mediaType.equals("radio", ignoreCase = true) ||
            clean.startsWith("library://radio/") ||
            clean.startsWith("radiobrowser://") ||
            clean.startsWith("tunein://")
        val name = title.trim()
        if (isRadio && name.isNotBlank()) {
            val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            for (srv in RB_SERVERS) {
                val exact = queryRadioBrowserFirstStream("$srv/json/stations/bynameexact/$encoded?limit=3&order=clickcount&reverse=true")
                if (exact != null) return exact
                val fuzzy = queryRadioBrowserFirstStream("$srv/json/stations/byname/$encoded?limit=3&order=clickcount&reverse=true")
                if (fuzzy != null) return fuzzy
            }
        }

        return null
    }

    private fun queryRadioBrowserFirstStream(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2500
                readTimeout = 4000
                setRequestProperty("User-Agent", io.github.leerumax.hassclock.util.AppUserAgent.value)
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val info = StationInfo(
                    name = obj.optString("name", "").trim(),
                    faviconUrl = obj.optString("favicon", "").trim(),
                )
                val resolved = obj.optString("url_resolved", "").trim()
                if (resolved.startsWith("https://") || resolved.startsWith("http://")) {
                    stationInfoByStreamUrl[resolved] = info
                    return resolved
                }
                val raw = obj.optString("url", "").trim()
                if (raw.startsWith("https://") || raw.startsWith("http://")) {
                    stationInfoByStreamUrl[raw] = info
                    return raw
                }
            }
            null
        } catch (e: Exception) {
            // Was silently swallowed: log it, otherwise "stream unavailable" cannot be diagnosed.
            runCatching { android.util.Log.w("HassClockStream", "RadioBrowser lookup failed: $urlStr", e) }
            null
        } finally {
            conn?.disconnect()
        }
    }
}
