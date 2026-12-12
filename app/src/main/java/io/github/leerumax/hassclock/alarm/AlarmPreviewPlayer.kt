package io.github.leerumax.hassclock.alarm

import io.github.leerumax.hassclock.compat.LegacyStreamPlayer
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.PhoneAudioResolver
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.SoundSource
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.spotify.SpotifyClient
import io.github.leerumax.hassclock.util.LocaleHelper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays a 5-second live preview of an alarm's chosen sound, volume, and speaker right from the Alarm Editor.
 * Automatically stops after playback actually starts (plus buffering margin for network speakers), or immediately
 * when cancelled / dialog closed, and reports diagnostic status if Home Assistant, Music Assistant, or Spotify Connect
 * rejects playback.
 */
object AlarmPreviewPlayer {

    private val handler = Handler(Looper.getMainLooper())

    /** Max time a stream may spend buffering before the preview gives up (API 22 backport). */
    private const val PREPARE_TIMEOUT_MS = 20_000L
    private val io = Executors.newSingleThreadExecutor()
    private val sessionGen = AtomicLong(0L)
    private var mediaPlayer: MediaPlayer? = null
    /** API < 24 only: ExoPlayer-based stream player (see compat/LegacyStreamPlayer). */
    private var streamPlayer: LegacyStreamPlayer? = null
    private var activeHaSpeaker: String = ""
    private var activeSpotifyDev: String = ""
    private var autoStopRunnable: Runnable? = null

    fun start(
        context: Context,
        alarm: Alarm,
        durationMs: Long = 5_000L,
        onStateChanged: (playing: Boolean, status: String, isWarning: Boolean) -> Unit,
    ) {
        stop(context)
        val myGen = sessionGen.incrementAndGet()
        val appCtx = context.applicationContext
        val lctx = LocaleHelper.localizedContext(context)
        val store = ClockStore.get(appCtx)
        val haCfg = store.current.haConfig
        val spCfg = store.current.spotifyConfig

        var lastStatus = ""
        var lastWarning = false
        fun emitStatus(msg: String, warning: Boolean = false) {
            if (sessionGen.get() != myGen) return
            lastStatus = msg
            lastWarning = warning
            handler.post {
                if (sessionGen.get() == myGen) onStateChanged(true, msg, warning)
            }
        }

        onStateChanged(true, "", false)

        val stopTask = Runnable {
            if (sessionGen.get() != myGen) return@Runnable
            stop(appCtx)
            onStateChanged(false, lastStatus, lastWarning)
        }
        autoStopRunnable = stopTask
        // Safety cap while network calls are in flight; rescheduled once playback actually starts.
        handler.postDelayed(stopTask, (durationMs + 15_000L).coerceAtLeast(20_000L))

        fun armStopAfterStart(extraBufferMs: Long = 0L): Boolean {
            if (sessionGen.get() != myGen) return false
            handler.post {
                if (sessionGen.get() == myGen) {
                    handler.removeCallbacks(stopTask)
                    handler.postDelayed(stopTask, durationMs + extraBufferMs)
                }
            }
            return true
        }

        when (alarm.speakerType) {
            SpeakerType.HA_SPEAKER -> {
                io.execute {
                    if (sessionGen.get() != myGen) return@execute
                    val haCache = store.current.haCache
                    val cachedSpk = haCache.speakers.firstOrNull { it.entityId == alarm.haSpeakerEntityId }
                    val resolvedIsMa = alarm.haSpeakerIsMusicAssistant || (cachedSpk?.isMusicAssistant == true)
                    val entity = if (alarm.soundSource == SoundSource.MUSIC_ASSISTANT && !resolvedIsMa && cachedSpk != null) {
                        haCache.speakers.firstOrNull {
                            it.isMusicAssistant && it.state != "unavailable" && (
                                (cachedSpk.areaName.isNotBlank() && it.areaName.equals(cachedSpk.areaName, ignoreCase = true)) ||
                                    it.name.equals(cachedSpk.name, ignoreCase = true)
                                )
                        }?.entityId ?: alarm.haSpeakerEntityId
                    } else {
                        alarm.haSpeakerEntityId
                    }
                    val useMa = resolvedIsMa || haCache.speakers.any { it.entityId == entity && it.isMusicAssistant }
                    val uri = alarm.spotifyUri.trim()

                    if (entity.isBlank() || uri.isBlank() || !haCfg.isConfigured) {
                        emitStatus(lctx.getString(R.string.preview_fallback_missing), warning = true)
                        if (armStopAfterStart(0L)) handler.post { playLocalPhoneTone(appCtx, alarm) }
                        return@execute
                    }

                    var spUri = ClockMath.toSpotifyAppUri(uri)
                    // Only try Spotify Connect before HA when the chosen HA speaker is NOT a Music Assistant speaker.
                    // For MA speakers (e.g. Sendspin / ESPHome / grouped MA players), go straight to Music Assistant
                    // to avoid 1-2s Connect lookup latency, while keeping Spotify Connect as rescue fallback below.
                    if (alarm.soundSource == SoundSource.SPOTIFY && !useMa && spCfg.isConnected) {
                        if (spUri.isBlank() && alarm.spotifyTitle.isNotBlank()) {
                            spUri = SpotifyClient.resolveUriByTitle(
                                spCfg, alarm.spotifyTitle, alarm.spotifyMediaType, haCache.cachedPlaylists
                            ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
                        }
                        if (spUri.isNotBlank()) {
                            val spRes = SpotifyClient.playOnConnectDeviceDetailed(
                                spCfg, "", alarm.haSpeakerName, spUri, alarm.volumePercent, alarm.spotifyShuffle
                            ) { u -> store.updateSpotifyConfig { u } }
                            if (spRes.ok) {
                                val devId = spRes.deviceId.orEmpty()
                                if (!armStopAfterStart(2_000L)) {
                                    SpotifyClient.pausePlayback(store.current.spotifyConfig, devId) { u -> store.updateSpotifyConfig { u } }
                                    return@execute
                                }
                                activeSpotifyDev = devId
                                emitStatus("Spotify Connect: ${alarm.haSpeakerName}")
                                return@execute
                            }
                        }
                    }

                    HaClient.setSpeakerVolume(haCfg, entity, alarm.volumePercent)
                    val res = HaClient.playOnHaSpeakerDetailed(
                        config = haCfg,
                        speakerEntityId = entity,
                        isMusicAssistant = useMa,
                        mediaUri = uri,
                        mediaType = alarm.spotifyMediaType,
                        shuffle = alarm.spotifyShuffle,
                        radioMode = alarm.musicRadioMode,
                    )
                    if (res.ok) {
                        if (!armStopAfterStart(2_000L)) {
                            HaClient.stopHaSpeaker(haCfg, entity)
                            return@execute
                        }
                        activeHaSpeaker = entity
                        emitStatus(alarm.haSpeakerName.ifBlank { entity })
                    } else {
                        // Rescue via Spotify Connect if available on the same speaker
                        if (spCfg.isConnected) {
                            if (spUri.isBlank() && alarm.spotifyTitle.isNotBlank() && !alarm.spotifyMediaType.equals("radio", ignoreCase = true)) {
                                spUri = SpotifyClient.resolveUriByTitle(
                                    spCfg, alarm.spotifyTitle, alarm.spotifyMediaType, haCache.cachedPlaylists
                                ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
                            }
                            if (spUri.isNotBlank()) {
                                val spRes = SpotifyClient.playOnConnectDeviceDetailed(
                                    spCfg, "", alarm.haSpeakerName, spUri, alarm.volumePercent, alarm.spotifyShuffle
                                ) { u -> store.updateSpotifyConfig { u } }
                                if (spRes.ok) {
                                    val devId = spRes.deviceId.orEmpty()
                                    if (!armStopAfterStart(2_000L)) {
                                        SpotifyClient.pausePlayback(store.current.spotifyConfig, devId) { u -> store.updateSpotifyConfig { u } }
                                        return@execute
                                    }
                                    activeSpotifyDev = devId
                                    emitStatus("Spotify Connect: ${alarm.haSpeakerName}")
                                    return@execute
                                }
                            }
                        }
                        val detail = res.errorMessage.ifBlank { "HTTP ${res.code}" }
                        emitStatus("MA/HA: $detail", warning = true)
                        if (armStopAfterStart(0L)) handler.post { playLocalPhoneTone(appCtx, alarm) }
                    }
                }
            }
            SpeakerType.SPOTIFY_CONNECT -> {
                io.execute {
                    if (sessionGen.get() != myGen) return@execute
                    var spUri = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
                    if (spUri.isBlank() && spCfg.isConnected && alarm.spotifyTitle.isNotBlank()) {
                        spUri = SpotifyClient.resolveUriByTitle(
                            spCfg, alarm.spotifyTitle, alarm.spotifyMediaType, store.current.haCache.cachedPlaylists
                        ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
                    }
                    val res = if (spCfg.isConnected && spUri.isNotBlank()) {
                        SpotifyClient.playOnConnectDeviceDetailed(
                            spCfg, alarm.spotifyDeviceId, alarm.spotifyDeviceName, spUri, alarm.volumePercent, alarm.spotifyShuffle,
                        ) { u -> store.updateSpotifyConfig { u } }
                    } else null
                    if (res != null && res.ok) {
                        val devId = res.deviceId.orEmpty()
                        if (!armStopAfterStart(2_000L)) {
                            SpotifyClient.pausePlayback(store.current.spotifyConfig, devId) { u -> store.updateSpotifyConfig { u } }
                            return@execute
                        }
                        activeSpotifyDev = devId
                        emitStatus("Spotify: ${alarm.spotifyDeviceName}")
                    } else {
                        val notConn = lctx.getString(R.string.preview_spotify_not_connected)
                        emitStatus(res?.error?.ifBlank { notConn } ?: notConn, warning = true)
                        if (armStopAfterStart(0L)) handler.post { playLocalPhoneTone(appCtx, alarm) }
                    }
                }
            }
            SpeakerType.PHONE -> {
                when (alarm.soundSource) {
                    SoundSource.MUSIC_ASSISTANT -> {
                        if (alarm.spotifyUri.isNotBlank()) {
                            io.execute {
                                if (sessionGen.get() != myGen) return@execute
                                val spUri = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
                                if (spUri.isNotBlank() && spCfg.isConnected) {
                                    if (tryPreviewOnPhoneSpotify(store, spUri, alarm, { m -> emitStatus(m) }, myGen, ::armStopAfterStart)) return@execute
                                }
                                val streamUrl = PhoneAudioResolver.resolveDirectStreamUrl(alarm.spotifyUri, alarm.spotifyTitle, alarm.spotifyMediaType)
                                if (streamUrl != null) {
                                    emitStatus(alarm.spotifyTitle.ifBlank { lctx.getString(R.string.picker_radio) })
                                    // Stream preview: generous cap while the stream buffers (Android 5.x buffers
                                    // ~5-10 s before starting), then the real preview duration once audio starts.
                                    if (armStopAfterStart(PREPARE_TIMEOUT_MS)) handler.post {
                                        playUrlOnPhone(appCtx, streamUrl, alarm) { armStopAfterStart(0L) }
                                    }
                                    return@execute
                                }
                                if (spCfg.isConnected && alarm.spotifyTitle.isNotBlank()) {
                                    val rescued = SpotifyClient.resolveUriByTitle(
                                        spCfg, alarm.spotifyTitle, alarm.spotifyMediaType, store.current.haCache.cachedPlaylists
                                    ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
                                    if (rescued.isNotBlank() && tryPreviewOnPhoneSpotify(store, rescued, alarm, { m -> emitStatus(m) }, myGen, ::armStopAfterStart)) {
                                        return@execute
                                    }
                                }
                                emitStatus(lctx.getString(R.string.preview_phone_stream_unavailable), warning = true)
                                if (armStopAfterStart(0L)) handler.post { playLocalPhoneTone(appCtx, alarm) }
                            }
                        } else {
                            armStopAfterStart(0L)
                            playLocalPhoneTone(appCtx, alarm)
                        }
                    }
                    SoundSource.SPOTIFY -> {
                        io.execute {
                            if (sessionGen.get() != myGen) return@execute
                            var spUri = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
                            if (spUri.isBlank() && spCfg.isConnected && alarm.spotifyTitle.isNotBlank()) {
                                spUri = SpotifyClient.resolveUriByTitle(
                                    spCfg, alarm.spotifyTitle, alarm.spotifyMediaType, store.current.haCache.cachedPlaylists
                                ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
                            }
                            if (spUri.isNotBlank() && spCfg.isConnected && tryPreviewOnPhoneSpotify(store, spUri, alarm, { m -> emitStatus(m) }, myGen, ::armStopAfterStart)) {
                                return@execute
                            }
                            emitStatus(lctx.getString(R.string.preview_open_spotify_hint), warning = true)
                            if (armStopAfterStart(0L)) handler.post { playLocalPhoneTone(appCtx, alarm) }
                        }
                    }
                    SoundSource.SYSTEM_ALARM -> {
                        armStopAfterStart(0L)
                        playLocalPhoneTone(appCtx, alarm)
                    }
                }
            }
        }
    }

    private fun tryPreviewOnPhoneSpotify(
        store: ClockStore,
        spUri: String,
        alarm: Alarm,
        emitStatus: (String) -> Unit,
        myGen: Long,
        armStopAfterStart: (Long) -> Boolean,
    ): Boolean {
        val spCfg = store.current.spotifyConfig
        val devs = SpotifyClient.getDevices(spCfg) { u -> store.updateSpotifyConfig { u } }
        val phoneDev = SpotifyClient.findPhoneConnectDevice(devs)
            ?: SpotifyClient.matchConnectDevice(devs, "", Build.MODEL)
            ?: return false
        val res = SpotifyClient.playOnConnectDeviceDetailed(
            store.current.spotifyConfig, phoneDev.id, phoneDev.name, spUri, alarm.volumePercent, alarm.spotifyShuffle
        ) { u -> store.updateSpotifyConfig { u } }
        if (res.ok) {
            val devId = res.deviceId.orEmpty()
            if (sessionGen.get() != myGen || !armStopAfterStart(1_500L)) {
                SpotifyClient.pausePlayback(store.current.spotifyConfig, devId) { u -> store.updateSpotifyConfig { u } }
                return true
            }
            activeSpotifyDev = devId
            emitStatus("Spotify: ${phoneDev.name}")
            return true
        }
        return false
    }

    fun stop(context: Context) {
        sessionGen.incrementAndGet()
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        streamPlayer?.release()
        streamPlayer = null

        val appCtx = context.applicationContext
        val store = ClockStore.get(appCtx)
        val haSpk = activeHaSpeaker
        if (haSpk.isNotBlank()) {
            activeHaSpeaker = ""
            io.execute { HaClient.stopHaSpeaker(store.current.haConfig, haSpk) }
        }
        val spDev = activeSpotifyDev
        if (spDev.isNotBlank()) {
            activeSpotifyDev = ""
            io.execute {
                SpotifyClient.pausePlayback(store.current.spotifyConfig, spDev) { u -> store.updateSpotifyConfig { u } }
            }
        }
    }

    private fun playUrlOnPhone(context: Context, url: String, alarm: Alarm, onStarted: () -> Unit = {}) {
        setAlarmStreamVolume(context, alarm.volumePercent)
        if (LegacyStreamPlayer.isNeeded) {
            streamPlayer?.release()
            val gen = sessionGen.get()
            streamPlayer = runCatching {
                LegacyStreamPlayer(
                    context = context,
                    url = url,
                    usage = androidx.media3.common.C.USAGE_ALARM,
                    startVolume = 1.0f,
                    onStarted = onStarted,
                    onFailed = {
                        if (sessionGen.get() == gen) {
                            streamPlayer?.release()
                            streamPlayer = null
                            playLocalPhoneTone(context, alarm)
                        }
                    },
                )
            }.getOrNull()
            if (streamPlayer == null) playLocalPhoneTone(context, alarm)
            return
        }
        val ok = runCatching {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(url)
                setOnPreparedListener {
                    it.start()
                    onStarted()
                }
                prepareAsync()
            }
            true
        }.getOrDefault(false)
        if (!ok) playLocalPhoneTone(context, alarm)
    }

    private fun playLocalPhoneTone(context: Context, alarm: Alarm) {
        setAlarmStreamVolume(context, alarm.volumePercent)
        val uri = alarm.ringtoneUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: return
        runCatching {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
        }
    }

    private fun setAlarmStreamVolume(context: Context, volumePercent: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val tgt = ((max * volumePercent) / 100).coerceAtLeast(1)
            am.setStreamVolume(AudioManager.STREAM_ALARM, tgt, 0)
        }
    }
}
