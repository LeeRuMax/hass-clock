package io.github.leerumax.hassclock.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Log
import com.caverock.androidsvg.SVG
import io.github.leerumax.hassclock.util.AppUserAgent
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Downloads and downsamples album art / station logos. Blocking: call from a background thread. */
object ArtworkLoader {

    private const val TAG = "HassClockArt"
    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val TARGET_PX = 600
    private const val MAX_REDIRECTS = 5

    /**
     * @param bearerToken sent as Authorization only to URLs on the same host as [tokenHostOf]
     *   (the Home Assistant base URL), never to third-party artwork hosts or after a cross-host redirect.
     * @return the decoded bitmap, or null (unreachable, too big, not an image…). Failures are logged.
     */
    fun load(url: String, bearerToken: String = "", tokenHostOf: String = ""): Bitmap? {
        if (!(url.startsWith("http://") || url.startsWith("https://"))) {
            Log.w(TAG, "not an http(s) URL: ${NowPlayingParsers.redactUrl(url)}")
            return null
        }
        val tokenUrl = runCatching { URL(tokenHostOf) }.getOrNull()
        var current = url
        // Redirects are followed by hand: HttpURLConnection does not follow http <-> https, which is
        // very common for station logos (http://…/favicon.png -> https://…).
        repeat(MAX_REDIRECTS + 1) {
            var conn: HttpURLConnection? = null
            try {
                val u = URL(current)
                conn = (u.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 4000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", AppUserAgent.value)
                    setRequestProperty("Accept", "image/*")
                    // Same host AND port as Home Assistant: e.g. Music Assistant on :8095 of the same
                    // machine must not receive the HA token.
                    if (bearerToken.isNotBlank() && tokenUrl != null &&
                        u.host.equals(tokenUrl.host, ignoreCase = true) && effectivePort(u) == effectivePort(tokenUrl)
                    ) {
                        setRequestProperty("Authorization", "Bearer $bearerToken")
                    }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (loc.isNullOrBlank()) {
                        Log.w(TAG, "HTTP $code without Location: ${NowPlayingParsers.redactUrl(current)}")
                        return null
                    }
                    current = URL(u, loc).toString()
                    return@repeat
                }
                if (code !in 200..299) {
                    Log.w(TAG, "HTTP $code for ${NowPlayingParsers.redactUrl(current)}")
                    return null
                }
                val bytes = conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        out.write(buf, 0, r)
                        if (out.size() > MAX_BYTES) {
                            Log.w(TAG, "image too large: ${NowPlayingParsers.redactUrl(current)}")
                            return null
                        }
                    }
                    out.toByteArray()
                }
                val bmp = if (isSvg(conn.contentType, current, bytes)) decodeSvg(bytes) else decodeSampled(bytes)
                if (bmp == null) {
                    Log.w(TAG, "not decodable (${conn.contentType}, ${bytes.size} B): ${NowPlayingParsers.redactUrl(current)}")
                }
                return bmp
            } catch (e: Exception) {
                Log.w(TAG, "${e.javaClass.simpleName}: ${e.message} for ${NowPlayingParsers.redactUrl(current)}")
                return null
            } catch (_: OutOfMemoryError) {
                return null
            } finally {
                conn?.disconnect()
            }
        }
        Log.w(TAG, "too many redirects: ${NowPlayingParsers.redactUrl(url)}")
        return null
    }

    private fun effectivePort(u: URL): Int = if (u.port != -1) u.port else u.defaultPort

    private fun isSvg(contentType: String?, url: String, bytes: ByteArray): Boolean {
        if (contentType?.contains("svg", ignoreCase = true) == true) return true
        if (url.substringBefore('?').endsWith(".svg", ignoreCase = true)) return true
        val head = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8).trimStart()
        return head.startsWith("<svg") || (head.startsWith("<?xml") && head.contains("<svg"))
    }

    /**
     * Station logos are often SVG, which BitmapFactory cannot decode: render it with AndroidSVG to a
     * bitmap whose longest side is [TARGET_PX], keeping the aspect ratio.
     */
    private fun decodeSvg(bytes: ByteArray): Bitmap? = try {
        val svg = SVG.getFromInputStream(ByteArrayInputStream(bytes))
        val viewBox = svg.documentViewBox
        val w0 = svg.documentWidth.takeIf { it > 0f } ?: viewBox?.width()?.takeIf { it > 0f } ?: TARGET_PX.toFloat()
        val h0 = svg.documentHeight.takeIf { it > 0f } ?: viewBox?.height()?.takeIf { it > 0f } ?: TARGET_PX.toFloat()
        if (viewBox == null) svg.setDocumentViewBox(0f, 0f, w0, h0)
        val scale = TARGET_PX / maxOf(w0, h0)
        val w = (w0 * scale).toInt().coerceIn(1, TARGET_PX)
        val h = (h0 * scale).toInt().coerceIn(1, TARGET_PX)
        svg.setDocumentWidth(w.toFloat())
        svg.setDocumentHeight(h.toFloat())
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { svg.renderToCanvas(Canvas(it)) }
    } catch (e: Exception) {
        Log.w(TAG, "SVG render failed: ${e.javaClass.simpleName}: ${e.message}")
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_PX && bounds.outHeight / (sample * 2) >= TARGET_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
