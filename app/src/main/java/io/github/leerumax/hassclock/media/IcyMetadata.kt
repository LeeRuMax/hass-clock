package io.github.leerumax.hassclock.media

import android.util.Log
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads the current song of an internet radio. Called every ~20 s while ringing, on a separate
 * short connection (the player does not expose this on every Android version). In order:
 *
 * 1. Shoutcast/Icecast "ICY" metadata (MP3/AAC): with "Icy-MetaData: 1" the server announces
 *    icy-metaint; skip that many audio bytes and read one StreamTitle block.
 * 2. In-band Vorbis comments (Ogg Vorbis/Opus/FLAC, native FLAC): Icecast sends no ICY metadata
 *    for these, the TITLE/ARTIST tags are at the start of the stream (that is what ffmpeg — and
 *    so Music Assistant — reads). We read up to [MAX_INBAND_BYTES] and stop as soon as found.
 * 3. Icecast status page (/status-json.xsl on the same server): title of the matching mount.
 */
object IcyMetadata {

    private const val TAG = "HassClockStream"

    /**
     * [streamTitle]: raw ICY "Artist - Title"; [artist]/[title]: when the source gives them separately.
     */
    data class Result(
        val streamTitle: String,
        val stationName: String,
        val artist: String = "",
        val title: String = "",
    )

    private const val MAX_INBAND_BYTES = 256 * 1024

    private const val MAX_META_INT = 256 * 1024

    fun fetch(streamUrl: String): Result? {
        if (streamUrl.contains(".m3u8", ignoreCase = true)) return null // HLS: no ICY metadata
        var url = streamUrl
        repeat(4) { // follow redirects manually (http <-> https is not followed by HttpURLConnection)
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 5000
                    readTimeout = 8000
                    setRequestProperty("Icy-MetaData", "1")
                    setRequestProperty("User-Agent", io.github.leerumax.hassclock.util.AppUserAgent.value)
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return null
                    url = URL(URL(url), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) return null
                val stationName = conn.getHeaderField("icy-name")?.trim().orEmpty()
                val metaInt = conn.getHeaderField("icy-metaint")?.trim()?.toIntOrNull()
                if (metaInt != null && metaInt > 0 && metaInt <= MAX_META_INT) {
                    BufferedInputStream(conn.inputStream).use { input ->
                        skipFully(input, metaInt.toLong())
                        val len = input.read()
                        if (len > 0) {
                            val buf = ByteArray(len * 16)
                            readFully(input, buf)
                            val title = NowPlayingParsers.parseIcyStreamTitle(decode(buf))
                            if (title.isNotBlank()) {
                                Log.d(TAG, "title from ICY metadata")
                                return Result(title, stationName)
                            }
                        }
                    }
                } else {
                    readInBandTags(conn.inputStream)?.let { (artist, title) ->
                        Log.d(TAG, "title from in-band Vorbis comments (${conn.contentType})")
                        return Result("", stationName, artist, title)
                    }
                }
                conn.disconnect()
                fetchIcecastStatus(url)?.let { (artist, title) ->
                    Log.d(TAG, "title from Icecast status-json.xsl")
                    return Result("", stationName, artist, title)
                }
                Log.i(TAG, "no title: no ICY, no in-band tags (${conn.contentType}), no Icecast status")
                return Result("", stationName)
            } catch (_: Exception) {
                return null
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    /** Reads the beginning of an Ogg/FLAC stream until its TITLE tag is found. Returns (artist, title). */
    private fun readInBandTags(stream: InputStream): Pair<String, String>? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        BufferedInputStream(stream).use { input ->
            while (out.size() < MAX_INBAND_BYTES) {
                val r = input.read(buf)
                if (r < 0) break
                out.write(buf, 0, r)
                if (out.size() < 4096) continue
                val head = out.toByteArray()
                // Only Ogg ("OggS") and native FLAC ("fLaC") carry Vorbis comments.
                if (!(startsWith(head, "OggS") || startsWith(head, "fLaC"))) return null
                val tags = NowPlayingParsers.parseVorbisComments(head)
                val title = tags["TITLE"].orEmpty()
                if (title.isNotBlank()) {
                    val artist = tags["ARTIST"].orEmpty()
                    return if (artist.isNotBlank()) artist to title else NowPlayingParsers.splitArtistTitle(title)
                }
            }
        }
        return null
    }

    private fun startsWith(b: ByteArray, magic: String) =
        b.size >= magic.length && magic.indices.all { b[it] == magic[it].code.toByte() }

    /** Icecast status page of the stream's server, matched on the mount path. Returns (artist, title). */
    private fun fetchIcecastStatus(streamUrl: String): Pair<String, String>? {
        val u = runCatching { URL(streamUrl) }.getOrNull() ?: return null
        val statusUrl = URL(u, "/status-json.xsl")
        var conn: HttpURLConnection? = null
        return try {
            conn = (statusUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 5000
                setRequestProperty("User-Agent", io.github.leerumax.hassclock.util.AppUserAgent.value)
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val b = ByteArray(8192)
                while (out.size() < 512 * 1024) {
                    val r = input.read(b)
                    if (r < 0) break
                    out.write(b, 0, r)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
            NowPlayingParsers.parseIcecastStatus(body, u.path)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun decode(buf: ByteArray): String {
        val end = buf.indexOfFirst { it == 0.toByte() }.let { if (it < 0) buf.size else it }
        val bytes = buf.copyOf(end)
        val utf8 = String(bytes, Charsets.UTF_8)
        // Many stations still send Latin-1: fall back when UTF-8 decoding produced replacement chars.
        return if (utf8.contains('�')) String(bytes, Charsets.ISO_8859_1) else utf8
    }

    private fun skipFully(input: InputStream, n: Long) {
        var left = n
        val scratch = ByteArray(8192)
        while (left > 0) {
            val r = input.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (r < 0) throw java.io.EOFException()
            left -= r
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) throw java.io.EOFException()
            off += r
        }
    }
}
