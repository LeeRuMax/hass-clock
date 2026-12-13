package io.github.leerumax.hassclock.media

import android.graphics.Bitmap
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.PhoneAudioResolver
import io.github.leerumax.hassclock.model.HaConfig
import io.github.leerumax.hassclock.spotify.SpotifyClient
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Keeps [NowPlaying] up to date while an alarm rings, for whichever source is playing:
 * phone radio (RadioBrowser station + ICY song title), local ringtone, Home Assistant /
 * Music Assistant speaker (media_player attributes) or Spotify Connect (currently-playing).
 *
 * One background thread; each start*() replaces the previous source. Owned by AlarmService.
 */
class NowPlayingTracker {

    private val exec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "HassClock-NowPlaying").apply { isDaemon = true }
    }
    private var task: ScheduledFuture<*>? = null

    @Volatile private var generation = 0

    private companion object {
        const val TAG = "HassClockArt"
    }
    private var lastArtKey = ""
    private var lastArt: Bitmap? = null

    /** Radio stream played on the phone. [fallbackName] = station name stored in the alarm. */
    @Synchronized
    fun startRadio(streamUrl: String, fallbackName: String) {
        val gen = restart()
        val station = PhoneAudioResolver.stationInfoFor(streamUrl)
        var stationName = station?.name?.ifBlank { null } ?: fallbackName.ifBlank { "Radio" }
        val logo = station?.faviconUrl.orEmpty()
        Log.i(TAG, "radio: station=${station != null} logo=${NowPlayingParsers.redactUrl(logo).ifBlank { "(none)" }}")
        publish(gen, NowPlayingInfo(NowPlayingInfo.Kind.RADIO, title = stationName), logo, "")
        schedule(gen, initialDelayMs = 1_500L, periodMs = 20_000L) {
            val icy = IcyMetadata.fetch(streamUrl) ?: return@schedule
            if (station == null && icy.stationName.isNotBlank()) stationName = icy.stationName
            val (artist, title) = NowPlayingParsers.splitArtistTitle(icy.streamTitle)
            val info = if (title.isBlank()) {
                NowPlayingInfo(NowPlayingInfo.Kind.RADIO, title = stationName)
            } else {
                NowPlayingInfo(NowPlayingInfo.Kind.RADIO, title = title, artist = artist, album = stationName)
            }
            publish(gen, info, logo, "")
        }
    }

    /** Local ringtone / fallback tone: just its name, no artwork. */
    @Synchronized
    fun startRingtone(title: String) {
        val gen = restart()
        publish(gen, NowPlayingInfo(NowPlayingInfo.Kind.RINGTONE, title = title), "", "")
    }

    /** Home Assistant / Music Assistant media_player: polls its attributes every 5 s. */
    @Synchronized
    fun startHaSpeaker(config: HaConfig, entityId: String, speakerName: String, allowExternal: Boolean) {
        val gen = restart()
        publish(gen, NowPlayingInfo(NowPlayingInfo.Kind.HA_SPEAKER, title = speakerName), "", "")
        schedule(gen, initialDelayMs = 2_000L, periodMs = 5_000L) {
            val (base, state) = HaClient.getEntityStateWithBase(config, entityId, allowExternal) ?: run {
                Log.w(TAG, "HA: state of $entityId unavailable")
                return@schedule
            }
            val t = NowPlayingParsers.parseHaMediaPlayer(state)
            if (t.title.isBlank() && t.artist.isBlank()) return@schedule
            val art = NowPlayingParsers.resolveHaPictureUrl(base, t.artworkUrl)
            val fallback = NowPlayingParsers.resolveHaPictureUrl(base, t.artworkFallbackUrl)
            // The HA token is only sent to the HA server itself (ArtworkLoader checks the host).
            publish(
                gen,
                NowPlayingInfo(NowPlayingInfo.Kind.HA_SPEAKER, t.title, t.artist, t.album),
                art,
                config.token,
                fallbackUrl = fallback,
                tokenHostOf = base,
            )
        }
    }

    /** Spotify Connect (or the Spotify app on the phone): polls currently-playing every 5 s. */
    @Synchronized
    fun startSpotify(store: ClockStore) {
        val gen = restart()
        schedule(gen, initialDelayMs = 2_000L, periodMs = 5_000L) {
            val t = SpotifyClient.getCurrentlyPlaying(store.current.spotifyConfig) { u -> store.updateSpotifyConfig { u } }
                ?: return@schedule
            if (t.title.isBlank()) return@schedule
            publish(gen, NowPlayingInfo(NowPlayingInfo.Kind.SPOTIFY, t.title, t.artist, t.album), t.artworkUrl, "")
        }
    }

    @Synchronized
    fun stop() {
        restart()
        lastArtKey = ""
        lastArt = null
    }

    fun shutdown() {
        stop()
        exec.shutdownNow()
    }

    private fun restart(): Int {
        task?.cancel(true)
        task = null
        return ++generation
    }

    private fun schedule(gen: Int, initialDelayMs: Long, periodMs: Long, block: () -> Unit) {
        task = exec.scheduleWithFixedDelay({
            if (gen == generation) runCatching(block)
        }, initialDelayMs, periodMs, TimeUnit.MILLISECONDS)
    }

    /**
     * Publishes [info], downloading the artwork on the tracker thread when its URL changed.
     * [fallbackUrl] is tried when [artUrl] fails. [token] is only sent to URLs on [tokenHostOf]'s host.
     */
    private fun publish(
        gen: Int,
        info: NowPlayingInfo,
        artUrl: String,
        token: String,
        fallbackUrl: String = "",
        tokenHostOf: String = "",
    ) {
        if (gen != generation) return
        if (artUrl == lastArtKey) {
            NowPlaying.set(info.copy(artwork = lastArt))
            return
        }
        // Show the text immediately, then the artwork once downloaded.
        NowPlaying.set(info.copy(artwork = null))
        exec.execute {
            if (gen != generation) return@execute
            var bmp: Bitmap? = null
            for (url in listOf(artUrl, fallbackUrl).filter { it.isNotBlank() }.distinct()) {
                bmp = ArtworkLoader.load(url, token, tokenHostOf)
                if (bmp != null) break
            }
            if (artUrl.isNotBlank()) {
                Log.i(TAG, "${info.kind} artwork ${if (bmp != null) "loaded" else "FAILED"}: ${NowPlayingParsers.redactUrl(artUrl)}" +
                    if (fallbackUrl.isNotBlank()) " (fallback ${NowPlayingParsers.redactUrl(fallbackUrl)})" else "")
            }
            synchronized(this) {
                if (gen != generation) return@execute
                lastArtKey = artUrl
                lastArt = bmp
                val cur = NowPlaying.state.value
                if (cur.kind == info.kind) NowPlaying.set(cur.copy(artwork = bmp))
            }
        }
    }
}
