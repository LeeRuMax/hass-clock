package io.github.leerumax.hassclock.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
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
        val tokenHost = runCatching { URL(tokenHostOf).host }.getOrNull().orEmpty()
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
                    setRequestProperty("User-Agent", "HassClock")
                    setRequestProperty("Accept", "image/*")
                    if (bearerToken.isNotBlank() && tokenHost.isNotEmpty() && u.host.equals(tokenHost, ignoreCase = true)) {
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
                val bmp = decodeSampled(bytes)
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

    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_PX && bounds.outHeight / (sample * 2) >= TARGET_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
