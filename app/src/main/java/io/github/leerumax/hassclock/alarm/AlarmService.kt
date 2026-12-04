package io.github.leerumax.hassclock.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import io.github.leerumax.hassclock.AlarmRingingActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaButtonListener
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.PhoneAudioResolver
import io.github.leerumax.hassclock.model.*
import io.github.leerumax.hassclock.sleep.SleepModeController
import io.github.leerumax.hassclock.spotify.SpotifyClient
import java.util.Locale
import java.util.concurrent.Executors

class AlarmService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private var wakeLock: PowerManager.WakeLock? = null
    private var player: MediaPlayer? = null
    private var toneGenerator: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var buttonListener: HaButtonListener? = null
    private var currentAlarm: Alarm? = null
    private var snoozeCount: Int = 0
    private var playingOnHaSpeaker: Boolean = false
    private var playingSpotifyDeviceId: String? = null
    private var activeSpeakerInfo: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val alarmId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID) ?: return START_NOT_STICKY
                snoozeCount = intent.getIntExtra(AlarmScheduler.EXTRA_SNOOZE_COUNT, 0)
                val store = ClockStore.get(this)
                val alarm = store.findAlarm(alarmId)
                if (alarm == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startRinging(alarm)
            }
            ACTION_SNOOZE -> handleSnooze()
            ACTION_SNOOZE_SHORT -> handleSnooze(overrideMinutes = 5)
            ACTION_DISMISS -> handleDismiss()
        }
        return START_NOT_STICKY
    }

    private fun startRinging(alarm: Alarm) {
        stopPlaybackOnly()
        AlarmScheduler.cancelPreAlarmNotification(this, alarm.id)
        currentAlarm = alarm
        playingOnHaSpeaker = false
        playingSpotifyDeviceId = null
        activeSpeakerInfo = alarm.speakerDisplayName(if (Locale.getDefault().language == "nl") "Telefoon" else "Phone")

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HassClock:AlarmRing").apply {
            acquire(15 * 60 * 1000L)
        }

        val store = ClockStore.get(this)
        if (alarm.repeatDays.isEmpty() && !alarm.isBedtimeWakeAlarm) {
            store.upsertAlarm(alarm.copy(enabled = false, skipUntilEpochMs = 0L))
        } else if (alarm.skipUntilEpochMs > 0L) {
            store.upsertAlarm(alarm.copy(skipUntilEpochMs = 0L))
        }
        AlarmScheduler.rescheduleAll(this)

        ensureChannel()
        startForeground(NOTIF_ID, buildRingingNotification(alarm))

        val haCfg = store.current.haConfig
        if (snoozeCount == 0 && alarm.skipConditionEntityId.isNotBlank() && alarm.skipConditionValue.isNotBlank() && haCfg.isConfigured) {
            io.execute {
                val shouldSkip = HaClient.evaluateConditionMatches(haCfg, alarm.skipConditionEntityId, alarm.skipConditionValue)
                handler.post {
                    if (currentAlarm?.id != alarm.id) return@post
                    if (shouldSkip) {
                        cleanupAndStop()
                    } else {
                        beginActualRinging(alarm)
                    }
                }
            }
        } else {
            beginActualRinging(alarm)
        }
    }

    private fun beginActualRinging(alarm: Alarm) {
        val store = ClockStore.get(this)
        val settings = store.current.settings
        val haCfg = store.current.haConfig
        val spCfg = store.current.spotifyConfig

        runCatching {
            startActivity(Intent(this, AlarmRingingActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
                putExtra(AlarmScheduler.EXTRA_SNOOZE_COUNT, snoozeCount)
                putExtra(EXTRA_SPEAKER_LABEL, activeSpeakerInfo)
            })
        }

        if (alarm.vibrate) startVibration()

        // Start Home Assistant physical button WebSocket listener ONLY while ringing (0% idle battery drain)
        if (settings.buttonConfig.enabled && haCfg.isConfigured) {
            buttonListener = HaButtonListener(
                haConfig = haCfg,
                buttonConfig = settings.buttonConfig,
                entityOverride = alarm.buttonEntityIdOverride,
            ) { action ->
                handler.post {
                    if (currentAlarm?.id != alarm.id) return@post
                    when (action) {
                        ButtonPressAction.SNOOZE -> handleSnooze()
                        ButtonPressAction.SNOOZE_SHORT -> handleSnooze(overrideMinutes = 5)
                        ButtonPressAction.DISMISS -> handleDismiss()
                        ButtonPressAction.OFF -> Unit
                    }
                }
            }.also { it.start() }
        }

        val normSpotifyUri = ClockMath.normalizeSpotifyUri(alarm.spotifyUri)
        val isSpotifyUri = normSpotifyUri.startsWith("spotify:") && !normSpotifyUri.startsWith("spotify://")

        when (alarm.speakerType) {
            SpeakerType.SPOTIFY_CONNECT -> {
                io.execute {
                    if (haCfg.isConfigured && (settings.homeOnlyExternalSpeakers || settings.personEntityId.isNotBlank())) {
                        val atHome = HaClient.isUserAtHome(haCfg, settings.personEntityId, settings.homeOnlyExternalSpeakers)
                        if (!atHome) {
                            playAwayFallbackOnPhone(store, spCfg, alarm)
                            return@execute
                        }
                    }
                    if (alarm.haActionsOnRing.isNotEmpty() && haCfg.isConfigured) {
                        HaClient.executeActions(haCfg, alarm.haActionsOnRing, allowExternal = !settings.homeOnlyExternalSpeakers)
                    }
                    if (spCfg.isConnected && isSpotifyUri) {
                        val startedDev = startOnSpotifyConnect(store, spCfg, alarm.spotifyDeviceId, alarm.spotifyDeviceName, normSpotifyUri, alarm)
                        if (startedDev != null) {
                            playingSpotifyDeviceId = startedDev
                            scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = false)
                        } else {
                            playAwayFallbackOnPhone(store, spCfg, alarm, reasonOverride = "Spotify fallback")
                        }
                    } else {
                        playAwayFallbackOnPhone(store, spCfg, alarm, reasonOverride = "fallback")
                    }
                }
            }

            SpeakerType.HA_SPEAKER -> {
                io.execute {
                    if (haCfg.isConfigured && (settings.homeOnlyExternalSpeakers || settings.personEntityId.isNotBlank())) {
                        val atHome = HaClient.isUserAtHome(haCfg, settings.personEntityId, settings.homeOnlyExternalSpeakers)
                        if (!atHome) {
                            playAwayFallbackOnPhone(store, spCfg, alarm)
                            return@execute
                        }
                    }
                    if (alarm.haActionsOnRing.isNotEmpty() && haCfg.isConfigured) {
                        HaClient.executeActions(haCfg, alarm.haActionsOnRing, allowExternal = !settings.homeOnlyExternalSpeakers)
                    }
                    var ok = false
                    // For explicit Direct Spotify alarms (not Music Assistant), try direct Spotify Connect if matching device is online
                    if (alarm.soundSource == SoundSource.SPOTIFY && !alarm.haSpeakerIsMusicAssistant && spCfg.isConnected && isSpotifyUri) {
                        val dev = startOnSpotifyConnect(store, spCfg, "", alarm.haSpeakerName, normSpotifyUri, alarm)
                        if (dev != null) {
                            playingSpotifyDeviceId = dev
                            ok = true
                            scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = false)
                        }
                    }
                    // Play via Home Assistant / Music Assistant (supports Spotify, Apple Music, YT Music, Tidal, Radio, Podcasts, etc.)
                    if (!ok && alarm.haSpeakerEntityId.isNotBlank() && haCfg.isConfigured) {
                        ok = startOnHaSpeaker(haCfg, store.current.haCache, alarm)
                        if (ok) {
                            playingOnHaSpeaker = true
                            scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = true)
                        }
                    }
                    // Secondary fallback: if Music Assistant speaker failed for a Spotify URI and direct Spotify Connect is signed in, try Connect
                    if (!ok && spCfg.isConnected && isSpotifyUri) {
                        val dev = startOnSpotifyConnect(store, spCfg, "", alarm.haSpeakerName, normSpotifyUri, alarm)
                        if (dev != null) {
                            playingSpotifyDeviceId = dev
                            ok = true
                            scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = false)
                        }
                    }
                    if (!ok) {
                        playAwayFallbackOnPhone(store, spCfg, alarm, reasonOverride = "fallback")
                    }
                }
            }

            SpeakerType.PHONE -> {
                if (alarm.haActionsOnRing.isNotEmpty() && haCfg.isConfigured) {
                    io.execute {
                        val allowed = !settings.homeOnlyExternalSpeakers ||
                            HaClient.isUserAtHome(haCfg, settings.personEntityId, homeOnlyExternal = true)
                        if (allowed) {
                            HaClient.executeActions(haCfg, alarm.haActionsOnRing, allowExternal = !settings.homeOnlyExternalSpeakers)
                        }
                    }
                }
                when {
                    alarm.soundSource == SoundSource.MUSIC_ASSISTANT && alarm.spotifyUri.isNotBlank() -> {
                        startMusicOnPhoneWithFallback(store, spCfg, alarm, "Music Assistant")
                    }
                    alarm.soundSource == SoundSource.SPOTIFY && normSpotifyUri.isNotBlank() -> {
                        launchPhoneSpotifyWithFallback(store, spCfg, normSpotifyUri, alarm)
                    }
                    else -> startLocalSound(alarm)
                }
            }
        }

        val autoMin = settings.autoSilenceMinutes.coerceIn(1, 60)
        handler.postDelayed({
            if (currentAlarm?.id == alarm.id) {
                handleDismiss(autoSilenced = true)
            }
        }, autoMin * 60_000L)
    }

    private fun startMusicOnPhoneWithFallback(store: ClockStore, spCfg: SpotifyConfig, alarm: Alarm, tag: String) {
        val norm = ClockMath.normalizeSpotifyUri(alarm.spotifyUri)
        if (norm.startsWith("spotify:") && !norm.startsWith("spotify://")) {
            handler.post {
                if (currentAlarm?.id == alarm.id) launchPhoneSpotifyWithFallback(store, spCfg, norm, alarm)
            }
            return
        }
        io.execute {
            val streamUrl = PhoneAudioResolver.resolveDirectStreamUrl(alarm.spotifyUri, alarm.spotifyTitle, alarm.spotifyMediaType)
            handler.post {
                if (currentAlarm?.id != alarm.id) return@post
                if (streamUrl != null) {
                    playStreamUrlOnPhone(streamUrl, alarm, tag)
                } else {
                    triggerLocalFallback(alarm, "fallback")
                }
            }
        }
    }

    /**
     * Runs on IO thread when the user is away from home (or home speaker failed):
     * streams Music Assistant radio directly on the phone or launches phone Spotify,
     * falling back to standard phone alarm ringtone if unavailable.
     */
    private fun playAwayFallbackOnPhone(
        store: ClockStore,
        spCfg: SpotifyConfig,
        alarm: Alarm,
        reasonOverride: String = "",
    ) {
        val dutch = Locale.getDefault().language == "nl"
        val tag = reasonOverride.ifBlank { if (dutch) "buitenshuis" else "away" }
        val settings = store.current.settings
        if (settings.awayFallbackMode == AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE) {
            val norm = ClockMath.normalizeSpotifyUri(alarm.spotifyUri)
            val isSpotify = norm.startsWith("spotify:") && !norm.startsWith("spotify://")
            if (alarm.soundSource == SoundSource.MUSIC_ASSISTANT && alarm.spotifyUri.isNotBlank()) {
                if (isSpotify) {
                    handler.post {
                        if (currentAlarm?.id == alarm.id) {
                            updateSpeakerBanner(alarm, "Spotify ($tag)")
                            launchPhoneSpotifyWithFallback(store, spCfg, norm, alarm)
                        }
                    }
                    return
                }
                val streamUrl = PhoneAudioResolver.resolveDirectStreamUrl(alarm.spotifyUri, alarm.spotifyTitle, alarm.spotifyMediaType)
                if (streamUrl != null) {
                    handler.post {
                        if (currentAlarm?.id == alarm.id) playStreamUrlOnPhone(streamUrl, alarm, tag)
                    }
                    return
                }
            } else if (alarm.soundSource == SoundSource.SPOTIFY && isSpotify) {
                handler.post {
                    if (currentAlarm?.id == alarm.id) {
                        updateSpeakerBanner(alarm, "Spotify ($tag)")
                        launchPhoneSpotifyWithFallback(store, spCfg, norm, alarm)
                    }
                }
                return
            }
            if (settings.awayFallbackSpotifyUri.isNotBlank()) {
                val fbNorm = ClockMath.normalizeSpotifyUri(settings.awayFallbackSpotifyUri)
                if (fbNorm.isNotBlank()) {
                    handler.post {
                        if (currentAlarm?.id == alarm.id) {
                            updateSpeakerBanner(alarm, "${settings.awayFallbackSpotifyTitle.ifBlank { "Spotify" }} ($tag)")
                            launchPhoneSpotifyWithFallback(store, spCfg, fbNorm, alarm)
                        }
                    }
                    return
                }
            }
        }
        triggerLocalFallback(alarm, tag)
    }

    private fun updateSpeakerBanner(alarm: Alarm, label: String) {
        activeSpeakerInfo = label
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildRingingNotification(alarm))
        }
    }

    private fun playStreamUrlOnPhone(streamUrl: String, alarm: Alarm, tag: String) {
        stopMediaPlayer()
        updateSpeakerBanner(alarm, "${alarm.spotifyTitle.ifBlank { "Radio" }} ($tag)")
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val targetVol = ((maxVol * alarm.volumePercent) / 100).coerceAtLeast(1)
            am.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
        }
        val started = runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(streamUrl)
                setOnPreparedListener { ready ->
                    if (currentAlarm?.id != alarm.id) {
                        runCatching { ready.release() }
                        return@setOnPreparedListener
                    }
                    val startGain = if (alarm.fadeInSeconds > 0) 0.1f else 1.0f
                    runCatching {
                        ready.setVolume(startGain, startGain)
                        ready.start()
                    }
                    if (alarm.fadeInSeconds > 0) {
                        val steps = 20
                        val stepMs = (alarm.fadeInSeconds * 1000L) / steps
                        for (i in 1..steps) {
                            handler.postDelayed({
                                val gain = 0.1f + 0.9f * (i.toFloat() / steps)
                                runCatching { player?.setVolume(gain, gain) }
                            }, i * stepMs)
                        }
                    }
                }
                setOnErrorListener { _, _, _ ->
                    if (currentAlarm?.id == alarm.id) {
                        triggerLocalFallback(alarm, "stream fallback")
                    }
                    true
                }
                prepareAsync()
            }
            player = mp
            true
        }.getOrDefault(false)

        if (!started) {
            triggerLocalFallback(alarm, "fallback")
            return
        }

        // 8-second stream watchdog: if stream did not start playing (dead URL or no mobile data), fall back to ringtone
        handler.postDelayed({
            if (currentAlarm?.id != alarm.id) return@postDelayed
            val playing = runCatching { player?.isPlaying == true }.getOrDefault(false)
            if (!playing) {
                triggerLocalFallback(alarm, "fallback")
            }
        }, 8_000L)
    }

    private fun startOnSpotifyConnect(
        store: ClockStore,
        spCfg: SpotifyConfig,
        deviceId: String,
        deviceName: String,
        spotifyUri: String,
        alarm: Alarm,
    ): String? {
        val startVol = if (alarm.fadeInSeconds > 0) (alarm.volumePercent / 4).coerceAtLeast(8) else alarm.volumePercent
        val devId = SpotifyClient.playOnConnectDevice(
            cfg = spCfg,
            preferredDeviceId = deviceId,
            preferredDeviceName = deviceName,
            spotifyUri = spotifyUri,
            volumePercent = startVol,
            shuffle = alarm.spotifyShuffle,
            onUpdated = { updated -> store.updateSpotifyConfig { updated } },
        ) ?: return null

        if (alarm.fadeInSeconds > 0) {
            val steps = (alarm.fadeInSeconds / 3).coerceIn(2, 20)
            val stepDelay = (alarm.fadeInSeconds * 1000L) / steps
            for (i in 1..steps) {
                handler.postDelayed({
                    if (playingSpotifyDeviceId == devId && currentAlarm?.id == alarm.id) {
                        val v = startVol + ((alarm.volumePercent - startVol) * i) / steps
                        io.execute {
                            SpotifyClient.setConnectVolume(store.current.spotifyConfig, devId, v) { u ->
                                store.updateSpotifyConfig { u }
                            }
                        }
                    }
                }, i * stepDelay)
            }
        }
        return devId
    }

    private var activeHaSpeakerEntityId: String = ""

    private fun startOnHaSpeaker(haCfg: HaConfig, haCache: HaCache, alarm: Alarm): Boolean {
        // Resolve the best target entity (if Music Assistant media was chosen on a raw Cast/Sonos entity, map to matching MA speaker if available)
        val cachedSpk = haCache.speakers.firstOrNull { it.entityId == alarm.haSpeakerEntityId }
        val resolvedIsMa = alarm.haSpeakerIsMusicAssistant || (cachedSpk?.isMusicAssistant == true)
        val targetEntityId = if (alarm.soundSource == SoundSource.MUSIC_ASSISTANT && !resolvedIsMa && cachedSpk != null) {
            haCache.speakers.firstOrNull {
                it.isMusicAssistant && it.state != "unavailable" && (
                    (cachedSpk.areaName.isNotBlank() && it.areaName.equals(cachedSpk.areaName, ignoreCase = true)) ||
                        it.name.equals(cachedSpk.name, ignoreCase = true)
                    )
            }?.entityId ?: alarm.haSpeakerEntityId
        } else {
            alarm.haSpeakerEntityId
        }
        val useMaService = resolvedIsMa || haCache.speakers.any { it.entityId == targetEntityId && it.isMusicAssistant }
        activeHaSpeakerEntityId = targetEntityId

        val startVol = if (alarm.fadeInSeconds > 0) (alarm.volumePercent / 4).coerceAtLeast(8) else alarm.volumePercent
        HaClient.setSpeakerVolume(haCfg, targetEntityId, startVol)

        val uriToPlay = alarm.spotifyUri.trim()
        val played = if (uriToPlay.isNotBlank()) {
            HaClient.playOnHaSpeaker(
                config = haCfg,
                speakerEntityId = targetEntityId,
                isMusicAssistant = useMaService,
                mediaUri = uriToPlay,
                mediaType = alarm.spotifyMediaType,
                shuffle = alarm.spotifyShuffle,
                radioMode = alarm.musicRadioMode,
            )
        } else false

        if (played && alarm.fadeInSeconds > 0) {
            val steps = (alarm.fadeInSeconds / 3).coerceIn(2, 20)
            val stepDelay = (alarm.fadeInSeconds * 1000L) / steps
            for (i in 1..steps) {
                handler.postDelayed({
                    if (playingOnHaSpeaker && currentAlarm?.id == alarm.id) {
                        val v = startVol + ((alarm.volumePercent - startVol) * i) / steps
                        io.execute { HaClient.setSpeakerVolume(haCfg, targetEntityId, v) }
                    }
                }, i * stepDelay)
            }
        }
        return played
    }

    private fun launchPhoneSpotifyWithFallback(store: ClockStore, spCfg: SpotifyConfig, normUri: String, alarm: Alarm) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = ((max * alarm.volumePercent) / 100).coerceAtLeast(1)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }

        // Launch Spotify app on the phone (also wakes Spotify Connect on this phone)
        val launched = runCatching {
            val intent = if (normUri.startsWith("spotify:")) {
                Intent(Intent.ACTION_VIEW, Uri.parse("$normUri:play")).apply {
                    setPackage("com.spotify.music")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    setPackage("com.spotify.music")
                    putExtra(android.app.SearchManager.QUERY, alarm.spotifyTitle.ifBlank { normUri })
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            startActivity(intent)
            true
        }.getOrDefault(false)

        // If connected to Spotify Web API, also nudge playback via API after 2.5s on the smartphone device
        if (spCfg.isConnected && normUri.startsWith("spotify:")) {
            handler.postDelayed({
                if (currentAlarm?.id != alarm.id) return@postDelayed
                if (!am.isMusicActive) {
                    io.execute {
                        val devs = SpotifyClient.getDevices(store.current.spotifyConfig) { u -> store.updateSpotifyConfig { u } }
                        val phoneDev = devs.firstOrNull { it.type.equals("Smartphone", ignoreCase = true) }
                        if (phoneDev != null) {
                            val dev = startOnSpotifyConnect(store, store.current.spotifyConfig, phoneDev.id, phoneDev.name, normUri, alarm)
                            if (dev != null) playingSpotifyDeviceId = dev
                        }
                    }
                }
            }, 2500L)
        }

        if (!launched && !spCfg.isConnected) {
            startLocalSound(alarm)
            return
        }

        // Watchdog: if Spotify is not actively playing audio after 10 seconds, play local ringtone so you never oversleep
        handler.postDelayed({
            if (currentAlarm?.id != alarm.id) return@postDelayed
            if (!am.isMusicActive) {
                startLocalSound(alarm)
            }
        }, 10_000L)
    }

    /**
     * Safety watchdog: 10 seconds after requesting playback on Home Assistant / Music Assistant or
     * Spotify Connect, verifies the speaker actually transitioned to 'playing'. If the music service
     * silently failed (expired token, offline speaker, dead stream, internet down), automatically
     * falls back to the phone's standard alarm sound so the user never oversleeps.
     */
    private fun scheduleExternalPlaybackWatchdog(alarm: Alarm, isHaSpeaker: Boolean) {
        handler.postDelayed({
            if (currentAlarm?.id != alarm.id || player != null) return@postDelayed
            io.execute {
                val store = ClockStore.get(this)
                val actuallyPlaying = if (isHaSpeaker) {
                    val target = activeHaSpeakerEntityId.ifBlank { alarm.haSpeakerEntityId }
                    val st = HaClient.getEntityState(store.current.haConfig, target)?.optString("state", "")?.lowercase()
                    st == "playing" || st == "buffering"
                } else {
                    SpotifyClient.isActivelyPlaying(store.current.spotifyConfig) { u -> store.updateSpotifyConfig { u } }
                }
                if (!actuallyPlaying && currentAlarm?.id == alarm.id) {
                    triggerLocalFallback(alarm, "fallback")
                }
            }
        }, 10_000L)
    }

    private fun triggerLocalFallback(alarm: Alarm, reason: String) {
        handler.post {
            if (currentAlarm?.id != alarm.id) return@post
            activeSpeakerInfo = "Phone ($reason)"
            runCatching {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildRingingNotification(alarm))
            }
            startLocalSound(alarm)
        }
    }

    private fun startLocalSound(alarm: Alarm) {
        stopMediaPlayer()
        val candidates = listOfNotNull(
            alarm.ringtoneUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() },
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
        ).distinct()

        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val targetVol = ((maxVol * alarm.volumePercent) / 100).coerceAtLeast(1)
            am.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
        }

        for (uri in candidates) {
            val started = runCatching {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(applicationContext, uri)
                    isLooping = true
                    prepare()
                    val startGain = if (alarm.fadeInSeconds > 0) 0.1f else 1.0f
                    setVolume(startGain, startGain)
                    start()
                }
                player = mp
                if (alarm.fadeInSeconds > 0) {
                    val steps = 20
                    val stepMs = (alarm.fadeInSeconds * 1000L) / steps
                    for (i in 1..steps) {
                        handler.postDelayed({
                            val gain = 0.1f + 0.9f * (i.toFloat() / steps)
                            runCatching { player?.setVolume(gain, gain) }
                        }, i * stepMs)
                    }
                }
                true
            }.getOrDefault(false)
            if (started) return
        }

        // Ultimate last-resort audible alarm tone if even all system ringtones are unavailable
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            toneGenerator = tg
            val beepLoop = object : Runnable {
                override fun run() {
                    if (currentAlarm?.id == alarm.id && toneGenerator === tg) {
                        runCatching { tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600) }
                        handler.postDelayed(this, 1200L)
                    }
                }
            }
            handler.post(beepLoop)
        }
    }

    private fun handleSnooze(overrideMinutes: Int? = null) {
        val alarm = currentAlarm
        stopPlaybackOnly()
        if (alarm != null && alarm.snoozeEnabled && (alarm.snoozeMaxCount == 0 || snoozeCount < alarm.snoozeMaxCount)) {
            val mins = (overrideMinutes ?: alarm.snoozeMinutes).coerceIn(1, 60)
            AlarmScheduler.scheduleSnooze(this, alarm.id, mins, snoozeCount + 1)
        }
        sendBroadcast(Intent(ACTION_RINGING_CLOSED).setPackage(packageName))
        cleanupAndStop()
    }

    private fun handleDismiss(autoSilenced: Boolean = false) {
        val alarm = currentAlarm
        val store = ClockStore.get(this)
        stopPlaybackOnly()
        stopService(Intent(this, WakeUpLightService::class.java))

        if (alarm != null) {
            AlarmScheduler.cancelSnooze(this, alarm.id)
            if (!autoSilenced && alarm.haActionsOnDismiss.isNotEmpty() && store.current.haConfig.isConfigured) {
                val haCfg = store.current.haConfig
                val settings = store.current.settings
                io.execute {
                    val allowed = !settings.homeOnlyExternalSpeakers ||
                        HaClient.isUserAtHome(haCfg, settings.personEntityId, homeOnlyExternal = true)
                    if (allowed) {
                        HaClient.executeActions(haCfg, alarm.haActionsOnDismiss, allowExternal = !settings.homeOnlyExternalSpeakers)
                    }
                }
            }
            if (!autoSilenced && (alarm.isBedtimeWakeAlarm || store.current.bedtime.sleepModeActiveNow)) {
                SleepModeController.setSleepMode(this, enable = false, runHaActions = true)
            }
        }
        sendBroadcast(Intent(ACTION_RINGING_CLOSED).setPackage(packageName))
        cleanupAndStop()
    }

    private fun stopPlaybackOnly() {
        handler.removeCallbacksAndMessages(null)
        buttonListener?.stop()
        buttonListener = null
        stopMediaPlayer()
        stopVibration()
        val store = ClockStore.get(this)
        val spDev = playingSpotifyDeviceId
        if (spDev != null) {
            playingSpotifyDeviceId = null
            io.execute {
                SpotifyClient.pausePlayback(store.current.spotifyConfig, spDev) { u -> store.updateSpotifyConfig { u } }
            }
        }
        val alarm = currentAlarm
        val spkToStop = activeHaSpeakerEntityId.ifBlank { alarm?.haSpeakerEntityId.orEmpty() }
        if (playingOnHaSpeaker && spkToStop.isNotBlank()) {
            val haCfg = store.current.haConfig
            playingOnHaSpeaker = false
            activeHaSpeakerEntityId = ""
            io.execute { HaClient.stopHaSpeaker(haCfg, spkToStop) }
        }
    }

    private fun stopMediaPlayer() {
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        runCatching {
            toneGenerator?.stopTone()
            toneGenerator?.release()
        }
        toneGenerator = null
    }

    private fun startVibration() {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator = v
        runCatching {
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 500, 600, 900), 0))
        }
    }

    private fun stopVibration() {
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun cleanupAndStop() {
        currentAlarm = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopPlaybackOnly()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildRingingNotification(alarm: Alarm): Notification {
        val fullIntent = Intent(this, AlarmRingingActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
            putExtra(AlarmScheduler.EXTRA_SNOOZE_COUNT, snoozeCount)
            putExtra(EXTRA_SPEAKER_LABEL, activeSpeakerInfo)
        }
        val fullPi = PendingIntent.getActivity(this, 7001, fullIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val dismissPi = PendingIntent.getBroadcast(
            this, 7002,
            Intent(this, AlarmReceiver::class.java).apply {
                action = AlarmScheduler.ACTION_STOP_ALARM
                putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snoozePi = PendingIntent.getBroadcast(
            this, 7003,
            Intent(this, AlarmReceiver::class.java).apply {
                action = AlarmScheduler.ACTION_SNOOZE_ALARM
                putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarm.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = alarm.label.ifBlank { alarm.formattedTime() }
        val subtitle = "${alarm.formattedTime()} • $activeSpeakerInfo"

        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_alarm)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setFullScreenIntent(fullPi, true)
            .setContentIntent(fullPi)
            .addAction(Notification.Action.Builder(null, "Stop", dismissPi).build())

        if (alarm.snoozeEnabled) {
            b.addAction(Notification.Action.Builder(null, "Snooze (${alarm.snoozeMinutes}m)", snoozePi).build())
        }
        return b.build()
    }

    companion object {
        const val CHANNEL_ID = "hassclock_alarms"
        const val NOTIF_ID = 4101
        const val ACTION_START = "io.github.leerumax.hassclock.svc.ALARM_START"
        const val ACTION_SNOOZE = "io.github.leerumax.hassclock.svc.ALARM_SNOOZE"
        const val ACTION_SNOOZE_SHORT = "io.github.leerumax.hassclock.svc.ALARM_SNOOZE_SHORT"
        const val ACTION_DISMISS = "io.github.leerumax.hassclock.svc.ALARM_DISMISS"
        const val ACTION_RINGING_CLOSED = "io.github.leerumax.hassclock.RINGING_CLOSED"
        const val EXTRA_SPEAKER_LABEL = "speaker_label"
    }
}
