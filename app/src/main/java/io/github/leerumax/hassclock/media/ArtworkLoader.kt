package io.github.leerumax.hassclock.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Downloads and downsamples album art / station logos. Blocking: call from a background thread. */
object ArtworkLoader {

    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val TARGET_PX = 600

    /**
     * @param bearerToken sent as Authorization only when non-blank (HA-hosted pictures).
     * @return the decoded bitmap, or null (unreachable, too big, SVG/ICO not decodable…).
     */
    fun load(url: String, bearerToken: String = ""): Bitmap? {
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 6000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "HassClock")
                if (bearerToken.isNotBlank()) setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    if (out.size() > MAX_BYTES) return null
                }
                out.toByteArray()
            }
            decodeSampled(bytes)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            conn?.disconnect()
        }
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
