package io.github.leerumax.hassclock.ha

import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.HaConfig
import io.github.leerumax.hassclock.model.MediaCatalogItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full Home Assistant Music Assistant integration via official HA services:
 * - music_assistant.get_library (playlists, radio, albums, tracks, artists, podcasts, audiobooks)
 * - music_assistant.search (searches across ALL music providers configured in Music Assistant:
 *   Spotify, Apple Music, YouTube Music, Tidal, Qobuz, Deezer, RadioBrowser, TuneIn, SoundCloud, Local, etc.)
 * - music_assistant.play_media (with shuffle & radio_mode support and graceful fallback for older MA versions)
 */
object MusicAssistantClient {

    fun getLibrary(
        config: HaConfig,
        entryId: String,
        mediaType: String,
        favoritesOnly: Boolean = false,
        orderBy: String = "last_played_desc",
        limit: Int = 40,
    ): List<MediaCatalogItem> {
        if (!config.isConfigured || entryId.isBlank()) return emptyList()
        val body = JSONObject().apply {
            put("config_entry_id", entryId)
            put("media_type", mediaType)
            put("limit", limit.coerceIn(1, 100))
            if (favoritesOnly) put("favorite", true)
            if (orderBy.isNotBlank()) put("order_by", orderBy)
        }
        val resp = HaClient.callServiceWithResponse(config, "music_assistant", "get_library", body)
            ?: if (orderBy.isNotBlank()) {
                // Retry without order_by for older Music Assistant versions or media types without last_played
                body.remove("order_by")
                HaClient.callServiceWithResponse(config, "music_assistant", "get_library", body)
            } else null
        return if (resp != null) parseLibraryResponse(resp, mediaType) else emptyList()
    }

    fun search(
        config: HaConfig,
        entryId: String,
        query: String,
        mediaTypes: List<String> = emptyList(),
        libraryOnly: Boolean = false,
        limit: Int = 12,
    ): List<MediaCatalogItem> {
        val q = query.trim()
        if (!config.isConfigured || entryId.isBlank() || q.isEmpty()) return emptyList()
        val body = JSONObject().apply {
            put("config_entry_id", entryId)
            put("name", q)
            put("limit", limit.coerceIn(1, 50))
            if (libraryOnly) put("library_only", true)
            if (mediaTypes.isNotEmpty()) put("media_type", JSONArray(mediaTypes))
        }
        val resp = HaClient.callServiceWithResponse(config, "music_assistant", "search", body)
            ?: return emptyList()
        return parseSearchResponse(resp)
    }

    fun playMedia(
        config: HaConfig,
        speakerEntityId: String,
        mediaUri: String,
        mediaType: String = "",
        shuffle: Boolean = false,
        radioMode: Boolean = false,
    ): Boolean = playMediaDetailed(config, speakerEntityId, mediaUri, mediaType, shuffle, radioMode).ok

    fun playMediaDetailed(
        config: HaConfig,
        speakerEntityId: String,
        mediaUri: String,
        mediaType: String = "",
        shuffle: Boolean = false,
        radioMode: Boolean = false,
    ): HaServiceResult {
        if (!config.isConfigured || speakerEntityId.isBlank() || mediaUri.isBlank()) {
            return HaServiceResult(-1, "Music Assistant not configured")
        }
        val maId = ClockMath.toMusicAssistantMediaId(mediaUri)
        val resolvedType = ClockMath.inferMusicAssistantMediaType(maId, mediaType.ifBlank { "playlist" })

        val body = JSONObject().apply {
            put("entity_id", speakerEntityId)
            put("media_id", maId)
            put("media_type", resolvedType)
            put("enqueue", "replace")
            if (shuffle && resolvedType != "radio") put("shuffle", true)
            if (radioMode && resolvedType != "radio") put("radio_mode", true)
        }

        val res = HaClient.callServiceDetailed(config, "music_assistant", "play_media", body)
        if (res.ok) return res

        // Fallback for older Music Assistant versions that don't accept shuffle / radio_mode fields on play_media
        if (res.code == 400 && (body.has("shuffle") || body.has("radio_mode"))) {
            body.remove("shuffle")
            body.remove("radio_mode")
            val retryRes = HaClient.callServiceDetailed(config, "music_assistant", "play_media", body)
            if (retryRes.ok) {
                if (shuffle && resolvedType != "radio") {
                    HaClient.callService(
                        config,
                        "media_player",
                        "shuffle_set",
                        JSONObject().put("entity_id", speakerEntityId).put("shuffle", true),
                    )
                }
                return retryRes
            }
            return retryRes
        }
        return res
    }

    // --- Pure unit-tested parsers ---

    internal fun parseLibraryResponse(root: JSONObject, defaultMediaType: String): List<MediaCatalogItem> {
        val container = root.optJSONObject("service_response") ?: root
        val arr = container.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<MediaCatalogItem>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val item = parseItem(arr.optJSONObject(i) ?: continue, defaultMediaType) ?: continue
            if (seen.add(item.uri)) out += item
        }
        return out
    }

    internal fun parseSearchResponse(root: JSONObject): List<MediaCatalogItem> {
        val container = root.optJSONObject("service_response") ?: root
        val buckets = listOf(
            "radio" to "radio",
            "playlists" to "playlist",
            "albums" to "album",
            "tracks" to "track",
            "artists" to "artist",
            "podcasts" to "podcast",
            "audiobooks" to "audiobook",
        )
        val out = mutableListOf<MediaCatalogItem>()
        val seen = HashSet<String>()
        for ((key, mType) in buckets) {
            val arr = container.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val item = parseItem(arr.optJSONObject(i) ?: continue, mType) ?: continue
                if (seen.add(item.uri)) out += item
            }
        }
        return out
    }

    private fun parseItem(obj: JSONObject, defaultMediaType: String): MediaCatalogItem? {
        val title = obj.optString("name", "").trim()
        val uri = obj.optString("uri", "").trim()
        if (title.isEmpty() || uri.isEmpty()) return null

        val mType = obj.optString("media_type", defaultMediaType).ifBlank { defaultMediaType }.lowercase()
        val favorite = obj.optBoolean("favorite", false)
        val version = obj.optString("version", "").trim()
        val artists = extractArtistNames(obj.optJSONArray("artists"))
        val albumName = obj.optJSONObject("album")?.optString("name", "")?.trim().orEmpty()
        val provider = providerLabelFromUri(uri)

        val parts = mutableListOf<String>()
        if (favorite) parts += "★"
        if (artists.isNotEmpty()) parts += artists
        else if (albumName.isNotEmpty()) parts += albumName
        if (version.isNotEmpty() && !title.contains(version, ignoreCase = true)) parts += version
        if (provider.isNotEmpty()) parts += provider
        parts += typeLabel(mType)

        return MediaCatalogItem(
            title = title,
            subtitle = parts.joinToString(" • "),
            uri = uri,
            mediaType = mType,
            source = "ma",
        )
    }

    private fun extractArtistNames(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return ""
        val names = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
            if (n.isNotEmpty()) names += n
        }
        return names.joinToString(", ")
    }

    internal fun providerLabelFromUri(uri: String): String {
        val scheme = uri.substringBefore("://", "").lowercase()
        return when {
            scheme.startsWith("spotify") -> "Spotify"
            scheme.startsWith("apple_music") -> "Apple Music"
            scheme.startsWith("ytmusic") || scheme.startsWith("youtube") -> "YouTube Music"
            scheme.startsWith("tidal") -> "Tidal"
            scheme.startsWith("qobuz") -> "Qobuz"
            scheme.startsWith("deezer") -> "Deezer"
            scheme.startsWith("soundcloud") -> "SoundCloud"
            scheme.startsWith("radiobrowser") -> "RadioBrowser"
            scheme.startsWith("tunein") -> "TuneIn"
            scheme.startsWith("plex") -> "Plex"
            scheme.startsWith("jellyfin") -> "Jellyfin"
            scheme.startsWith("subsonic") || scheme.startsWith("opensubsonic") -> "Subsonic"
            scheme.startsWith("filesystem") -> "Local"
            scheme.startsWith("audible") -> "Audible"
            scheme.startsWith("audiobookshelf") -> "Audiobookshelf"
            scheme == "library" || scheme.isEmpty() -> ""
            else -> scheme.replaceFirstChar { it.uppercase() }
        }
    }

    private fun typeLabel(mediaType: String): String = when (mediaType) {
        "radio" -> "Radio"
        "playlist" -> "Playlist"
        "album" -> "Album"
        "track" -> "Track"
        "artist" -> "Artist"
        "podcast" -> "Podcast"
        "audiobook" -> "Audiobook"
        else -> mediaType.replaceFirstChar { it.uppercase() }
    }
}
