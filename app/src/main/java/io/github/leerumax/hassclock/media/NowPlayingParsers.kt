package io.github.leerumax.hassclock.media

import org.json.JSONObject

/** Pure parsers for the "now playing" metadata (unit-tested). */
object NowPlayingParsers {

    data class Track(
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val artworkUrl: String = "",
        /** Second choice when [artworkUrl] cannot be loaded (HA: the direct image URL). */
        val artworkFallbackUrl: String = "",
    )

    /**
     * Home Assistant media_player state (GET /api/states/<entity>):
     * media_title, media_artist (or media_album_artist), media_album_name / media_series_title /
     * media_channel, entity_picture / entity_picture_local.
     *
     * When the player says its image is "remotely accessible" (Music Assistant does), HA puts the
     * DIRECT image URL in entity_picture — for the MA add-on often an internal address such as
     * http://172.30.32.1:8095/imageproxy?… that the phone cannot reach — and the HA proxy URL
     * (/api/media_player_proxy/…) in entity_picture_local. The proxy goes through HA, which the
     * phone can reach, so it is tried first; the direct URL is kept as fallback.
     */
    fun parseHaMediaPlayer(state: JSONObject): Track {
        val a = state.optJSONObject("attributes") ?: return Track()
        fun s(key: String) = a.optString(key, "").trim().takeUnless { it == "null" }.orEmpty()
        val local = s("entity_picture_local")
        val picture = s("entity_picture")
        return Track(
            title = s("media_title"),
            artist = s("media_artist").ifBlank { s("media_album_artist") },
            album = s("media_album_name").ifBlank { s("media_series_title") }.ifBlank { s("media_channel") },
            artworkUrl = local.ifBlank { picture },
            artworkFallbackUrl = if (local.isNotBlank() && picture != local) picture else "",
        )
    }

    /** URL without its query string (tokens), safe to log. */
    fun redactUrl(url: String): String = url.substringBefore('?').let { if (it.length < url.length) "$it?…" else it }

    /**
     * Spotify GET /v1/me/player/currently-playing. Tracks: item.name / item.artists / item.album.
     * Podcast episodes: item.name / item.show.name / item.images. Returns null when nothing is playing.
     */
    fun parseSpotifyCurrentlyPlaying(json: String): Track? {
        if (json.isBlank()) return null
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val item = root.optJSONObject("item") ?: return null
        val title = item.optString("name", "").trim()
        val artistsArr = item.optJSONArray("artists")
        val artists = buildList {
            if (artistsArr != null) for (i in 0 until artistsArr.length()) {
                val n = artistsArr.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                if (n.isNotEmpty()) add(n)
            }
        }.joinToString(", ")
        val album = item.optJSONObject("album")
        val show = item.optJSONObject("show")
        val images = album?.optJSONArray("images") ?: item.optJSONArray("images") ?: show?.optJSONArray("images")
        // Spotify lists images largest first; take the first one that is <= 640 px, else the first.
        var art = ""
        if (images != null && images.length() > 0) {
            art = images.optJSONObject(0)?.optString("url", "").orEmpty()
            for (i in 0 until images.length()) {
                val img = images.optJSONObject(i) ?: continue
                if (img.optInt("width", 0) in 1..640) { art = img.optString("url", art); break }
            }
        }
        return Track(
            title = title,
            artist = artists.ifBlank { show?.optString("publisher", "")?.trim().orEmpty() },
            album = album?.optString("name", "")?.trim().orEmpty().ifBlank { show?.optString("name", "")?.trim().orEmpty() },
            artworkUrl = art,
        )
    }

    /** Extracts StreamTitle from a Shoutcast/Icecast metadata block: StreamTitle='Artist - Title';StreamUrl='';… */
    fun parseIcyStreamTitle(meta: String): String {
        val m = Regex("""StreamTitle='(.*?)';""", RegexOption.DOT_MATCHES_ALL).find(meta)
            ?: Regex("""StreamTitle='(.*)'""", RegexOption.DOT_MATCHES_ALL).find(meta)
            ?: return ""
        return m.groupValues[1].trim()
    }

    /** "Artist - Title" → (artist, title). Without separator the whole string is the title. */
    fun splitArtistTitle(streamTitle: String): Pair<String, String> {
        val t = streamTitle.trim()
        for (sep in listOf(" - ", " – ", " — ")) {
            val i = t.indexOf(sep)
            if (i > 0 && i < t.length - sep.length) {
                return t.substring(0, i).trim() to t.substring(i + sep.length).trim()
            }
        }
        return "" to t
    }

    /** Resolves an HA entity_picture (relative or absolute) against the HA base URL that answered. */
    fun resolveHaPictureUrl(base: String, picture: String): String {
        val p = picture.trim()
        if (p.isEmpty()) return ""
        if (p.startsWith("http://") || p.startsWith("https://")) return p
        return base.trimEnd('/') + "/" + p.trimStart('/')
    }
}
