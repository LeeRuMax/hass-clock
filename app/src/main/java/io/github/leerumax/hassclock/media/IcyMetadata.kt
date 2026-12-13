package io.github.leerumax.hassclock.media

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads the current song of an internet radio from its Shoutcast/Icecast ("ICY") metadata.
 *
 * The player does not expose this on every Android version, so a separate short connection is
 * opened with "Icy-MetaData: 1": we skip the first audio block (icy-metaint bytes, usually
 * 8–32 KB) and read one metadata block, then disconnect. Called every ~20 s while ringing.
 */
object IcyMetadata {

    data class Result(val streamTitle: String, val stationName: String)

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
                if (metaInt == null || metaInt <= 0 || metaInt > MAX_META_INT) {
                    return Result("", stationName)
                }
                BufferedInputStream(conn.inputStream).use { input ->
                    skipFully(input, metaInt.toLong())
                    val len = input.read()
                    if (len <= 0) return Result("", stationName)
                    val buf = ByteArray(len * 16)
                    readFully(input, buf)
                    val text = decode(buf)
                    return Result(NowPlayingParsers.parseIcyStreamTitle(text), stationName)
                }
            } catch (_: Exception) {
                return null
            } finally {
                conn?.disconnect()
            }
        }
        return null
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
