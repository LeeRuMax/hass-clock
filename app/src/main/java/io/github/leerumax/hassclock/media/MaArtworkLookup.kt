package io.github.leerumax.hassclock.media

import android.util.Log
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.model.HaConfig
import org.json.JSONArray
import org.json.JSONObject

/** Home Assistant config + Music Assistant config entry used to look up covers. */
data class MaArtContext(val config: HaConfig, val entryId: String)

/**
 * Finds the album art of "artist – title" in Music Assistant, like the Music Assistant app shows it.
 *
 * MA's own radio artwork lookup (library, then MusicBrainz) only runs when MA itself plays the
 * stream and is not exposed by its API. So we ask MA to search the track across the user's
 * providers (HA service music_assistant.search, already configured in the app) and take the
 * best match's image: a provider CDN URL (Spotify, Deezer…) or an MA imageproxy URL, both
 * downloaded over plain HTTP(S) by [ArtworkLoader].
 *
 * Results (including misses) are cached per track, so polling does not hit MA every few seconds.
 */
object MaArtworkLookup {
    private const val TAG = "HassClockArt"
    private const val MAX_CACHE = 64

    // Plain access-ordered map with manual eviction: an anonymous LinkedHashMap subclass would make
    // Kotlin emit bridges to Java 8 Map methods (getOrDefault…, API 24) on Android 5.x.
    private val cache = LinkedHashMap<String, String>(16, 0.75f, true)

    /** Blocking (network). Returns the cover URL, or null when MA has no matching track with an image. */
    fun lookup(ctx: MaArtContext, artist: String, title: String): String? {
        if (title.isBlank() || !ctx.config.isConfigured || ctx.entryId.isBlank()) return null
        val key = NowPlayingParsers.normalizeForMatch(artist) + "|" + NowPlayingParsers.normalizeForMatch(title)
        synchronized(cache) { cache[key] }?.let { return it.ifBlank { null } }

        // Precise query first (title + artist filter), then a plain "artist title" text search
        // for Music Assistant versions without the artist parameter.
        var url: String? = search(ctx, title, artist)?.let { NowPlayingParsers.pickMaTrackArtwork(it, artist, title) }
        if (url == null) {
            val q = if (artist.isBlank()) title else "$artist $title"
            url = search(ctx, q, "")?.let { NowPlayingParsers.pickMaTrackArtwork(it, artist, title) }
        }
        Log.i(TAG, "MA cover for '$artist - $title': ${url?.let { NowPlayingParsers.redactUrl(it) } ?: "none"}")
        synchronized(cache) {
            cache[key] = url.orEmpty()
            while (cache.size > MAX_CACHE) cache.remove(cache.keys.first())
        }
        return url
    }

    private fun search(ctx: MaArtContext, name: String, artist: String): JSONObject? {
        val body = JSONObject().apply {
            put("config_entry_id", ctx.entryId)
            put("name", name)
            put("media_type", JSONArray(listOf("track")))
            if (artist.isNotBlank()) put("artist", artist)
            put("limit", 8)
        }
        return runCatching { HaClient.callServiceWithResponse(ctx.config, "music_assistant", "search", body) }.getOrNull()
    }
}
