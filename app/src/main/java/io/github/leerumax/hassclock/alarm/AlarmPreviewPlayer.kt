package io.github.leerumax.hassclock.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.PhoneAudioResolver
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.SoundSource
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.spotify.SpotifyClient
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Plays a 5-second live preview of an alarm's chosen sound, volume, and speaker right from the Alarm Editor.
 * Automatically stops after 5 seconds (or immediately when cancelled / dialog closed), and reports diagnostic
 * status if Home Assistant, Music Assistant, or Spotify Connect rejects playback.
 */
object AlarmPreviewPlayer {

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var mediaPlayer: MediaPlayer? = null
    private var activeHaSpeaker: String = ""
    private var activeSpotifyDev: String = ""
    private var autoStopRunnable: Runnable? = null

    fun start(
        context: Context,
        alarm: Alarm,
        durationMs: Long = 5_000L,
        onStateChanged: (playing: Boolean, status: String) -> Unit,
    ) {
        stop(context)
        val appCtx = context.applicationContext
        val store = ClockStore.get(appCtx)
        val haCfg = store.current.haConfig
        val spCfg = store.current.spotifyConfig
        val nl = Locale.getDefault().language == "nl"

        var lastStatus = ""
        fun emitStatus(msg: String) {
            lastStatus = msg
            handler.post { onStateChanged(true, msg) }
        }

        onStateChanged(true, "")

        val stopTask = Runnable {
            stop(appCtx)
            onStateChanged(false, lastStatus)
        }
        autoStopRunnable = stopTask
        handler.postDelayed(stopTask, durationMs)

        when (alarm.speakerType) {
            SpeakerType.HA_SPEAKER -> {
                io.execute {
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
                        emitStatus(if (nl) "Fallback: speaker/media ontbreekt" else "Fallback: speaker or media missing")
                        handler.post { playLocalPhoneTone(appCtx, alarm) }
                        return@execute
                    }

                    var spUri = ClockMath.toSpotifyAppUri(uri)
                    if (alarm.soundSource == SoundSource.SPOTIFY && spCfg.isConnected) {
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
                                activeSpotifyDev = spRes.deviceId.orEmpty()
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
                                    activeSpotifyDev = spRes.deviceId.orEmpty()
                                    emitStatus("Spotify Connect: ${alarm.haSpeakerName}")
                                    return@execute
                                }
                            }
                        }
                        val detail = res.errorMessage.ifBlank { "HTTP ${res.code}" }
                        emitStatus("MA/HA: $detail")
                        handler.post { playLocalPhoneTone(appCtx, alarm) }
                    }
                }
            }
            SpeakerType.SPOTIFY_CONNECT -> {
                io.execute {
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
                        activeSpotifyDev = res.deviceId.orEmpty()
                        emitStatus("Spotify: ${alarm.spotifyDeviceName}")
                    } else {
                        emitStatus(res?.error?.ifBlank {
                            if (nl) "Spotify niet gekoppeld" else "Spotify not connected"
                        } ?: if (nl) "Spotify niet gekoppeld" else "Spotify not connected")
                        handler.post { playLocalPhoneTone(appCtx, alarm) }
                    }
                }
            }
            SpeakerType.PHONE -> {
                when (alarm.soundSource) {
                    SoundSource.MUSIC_ASSISTANT -> {
                        if (alarm.spotifyUri.isNotBlank()) {
                            io.execute {
                                val spUri = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
                                if (spUri.isNotBlank() && spCfg.isConnected) {
                                    if (tryPreviewOnPhoneSpotify(store, spUri, alarm, ::emitStatus)) return@execute
                                }
                                val streamUrl = PhoneAudioResolver.resolveDirectStreamUrl(alarm.spotifyUri, alarm.spotifyTitle, alarm.spotifyMediaType)
                                if (streamUrl != null) {
                                    emitStatus(alarm.spotifyTitle.ifBlank { "Radio" })
                                    handler.post { playUrlOnPhone(appCtx, streamUrl, alarm) }
                                    return@execute
                                }
                                if (spCfg.isConnected && alarm.spotifyTitle.isNotBlank()) {
                                    val rescued = SpotifyClient.resolveUriByTitle(
                                        spCfg, alarm.spotifyTitle, alarm.spotifyMediaType, store.current.haCache.cachedPlaylists
                                    ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
                                    if (rescued.isNotBlank() && tryPreviewOnPhoneSpotify(store, rescued, alarm, ::emitStatus)) {
                                        return@execute
                                    }
                                }
                                emitStatus(if (nl) "Telefoon: stream niet beschikbaar" else "Phone: stream unavailable")
                                handler.post { playLocalPhoneTone(appCtx, alarm) }
                            }
                        } else {
                            playLocalPhoneTone(appCtx, alarm)
                        }
                    }
                    SoundSource.SPOTIFY -> {
                        io.execute {
                            var spUri = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
                            if (spUri.isBlank() && spCfg.isConnected && alarm.spotifyTitle.isNotBlank()) {
                                spUri = SpotifyClient.resolveUriByTitle(
                                    spCfg, alarm.spotifyTitle, alarm.spotifyMediaType, store.current.haCache.cachedPlaylists
                                ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
                            }
                            if (spUri.isNotBlank() && spCfg.isConnected && tryPreviewOnPhoneSpotify(store, spUri, alarm, ::emitStatus)) {
                                return@execute
                            }
                            emitStatus(
                                if (nl) "Open Spotify op telefoon of kies een actief apparaat"
                                else "Open Spotify on phone or select an active device"
                            )
                            handler.post { playLocalPhoneTone(appCtx, alarm) }
                        }
                    }
                    SoundSource.SYSTEM_ALARM -> playLocalPhoneTone(appCtx, alarm)
                }
            }
        }
    }

    private fun tryPreviewOnPhoneSpotify(
        store: ClockStore,
        spUri: String,
        alarm: Alarm,
        emitStatus: (String) -> Unit,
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
            activeSpotifyDev = res.deviceId.orEmpty()
            emitStatus("Spotify: ${phoneDev.name}")
            return true
        }
        return false
    }

    fun stop(context: Context) {
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null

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

    private fun playUrlOnPhone(context: Context, url: String, alarm: Alarm) {
        setAlarmStreamVolume(context, alarm.volumePercent)
        val ok = runCatching {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(url)
                setOnPreparedListener { it.start() }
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
