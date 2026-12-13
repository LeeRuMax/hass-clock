package io.github.leerumax.hassclock.spotify

import android.net.Uri
import android.util.Base64
import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.MediaCatalogItem
import io.github.leerumax.hassclock.model.SpotifyConfig
import io.github.leerumax.hassclock.model.SpotifyDevice
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

data class SpotifyAuthResult(
    val ok: Boolean,
    val config: SpotifyConfig? = null,
    val error: String = "",
)

data class ConnectPlayResult(
    val deviceId: String? = null,
    val error: String = "",
) {
    val ok: Boolean get() = !deviceId.isNullOrBlank()
}

/**
 * Direct Spotify Web API client using OAuth 2.0 PKCE (no client secret required, works in open-source apps
 * without Music Assistant). Supports browsing playlists/recent/albums/liked tracks, searching Spotify,
 * listing Spotify Connect devices, and playing/pausing/volume/shuffle directly on any Connect speaker.
 */
object SpotifyClient {

    const val REDIRECT_URI = "hassclock://spotify-callback"
    private const val AUTH_URL = "https://accounts.spotify.com/authorize"
    private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
    private const val API_BASE = "https://api.spotify.com/v1"
    private const val SCOPES =
        "user-read-private playlist-read-private playlist-read-collaborative " +
            "user-library-read user-read-recently-played " +
            "user-read-playback-state user-modify-playback-state"

    private const val CONNECT_TIMEOUT_MS = 4000
    private const val READ_TIMEOUT_MS = 8000

    fun generateCodeVerifier(): String {
        val bytes = ByteArray(48)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun codeChallengeFromVerifier(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun buildAuthorizeUri(clientId: String, verifier: String, state: String): Uri {
        val challenge = codeChallengeFromVerifier(verifier)
        return Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", clientId.trim())
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", state)
            .build()
    }

    fun exchangeCodeForToken(current: SpotifyConfig, code: String, verifier: String): SpotifyAuthResult {
        val form = mapOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
            "client_id" to current.clientId.trim(),
            "code_verifier" to verifier,
        )
        val resp = postForm(TOKEN_URL, form)
        if (resp.code !in 200..299) {
            return SpotifyAuthResult(false, error = "Spotify token error (${resp.code}): ${resp.body.take(160)}")
        }
        val obj = runCatching { JSONObject(resp.body) }.getOrNull()
            ?: return SpotifyAuthResult(false, error = "Invalid token JSON")
        val access = obj.optString("access_token", "")
        val refresh = obj.optString("refresh_token", current.refreshToken)
        val expiresIn = obj.optLong("expires_in", 3600L)
        if (access.isBlank()) return SpotifyAuthResult(false, error = "Empty access_token")

        val profileResp = apiRequest("GET", "$API_BASE/me", access)
        val displayName = runCatching { JSONObject(profileResp.body).optString("display_name", "") }.getOrDefault("")
            .ifBlank { runCatching { JSONObject(profileResp.body).optString("id", "") }.getOrDefault("") }

        val updated = current.copy(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochMs = System.currentTimeMillis() + (expiresIn - 60L).coerceAtLeast(60L) * 1000L,
            userDisplayName = displayName,
            pendingVerifier = "",
            pendingState = "",
        )
        return SpotifyAuthResult(true, config = updated)
    }

    fun refreshIfNeeded(current: SpotifyConfig, onUpdated: (SpotifyConfig) -> Unit): SpotifyConfig? {
        if (!current.isConnected) return null
        if (current.accessToken.isNotBlank() && System.currentTimeMillis() < current.expiresAtEpochMs) {
            return current
        }
        if (current.refreshToken.isBlank() || current.clientId.isBlank()) return null

        val form = mapOf(
            "grant_type" to "refresh_token",
            "refresh_token" to current.refreshToken,
            "client_id" to current.clientId.trim(),
        )
        val resp = postForm(TOKEN_URL, form)
        if (resp.code !in 200..299) return null
        val obj = runCatching { JSONObject(resp.body) }.getOrNull() ?: return null
        val access = obj.optString("access_token", "")
        if (access.isBlank()) return null
        val refresh = obj.optString("refresh_token", "").ifBlank { current.refreshToken }
        val expiresIn = obj.optLong("expires_in", 3600L)
        val updated = current.copy(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochMs = System.currentTimeMillis() + (expiresIn - 60L).coerceAtLeast(60L) * 1000L,
        )
        onUpdated(updated)
        return updated
    }

    fun getUserPlaylists(cfg: SpotifyConfig, onUpdated: (SpotifyConfig) -> Unit): List<MediaCatalogItem> {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return emptyList()
        val resp = apiRequest("GET", "$API_BASE/me/playlists?limit=50", fresh.accessToken)
        if (resp.code !in 200..299) return emptyList()
        return parsePlaylists(resp.body)
    }

    fun getRecentlyPlayed(cfg: SpotifyConfig, onUpdated: (SpotifyConfig) -> Unit): List<MediaCatalogItem> {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return emptyList()
        val resp = apiRequest("GET", "$API_BASE/me/player/recently-played?limit=25", fresh.accessToken)
        if (resp.code !in 200..299) return emptyList()
        return parseRecentlyPlayed(resp.body)
    }

    fun getSavedAlbums(cfg: SpotifyConfig, onUpdated: (SpotifyConfig) -> Unit): List<MediaCatalogItem> {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return emptyList()
        val resp = apiRequest("GET", "$API_BASE/me/albums?limit=30", fresh.accessToken)
        if (resp.code !in 200..299) return emptyList()
        return parseSavedAlbums(resp.body)
    }

    fun getSavedTracks(cfg: SpotifyConfig, onUpdated: (SpotifyConfig) -> Unit): List<MediaCatalogItem> {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return emptyList()
        val resp = apiRequest("GET", "$API_BASE/me/tracks?limit=30", fresh.accessToken)
        if (resp.code !in 200..299) return emptyList()
        return parseSavedTracks(resp.body)
    }

    fun search(cfg: SpotifyConfig, query: String, onUpdated: (SpotifyConfig) -> Unit): List<MediaCatalogItem> {
        val q = query.trim()
        if (q.isEmpty()) return getUserPlaylists(cfg, onUpdated)
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return emptyList()
        val enc = URLEncoder.encode(q, "UTF-8")
        val resp = apiRequest("GET", "$API_BASE/search?q=$enc&type=playlist,album,track&limit=12", fresh.accessToken)
        if (resp.code !in 200..299) return emptyList()
        return parseSearch(resp.body)
    }

    fun getDevices(cfg: SpotifyConfig, onUpdated: (SpotifyConfig) -> Unit): List<SpotifyDevice> {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return emptyList()
        val resp = apiRequest("GET", "$API_BASE/me/player/devices", fresh.accessToken)
        if (resp.code !in 200..299) return emptyList()
        return parseDevices(resp.body)
    }

    /**
     * Resolves a Spotify Connect device by ID or name and starts playback of a Spotify URI
     * (playlist/album/artist as context_uri, track/episode as uris).
     */
    fun playOnConnectDevice(
        cfg: SpotifyConfig,
        preferredDeviceId: String,
        preferredDeviceName: String,
        spotifyUri: String,
        volumePercent: Int,
        shuffle: Boolean = false,
        onUpdated: (SpotifyConfig) -> Unit,
    ): String? = playOnConnectDeviceDetailed(
        cfg, preferredDeviceId, preferredDeviceName, spotifyUri, volumePercent, shuffle, onUpdated
    ).deviceId

    fun playOnConnectDeviceDetailed(
        cfg: SpotifyConfig,
        preferredDeviceId: String,
        preferredDeviceName: String,
        spotifyUri: String,
        volumePercent: Int,
        shuffle: Boolean = false,
        onUpdated: (SpotifyConfig) -> Unit,
    ): ConnectPlayResult {
        val canonicalUri = ClockMath.toSpotifyAppUri(spotifyUri)
        if (canonicalUri.isBlank()) return ConnectPlayResult(error = "Invalid Spotify URI")
        val fresh = refreshIfNeeded(cfg, onUpdated)
            ?: return ConnectPlayResult(error = "Spotify sign-in expired")
        val devices = getDevices(fresh, onUpdated)
        if (devices.isEmpty()) {
            return ConnectPlayResult(error = "No active Spotify Connect devices")
        }
        val target = matchConnectDevice(devices, preferredDeviceId, preferredDeviceName)
            ?: return ConnectPlayResult(
                error = "Spotify Connect: ${preferredDeviceName.ifBlank { "speaker" }} offline",
            )
        val devId = target.id
        val qDev = URLEncoder.encode(devId, "UTF-8")

        // Pre-set volume/shuffle when device is already active
        if (target.isActive) {
            apiRequest("PUT", "$API_BASE/me/player/volume?volume_percent=${volumePercent.coerceIn(1, 100)}&device_id=$qDev", fresh.accessToken, "")
            if (shuffle) {
                apiRequest("PUT", "$API_BASE/me/player/shuffle?state=true&device_id=$qDev", fresh.accessToken, "")
            }
        }

        val body = JSONObject().apply {
            if (canonicalUri.startsWith("spotify:track:") || canonicalUri.startsWith("spotify:episode:")) {
                put("uris", JSONArray().put(canonicalUri))
            } else {
                put("context_uri", canonicalUri)
            }
        }
        var playResp = apiRequest("PUT", "$API_BASE/me/player/play?device_id=$qDev", fresh.accessToken, body.toString())

        // Inactive Connect speakers often reject direct /play with 404 until playback is transferred first
        if (playResp.code !in 200..299) {
            val transferBody = JSONObject()
                .put("device_ids", JSONArray().put(devId))
                .put("play", false)
                .toString()
            val tr = apiRequest("PUT", "$API_BASE/me/player", fresh.accessToken, transferBody)
            if (tr.code in 200..299) {
                runCatching { Thread.sleep(400L) }
                playResp = apiRequest("PUT", "$API_BASE/me/player/play?device_id=$qDev", fresh.accessToken, body.toString())
            }
        }

        if (playResp.code !in 200..299) {
            val apiMsg = runCatching {
                JSONObject(playResp.body).optJSONObject("error")?.optString("message", "").orEmpty()
            }.getOrDefault("").ifBlank { "HTTP ${playResp.code}" }
            return ConnectPlayResult(error = "Spotify: $apiMsg")
        }

        // Apply volume & shuffle after playback activates on previously idle devices
        if (!target.isActive) {
            apiRequest("PUT", "$API_BASE/me/player/volume?volume_percent=${volumePercent.coerceIn(1, 100)}&device_id=$qDev", fresh.accessToken, "")
            if (shuffle) {
                apiRequest("PUT", "$API_BASE/me/player/shuffle?state=true&device_id=$qDev", fresh.accessToken, "")
            }
        }
        return ConnectPlayResult(deviceId = devId)
    }

    /**
     * Resolves a Music Assistant library item (e.g. `library://playlist/2401` titled `"Carly's Christmas"`)
     * to a canonical `spotify:...` URI via the user's Spotify playlists or Spotify search.
     */
    fun resolveUriByTitle(
        cfg: SpotifyConfig,
        title: String,
        mediaType: String,
        cachedPlaylists: List<MediaCatalogItem> = emptyList(),
        onUpdated: (SpotifyConfig) -> Unit,
    ): String? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty() || !cfg.isConnected) return null

        // 1. Instant match in locally cached Spotify playlists (0ms)
        matchCatalogItemByTitle(cachedPlaylists, cleanTitle, mediaType)?.let {
            val appUri = ClockMath.toSpotifyAppUri(it.uri)
            if (appUri.isNotBlank()) return appUri
        }

        // 2. Refresh user playlists for playlist items
        if (mediaType.isBlank() || mediaType.equals("playlist", ignoreCase = true)) {
            val userPlaylists = getUserPlaylists(cfg, onUpdated)
            matchCatalogItemByTitle(userPlaylists, cleanTitle, "playlist")?.let {
                val appUri = ClockMath.toSpotifyAppUri(it.uri)
                if (appUri.isNotBlank()) return appUri
            }
        }

        // 3. Fallback to Spotify catalog search
        val searched = search(cfg, cleanTitle, onUpdated)
        matchCatalogItemByTitle(searched, cleanTitle, mediaType)?.let {
            val appUri = ClockMath.toSpotifyAppUri(it.uri)
            if (appUri.isNotBlank()) return appUri
        }
        return null
    }

    internal fun matchConnectDevice(
        devices: List<SpotifyDevice>,
        preferredDeviceId: String,
        preferredDeviceName: String,
    ): SpotifyDevice? {
        if (devices.isEmpty()) return null
        val prefId = preferredDeviceId.trim()
        val prefName = preferredDeviceName.trim()
        if (prefId.isNotEmpty()) {
            devices.firstOrNull { it.id == prefId }?.let { return it }
        }
        if (prefName.isNotEmpty()) {
            val normPref = normalizeDeviceName(prefName)
            devices.firstOrNull { it.name.equals(prefName, ignoreCase = true) }?.let { return it }
            if (normPref.isNotEmpty()) {
                devices.firstOrNull { normalizeDeviceName(it.name) == normPref }?.let { return it }
            }
            devices.firstOrNull { it.name.contains(prefName, ignoreCase = true) }?.let { return it }
            if (normPref.length >= 3) {
                devices.firstOrNull { dev ->
                    val normDev = normalizeDeviceName(dev.name)
                    normDev.length >= 3 && (normDev.contains(normPref) || normPref.contains(normDev))
                }?.let { return it }
            }
            return null
        }
        return devices.firstOrNull { it.isActive } ?: devices.firstOrNull()
    }

    internal fun findPhoneConnectDevice(devices: List<SpotifyDevice>): SpotifyDevice? =
        devices.firstOrNull { it.type.equals("Smartphone", ignoreCase = true) && it.isActive }
            ?: devices.firstOrNull { it.type.equals("Smartphone", ignoreCase = true) }

    internal fun matchCatalogItemByTitle(
        items: List<MediaCatalogItem>,
        title: String,
        mediaType: String,
    ): MediaCatalogItem? {
        val target = title.trim()
        if (target.isEmpty() || items.isEmpty()) return null
        val wantType = mediaType.trim().lowercase()
        val typeFiltered = if (wantType.isNotEmpty()) {
            items.filter { it.mediaType.equals(wantType, ignoreCase = true) }.ifEmpty { items }
        } else items
        typeFiltered.firstOrNull { it.title.trim().equals(target, ignoreCase = true) }?.let { return it }
        val normTarget = target.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
        if (normTarget.length >= 3) {
            typeFiltered.firstOrNull {
                it.title.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim() == normTarget
            }?.let { return it }
        }
        return null
    }

    private fun normalizeDeviceName(name: String): String = name.trim().lowercase()
        .replace(Regex("""\s+(speaker|media player|audio|cast|player)$"""), "")
        .replace(Regex("""\s+"""), " ")
        .trim()

    fun setConnectVolume(cfg: SpotifyConfig, deviceId: String, volumePercent: Int, onUpdated: (SpotifyConfig) -> Unit): Boolean {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return false
        val qDev = URLEncoder.encode(deviceId, "UTF-8")
        val r = apiRequest("PUT", "$API_BASE/me/player/volume?volume_percent=${volumePercent.coerceIn(1, 100)}&device_id=$qDev", fresh.accessToken, "")
        return r.code in 200..299
    }

    fun isActivelyPlaying(cfg: SpotifyConfig, onUpdated: (SpotifyConfig) -> Unit): Boolean {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return false
        val r = apiRequest("GET", "$API_BASE/me/player", fresh.accessToken)
        if (r.code !in 200..299 || r.body.isBlank()) return false
        return runCatching { JSONObject(r.body).optBoolean("is_playing", false) }.getOrDefault(false)
    }

    /** Current track for the ringing screen (title, artists, album, cover), or null if nothing plays. */
    fun getCurrentlyPlaying(
        cfg: SpotifyConfig,
        onUpdated: (SpotifyConfig) -> Unit,
    ): io.github.leerumax.hassclock.media.NowPlayingParsers.Track? {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return null
        val r = apiRequest("GET", "$API_BASE/me/player/currently-playing?additional_types=track,episode", fresh.accessToken)
        if (r.code !in 200..299) return null // 204 = nothing playing
        return io.github.leerumax.hassclock.media.NowPlayingParsers.parseSpotifyCurrentlyPlaying(r.body)
    }

    fun pausePlayback(cfg: SpotifyConfig, deviceId: String = "", onUpdated: (SpotifyConfig) -> Unit): Boolean {
        val fresh = refreshIfNeeded(cfg, onUpdated) ?: return false
        val url = if (deviceId.isNotBlank()) {
            "$API_BASE/me/player/pause?device_id=${URLEncoder.encode(deviceId, "UTF-8")}"
        } else {
            "$API_BASE/me/player/pause"
        }
        val r = apiRequest("PUT", url, fresh.accessToken, "")
        return r.code in 200..299
    }

    // --- Pure parsers (unit-tested!) ---

    internal fun parsePlaylists(json: String): List<MediaCatalogItem> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<MediaCatalogItem>()
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val name = it.optString("name", "").trim()
            val uri = it.optString("uri", "").trim()
            if (name.isEmpty() || uri.isEmpty()) continue
            val owner = it.optJSONObject("owner")?.optString("display_name", "").orEmpty()
            val total = it.optJSONObject("tracks")?.optInt("total", -1) ?: -1
            val sub = buildString {
                if (owner.isNotBlank()) append(owner)
                if (total >= 0) {
                    if (isNotEmpty()) append(" • ")
                    append("$total tracks")
                }
            }.ifBlank { "Playlist" }
            out += MediaCatalogItem(name, sub, uri, "playlist")
        }
        return out
    }

    internal fun parseRecentlyPlayed(json: String): List<MediaCatalogItem> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val seen = linkedSetOf<String>()
        val out = mutableListOf<MediaCatalogItem>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val track = item.optJSONObject("track") ?: continue
            val uri = track.optString("uri", "").trim()
            val name = track.optString("name", "").trim()
            if (uri.isEmpty() || name.isEmpty() || !seen.add(uri)) continue
            val artist = firstArtist(track.optJSONArray("artists"))
            out += MediaCatalogItem(name, artist.ifBlank { "Track" }, uri, "track")
        }
        return out
    }

    internal fun parseSavedAlbums(json: String): List<MediaCatalogItem> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<MediaCatalogItem>()
        for (i in 0 until arr.length()) {
            val alb = arr.optJSONObject(i)?.optJSONObject("album") ?: continue
            val name = alb.optString("name", "").trim()
            val uri = alb.optString("uri", "").trim()
            if (name.isEmpty() || uri.isEmpty()) continue
            val artist = firstArtist(alb.optJSONArray("artists"))
            out += MediaCatalogItem(name, artist.ifBlank { "Album" }, uri, "album")
        }
        return out
    }

    internal fun parseSavedTracks(json: String): List<MediaCatalogItem> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<MediaCatalogItem>()
        for (i in 0 until arr.length()) {
            val tr = arr.optJSONObject(i)?.optJSONObject("track") ?: continue
            val name = tr.optString("name", "").trim()
            val uri = tr.optString("uri", "").trim()
            if (name.isEmpty() || uri.isEmpty()) continue
            val artist = firstArtist(tr.optJSONArray("artists"))
            out += MediaCatalogItem(name, artist.ifBlank { "Liked track" }, uri, "track")
        }
        return out
    }

    internal fun parseSearch(json: String): List<MediaCatalogItem> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<MediaCatalogItem>()
        root.optJSONObject("playlists")?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val name = it.optString("name", "").trim()
                val uri = it.optString("uri", "").trim()
                if (name.isNotEmpty() && uri.isNotEmpty()) {
                    val owner = it.optJSONObject("owner")?.optString("display_name", "").orEmpty()
                    out += MediaCatalogItem(name, "Playlist" + if (owner.isNotBlank()) " • $owner" else "", uri, "playlist")
                }
            }
        }
        root.optJSONObject("tracks")?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val name = it.optString("name", "").trim()
                val uri = it.optString("uri", "").trim()
                if (name.isNotEmpty() && uri.isNotEmpty()) {
                    val artist = firstArtist(it.optJSONArray("artists"))
                    out += MediaCatalogItem(name, "Track" + if (artist.isNotBlank()) " • $artist" else "", uri, "track")
                }
            }
        }
        root.optJSONObject("albums")?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val name = it.optString("name", "").trim()
                val uri = it.optString("uri", "").trim()
                if (name.isNotEmpty() && uri.isNotEmpty()) {
                    val artist = firstArtist(it.optJSONArray("artists"))
                    out += MediaCatalogItem(name, "Album" + if (artist.isNotBlank()) " • $artist" else "", uri, "album")
                }
            }
        }
        return out
    }

    internal fun parseDevices(json: String): List<SpotifyDevice> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("devices") ?: return emptyList()
        val out = mutableListOf<SpotifyDevice>()
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            val id = d.optString("id", "").trim()
            val name = d.optString("name", "").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            out += SpotifyDevice(
                id = id,
                name = name,
                type = d.optString("type", "Speaker"),
                isActive = d.optBoolean("is_active", false),
                volumePercent = d.optInt("volume_percent", 50),
            )
        }
        return out.sortedWith(compareByDescending<SpotifyDevice> { it.isActive }.thenBy { it.name.lowercase() })
    }

    private fun firstArtist(arr: JSONArray?): String =
        if (arr != null && arr.length() > 0) arr.optJSONObject(0)?.optString("name", "").orEmpty() else ""

    private data class Resp(val code: Int, val body: String)

    private fun postForm(urlStr: String, fields: Map<String, String>): Resp {
        val encoded = fields.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val s = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (s != null) BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() } else ""
            Resp(code, text)
        } catch (e: Exception) {
            Resp(-1, e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }

    private fun apiRequest(method: String, urlStr: String, accessToken: String, jsonBody: String? = null): Resp {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Accept", "application/json")
                if (jsonBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val s = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (s != null) BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() } else ""
            Resp(code, text)
        } catch (e: Exception) {
            Resp(-1, e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }
}
