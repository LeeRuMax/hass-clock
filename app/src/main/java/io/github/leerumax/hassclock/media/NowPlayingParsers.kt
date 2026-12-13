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

    /**
     * Picks the cover of the Music Assistant track matching [artist] / [title] in a
     * `music_assistant.search` response (HA service_response: tracks[] with name, image,
     * artists[].name and album.image). The title must match; the artist too when known.
     * Returns the track image, else its album image, else null.
     */
    fun pickMaTrackArtwork(root: JSONObject, artist: String, title: String): String? {
        val container = root.optJSONObject("service_response") ?: root
        val tracks = container.optJSONArray("tracks") ?: return null
        val wantTitle = normalizeForMatch(title)
        val wantArtist = normalizeForMatch(artist)
        if (wantTitle.isEmpty()) return null
        var best: String? = null
        var bestScore = 0
        for (i in 0 until tracks.length()) {
            val t = tracks.optJSONObject(i) ?: continue
            val name = normalizeForMatch(t.optString("name", ""))
            val titleScore = when {
                name.isEmpty() -> 0
                name == wantTitle -> 3
                name.contains(wantTitle) || wantTitle.contains(name) -> 1
                else -> 0
            }
            if (titleScore == 0) continue
            var artistScore = 0
            val artists = t.optJSONArray("artists")
            if (artists != null) for (j in 0 until artists.length()) {
                val a = normalizeForMatch(artists.optJSONObject(j)?.optString("name", "").orEmpty())
                if (a.isEmpty() || wantArtist.isEmpty()) continue
                val s = when {
                    a == wantArtist -> 3
                    a.contains(wantArtist) || wantArtist.contains(a) -> 2
                    else -> 0
                }
                if (s > artistScore) artistScore = s
            }
            if (wantArtist.isNotEmpty() && artistScore == 0) continue
            val image = t.optString("image", "").trim().takeUnless { it == "null" }.orEmpty()
                .ifBlank { t.optJSONObject("album")?.optString("image", "")?.trim()?.takeUnless { it == "null" }.orEmpty() }
            if (image.isBlank()) continue
            // Prefer the exact title over versions that only match once "(Radio Edit)" etc. are stripped.
            val exactBonus = if (t.optString("name", "").trim().equals(title.trim(), ignoreCase = true)) 1 else 0
            val score = titleScore + artistScore + exactBonus
            if (score > bestScore) { bestScore = score; best = image }
        }
        return best
    }

    /** Lowercase, no accents, no "(…)" / "[…]" / "feat." parts, punctuation collapsed to single spaces. */
    fun normalizeForMatch(s: String): String {
        var t = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        t = t.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
        t = t.replace(Regex("\\s(feat\\.?|ft\\.?|featuring)\\s.*$"), " ")
        t = t.replace("&", " and ")
        return t.replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    /** Same URL on another host (scheme, port, path and query kept). Used for MA imageproxy URLs. */
    fun rehostUrl(url: String, newHost: String): String {
        val m = Regex("^(https?://)([^/:?#]+)(.*)$").find(url) ?: return url
        return m.groupValues[1] + newHost + m.groupValues[3]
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

    /**
     * Ogg streams (Vorbis, Opus, FLAC-in-Ogg): concatenates the bodies of the Ogg pages so that a
     * comment packet split across two pages becomes contiguous. Non-Ogg data is returned as is.
     */
    fun oggPayload(b: ByteArray): ByteArray {
        fun isOggS(p: Int) = p + 4 <= b.size && b[p] == 'O'.code.toByte() && b[p + 1] == 'g'.code.toByte() &&
            b[p + 2] == 'g'.code.toByte() && b[p + 3] == 'S'.code.toByte()
        if (!isOggS(0)) return b
        val out = java.io.ByteArrayOutputStream()
        var p = 0
        while (p + 27 <= b.size && isOggS(p)) {
            val segments = b[p + 26].toInt() and 0xFF
            if (p + 27 + segments > b.size) break
            var body = 0
            for (i in 0 until segments) body += b[p + 27 + i].toInt() and 0xFF
            val start = p + 27 + segments
            val end = minOf(start + body, b.size)
            out.write(b, start, end - start)
            if (end < start + body) break
            p = start + body
        }
        return out.toByteArray()
    }

    /**
     * Reads Vorbis comments (TITLE=, ARTIST=…) from the start of an Ogg (Vorbis/Opus/FLAC) or native
     * FLAC stream, as Icecast sends them in-band instead of ICY metadata. Each comment is stored as
     * a 32-bit little-endian length followed by "KEY=value"; the last occurrence wins (chained Ogg
     * streams repeat the headers when the song changes). Keys are returned upper-case.
     */
    fun parseVorbisComments(raw: ByteArray): Map<String, String> {
        val b = oggPayload(raw)
        val result = LinkedHashMap<String, String>()
        for (key in listOf("TITLE", "ARTIST", "ALBUM", "ORGANIZATION")) {
            val k = key.toByteArray(Charsets.US_ASCII)
            var i = 4
            while (i + k.size < b.size) {
                var match = b[i + k.size] == '='.code.toByte()
                var j = 0
                while (match && j < k.size) {
                    val c = b[i + j].toInt() and 0xFF
                    match = (c == k[j].toInt() || c == k[j].toInt() + 32) // ASCII, case-insensitive
                    j++
                }
                if (match) {
                    val len = (b[i - 4].toInt() and 0xFF) or ((b[i - 3].toInt() and 0xFF) shl 8) or
                        ((b[i - 2].toInt() and 0xFF) shl 16) or ((b[i - 1].toInt() and 0xFF) shl 24)
                    if (len > k.size + 1 && len <= 4096 && i + len <= b.size) {
                        val value = String(b, i + k.size + 1, len - k.size - 1, Charsets.UTF_8).trim()
                        if (value.isNotEmpty()) result[key] = value
                        i += len
                        continue
                    }
                }
                i++
            }
        }
        return result
    }

    /**
     * Icecast status page (GET /status-json.xsl): finds the mount whose listenurl ends with the
     * stream path and returns (artist, title). "title" alone is often "Artist - Title".
     */
    fun parseIcecastStatus(json: String, streamPath: String): Pair<String, String>? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val stats = root.optJSONObject("icestats") ?: return null
        val sources = stats.optJSONArray("source")
            ?: stats.optJSONObject("source")?.let { org.json.JSONArray().put(it) }
            ?: return null
        val path = streamPath.substringBefore('?').trimEnd('/')
        for (i in 0 until sources.length()) {
            val s = sources.optJSONObject(i) ?: continue
            val listen = s.optString("listenurl", "").substringBefore('?').trimEnd('/')
            if (path.isNotEmpty() && !listen.endsWith(path)) continue
            val title = s.optString("title", "").trim()
            val artist = s.optString("artist", "").trim()
            if (title.isEmpty()) return null
            return if (artist.isNotEmpty()) artist to title else splitArtistTitle(title)
        }
        return null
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
