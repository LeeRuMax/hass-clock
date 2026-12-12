package io.github.leerumax.hassclock.compat

import android.content.Context
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Internet radio / stream player used below Android 7.0 (API 24).
 *
 * The platform MediaPlayer (NuPlayer) on Android 5.x/6.x fails on a large share of today's
 * radio streams: Shoutcast "ICY 200 OK" status lines, Ogg/Opus containers, http→https
 * redirects, Let's Encrypt certificates (MediaPlayer's HTTP stack never sees our TLS
 * backport), and slow prepare() on live streams. ExoPlayer + OkHttp handles all of these
 * in-app, using our own TLS layer (see Tls.kt).
 *
 * Must be created and used on the main thread.
 */
@OptIn(UnstableApi::class)
class LegacyStreamPlayer(
    context: Context,
    url: String,
    usage: Int,
    startVolume: Float,
    private val onStarted: () -> Unit,
    private val onFailed: (String) -> Unit,
) {
    private val exo: ExoPlayer
    private var released = false
    private var startedNotified = false

    init {
        val dataSourceFactory = DefaultDataSource.Factory(
            context.applicationContext,
            OkHttpDataSource.Factory(httpClient).setUserAgent("HassClock/0.5 (Android ${Build.VERSION.RELEASE})"),
        )
        exo = ExoPlayer.Builder(context.applicationContext)
            .setLooper(Looper.getMainLooper())
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
        exo.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            /* handleAudioFocus = */ false,
        )
        exo.volume = startVolume
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && !startedNotified && !released) {
                    startedNotified = true
                    onStarted()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "Stream failed (${error.errorCodeName}): $url", error)
                if (!released) onFailed(error.errorCodeName)
            }
        })
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.playWhenReady = true
        exo.prepare()
    }

    val isPlaying: Boolean get() = !released && exo.isPlaying

    fun setVolume(volume: Float) {
        if (!released) exo.volume = volume.coerceIn(0f, 1f)
    }

    fun release() {
        if (released) return
        released = true
        runCatching { exo.stop() }
        runCatching { exo.release() }
    }

    companion object {
        private const val TAG = "HassClockStream"

        /** Use this player instead of android.media.MediaPlayer for network streams. */
        val isNeeded: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.N

        private val httpClient: OkHttpClient by lazy {
            val b = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true) // http <-> https redirects, very common on radio CDNs
                .retryOnConnectionFailure(true)
                // Old Icecast/Shoutcast servers sometimes only speak legacy TLS suites.
                .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT))
            val sf = Tls.backportSocketFactory()
            val tm = Tls.backportTrustManager()
            if (sf != null && tm != null) b.sslSocketFactory(sf, tm)
            b.build()
        }
    }
}
