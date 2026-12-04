package io.github.leerumax.hassclock.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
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
import java.util.concurrent.Executors

/**
 * Plays a 5-second live preview of an alarm's chosen sound, volume, and speaker right from the Alarm Editor.
 * Automatically stops after 5 seconds (or immediately when cancelled / dialog closed).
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

        onStateChanged(true, "")

        val stopTask = Runnable {
            stop(appCtx)
            onStateChanged(false, "")
        }
        autoStopRunnable = stopTask
        handler.postDelayed(stopTask, durationMs)

        when (alarm.speakerType) {
            SpeakerType.HA_SPEAKER -> {
                io.execute {
                    val entity = alarm.haSpeakerEntityId
                    val uri = alarm.spotifyUri.trim()
                    if (entity.isBlank() || uri.isBlank() || !haCfg.isConfigured) {
                        handler.post { playLocalPhoneTone(appCtx, alarm) }
                        return@execute
                    }
                    HaClient.setSpeakerVolume(haCfg, entity, alarm.volumePercent)
                    val ok = HaClient.playOnHaSpeaker(
                        config = haCfg,
                        speakerEntityId = entity,
                        isMusicAssistant = alarm.haSpeakerIsMusicAssistant,
                        mediaUri = uri,
                        mediaType = alarm.spotifyMediaType,
                        shuffle = alarm.spotifyShuffle,
                        radioMode = alarm.musicRadioMode,
                    )
                    if (ok) {
                        activeHaSpeaker = entity
                    } else {
                        handler.post { playLocalPhoneTone(appCtx, alarm) }
                    }
                }
            }
            SpeakerType.SPOTIFY_CONNECT -> {
                io.execute {
                    val norm = ClockMath.normalizeSpotifyUri(alarm.spotifyUri)
                    val dev = if (spCfg.isConnected && norm.startsWith("spotify:")) {
                        SpotifyClient.playOnConnectDevice(
                            spCfg, alarm.spotifyDeviceId, alarm.spotifyDeviceName, norm, alarm.volumePercent, alarm.spotifyShuffle,
                        ) { u -> store.updateSpotifyConfig { u } }
                    } else null
                    if (dev != null) {
                        activeSpotifyDev = dev
                    } else {
                        handler.post { playLocalPhoneTone(appCtx, alarm) }
                    }
                }
            }
            SpeakerType.PHONE -> {
                if (alarm.soundSource == SoundSource.MUSIC_ASSISTANT && alarm.spotifyUri.isNotBlank()) {
                    io.execute {
                        val streamUrl = PhoneAudioResolver.resolveDirectStreamUrl(alarm.spotifyUri, alarm.spotifyTitle, alarm.spotifyMediaType)
                        handler.post {
                            if (streamUrl != null) playUrlOnPhone(appCtx, streamUrl, alarm)
                            else playLocalPhoneTone(appCtx, alarm)
                        }
                    }
                } else {
                    playLocalPhoneTone(appCtx, alarm)
                }
            }
        }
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
