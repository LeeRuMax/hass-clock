package io.github.leerumax.hassclock.alarm

import io.github.leerumax.hassclock.media.NowPlaying
import io.github.leerumax.hassclock.media.NowPlayingTracker
import io.github.leerumax.hassclock.media.MaArtContext
import io.github.leerumax.hassclock.compat.LegacyStreamPlayer
import io.github.leerumax.hassclock.compat.Compat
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
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.util.Log
import io.github.leerumax.hassclock.AlarmRingingActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaButtonListener
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.HaServiceResult
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.ha.PhoneAudioResolver
import io.github.leerumax.hassclock.model.*
import io.github.leerumax.hassclock.sleep.SleepModeController
import io.github.leerumax.hassclock.spotify.SpotifyClient
import io.github.leerumax.hassclock.util.LocaleHelper
import io.github.leerumax.hassclock.util.NetworkWakeHelper
import java.util.concurrent.Executors

class AlarmService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var player: MediaPlayer? = null
    /** API < 24 only: ExoPlayer-based stream player (see compat/LegacyStreamPlayer). */
    private var streamPlayer: LegacyStreamPlayer? = null
    private var toneGenerator: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var buttonListener: HaButtonListener? = null
    private var currentAlarm: Alarm? = null
    private var snoozeCount: Int = 0
    private var playingOnHaSpeaker: Boolean = false
    private var playingSpotifyDeviceId: String? = null
    private var activeSpeakerInfo: String = ""
    /**
     * True once AlarmRingingActivity is on screen. The ringing notification is then re-posted on a
     * low-importance channel without full-screen intent, so the heads-up banner no longer covers
     * the top of the ringing screen. The foreground-service notification itself must stay.
     */
    private var ringingScreenShown = false
    /** Feeds the ringing screen's player card (title, artist, cover). */
    private val nowPlayingTracker = NowPlayingTracker()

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
            ACTION_RINGING_SHOWN -> if (!onRingingScreenShown()) stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startRinging(alarm: Alarm) {
        stopPlaybackOnly()
        AlarmScheduler.cancelPreAlarmNotification(this, alarm.id)
        currentAlarm = alarm
        ringingScreenShown = false
        NowPlaying.clear()
        playingOnHaSpeaker = false
        playingSpotifyDeviceId = null
        activeSpeakerInfo = alarm.speakerDisplayName(LocaleHelper.localizedContext(this).getString(R.string.common_phone))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HassClock:AlarmRing").apply {
            acquire(15 * 60 * 1000L)
        }
        NetworkWakeHelper.releaseQuietly(wifiLock)
        wifiLock = NetworkWakeHelper.acquireWifiLock(this, "HassClock:AlarmWifi")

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

        // Turn off Android Do Not Disturb directly on the phone when an alarm rings (works offline & without HA)
        if (settings.turnOffDndOnAlarm) {
            SleepModeController.disableDndOnAlarm(this)
        }
        // Notify HA companion integration / webhook immediately that this alarm is ringing
        HassClockBridge.pushEvent(this, "ringing", alarm.id)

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

        val spotifyAppUri = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
        val isSpotifyUri = spotifyAppUri.isNotBlank()
        Log.i(
            TAG,
            "Ringing alarm=${alarm.id} speaker=${alarm.speakerType} haSpk=${alarm.haSpeakerEntityId} " +
                "src=${alarm.soundSource} uri=${alarm.spotifyUri} spUri=$spotifyAppUri spConnected=${spCfg.isConnected}"
        )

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
                    val resolvedSpUri = resolveSpotifyUriForPlayback(store, spCfg, alarm, spotifyAppUri)
                    if (spCfg.isConnected && resolvedSpUri.isNotBlank()) {
                        val startedDev = startOnSpotifyConnect(store, spCfg, alarm.spotifyDeviceId, alarm.spotifyDeviceName, resolvedSpUri, alarm)
                        if (startedDev != null) {
                            playingSpotifyDeviceId = startedDev
                            nowPlayingTracker.startSpotify(store)
                            scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = false)
                        } else {
                            playAwayFallbackOnPhone(store, spCfg, alarm, reasonOverride = "Spotify fallback", resolvedSpotifyUri = resolvedSpUri)
                        }
                    } else {
                        playAwayFallbackOnPhone(store, spCfg, alarm, reasonOverride = "fallback", resolvedSpotifyUri = resolvedSpUri)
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
                    var resolvedSpUri = spotifyAppUri

                    // For explicit Direct Spotify alarms on non-MA speakers (e.g. standalone Sonos/Cast), try Spotify Connect first.
                    // For Music Assistant speakers, go straight to Music Assistant (faster & exact entity targeting) and keep
                    // Spotify Connect below as automatic rescue if MA fails.
                    val spkIsMa = alarm.haSpeakerIsMusicAssistant ||
                        store.current.haCache.speakers.any { it.entityId == alarm.haSpeakerEntityId && it.isMusicAssistant }
                    if (alarm.soundSource == SoundSource.SPOTIFY && !spkIsMa && spCfg.isConnected) {
                        if (resolvedSpUri.isBlank()) {
                            resolvedSpUri = resolveSpotifyUriForPlayback(store, spCfg, alarm, spotifyAppUri)
                        }
                        if (resolvedSpUri.isNotBlank()) {
                            val dev = startOnSpotifyConnect(store, spCfg, "", alarm.haSpeakerName, resolvedSpUri, alarm)
                            if (dev != null) {
                                playingSpotifyDeviceId = dev
                                nowPlayingTracker.startSpotify(store)
                                ok = true
                                scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = false)
                            }
                        }
                    }

                    // Play via Home Assistant / Music Assistant (supports Spotify, Apple Music, YT Music, Tidal, Radio, Podcasts, etc.)
                    if (!ok && alarm.haSpeakerEntityId.isNotBlank() && haCfg.isConfigured) {
                        ok = startOnHaSpeaker(haCfg, store.current.haCache, alarm)
                        if (ok) {
                            playingOnHaSpeaker = true
                            nowPlayingTracker.startHaSpeaker(haCfg, alarm.haSpeakerEntityId, alarm.haSpeakerName, allowExternal = !settings.homeOnlyExternalSpeakers, ma = maArtContext())
                            scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = true)
                        }
                    }

                    // Secondary rescue: if Music Assistant failed (e.g. MA Spotify provider expired) and direct Spotify is connected,
                    // resolve the Spotify URI (including library:// playlist title match) and try Spotify Connect on the same speaker!
                    if (!ok && spCfg.isConnected) {
                        if (resolvedSpUri.isBlank()) {
                            resolvedSpUri = resolveSpotifyUriForPlayback(store, spCfg, alarm, spotifyAppUri)
                        }
                        if (resolvedSpUri.isNotBlank()) {
                            val dev = startOnSpotifyConnect(store, spCfg, "", alarm.haSpeakerName, resolvedSpUri, alarm)
                            if (dev != null) {
                                playingSpotifyDeviceId = dev
                                nowPlayingTracker.startSpotify(store)
                                ok = true
                                scheduleExternalPlaybackWatchdog(alarm, isHaSpeaker = false)
                            }
                        }
                    }

                    if (!ok) {
                        playAwayFallbackOnPhone(store, spCfg, alarm, reasonOverride = "fallback", resolvedSpotifyUri = resolvedSpUri)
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
                        if (alarm.spotifyUri.trim().startsWith("media-source://", ignoreCase = true)) {
                            // HA media-source:// URIs resolve server-side for HA speakers; on the phone's own speaker
                            // play the phone's local alarm ringtone/audio file immediately and reliably.
                            startLocalSound(alarm)
                        } else {
                            startMusicOnPhoneWithFallback(store, spCfg, alarm, "Music Assistant")
                        }
                    }
                    alarm.soundSource == SoundSource.SPOTIFY && (isSpotifyUri || alarm.spotifyTitle.isNotBlank() || alarm.spotifyUri.isNotBlank()) -> {
                        if (isSpotifyUri) {
                            launchPhoneSpotifyWithFallback(store, spCfg, spotifyAppUri, alarm)
                        } else {
                            io.execute {
                                val resolved = resolveSpotifyUriForPlayback(store, spCfg, alarm, spotifyAppUri)
                                handler.post {
                                    if (currentAlarm?.id == alarm.id) {
                                        launchPhoneSpotifyWithFallback(store, spCfg, resolved.ifBlank { alarm.spotifyUri }, alarm)
                                    }
                                }
                            }
                        }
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

    private fun resolveSpotifyUriForPlayback(
        store: ClockStore,
        spCfg: SpotifyConfig,
        alarm: Alarm,
        alreadyCanonical: String,
    ): String {
        if (alreadyCanonical.isNotBlank()) return alreadyCanonical
        if (alarm.spotifyMediaType.equals("radio", ignoreCase = true)) return ""
        if (!spCfg.isConnected || alarm.spotifyTitle.isBlank()) return ""
        return SpotifyClient.resolveUriByTitle(
            cfg = spCfg,
            title = alarm.spotifyTitle,
            mediaType = alarm.spotifyMediaType,
            cachedPlaylists = store.current.haCache.cachedPlaylists,
        ) { u -> store.updateSpotifyConfig { u } }.orEmpty()
    }

    private fun startMusicOnPhoneWithFallback(store: ClockStore, spCfg: SpotifyConfig, alarm: Alarm, tag: String) {
        val spUri = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
        if (spUri.isNotBlank()) {
            handler.post {
                if (currentAlarm?.id == alarm.id) launchPhoneSpotifyWithFallback(store, spCfg, spUri, alarm)
            }
            return
        }
        io.execute {
            val streamUrl = PhoneAudioResolver.resolveDirectStreamUrl(alarm.spotifyUri, alarm.spotifyTitle, alarm.spotifyMediaType)
            if (streamUrl != null) {
                handler.post {
                    if (currentAlarm?.id == alarm.id) playStreamUrlOnPhone(streamUrl, alarm, tag)
                }
                return@execute
            }
            // If MA item is a library:// playlist/track/album (not radio), rescue via Spotify when signed in
            val rescued = resolveSpotifyUriForPlayback(store, spCfg, alarm, "")
            handler.post {
                if (currentAlarm?.id != alarm.id) return@post
                if (rescued.isNotBlank()) {
                    launchPhoneSpotifyWithFallback(store, spCfg, rescued, alarm)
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
        resolvedSpotifyUri: String = "",
    ) {
        val lctx = LocaleHelper.localizedContext(this)
        val tag = reasonOverride.ifBlank { lctx.getString(R.string.alarm_away_tag) }
        val settings = store.current.settings
        if (settings.awayFallbackMode == AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE) {
            val spUri = resolvedSpotifyUri.ifBlank {
                resolveSpotifyUriForPlayback(store, spCfg, alarm, ClockMath.toSpotifyAppUri(alarm.spotifyUri))
            }
            if (alarm.soundSource == SoundSource.MUSIC_ASSISTANT && alarm.spotifyUri.isNotBlank()) {
                if (spUri.isNotBlank()) {
                    handler.post {
                        if (currentAlarm?.id == alarm.id) {
                            updateSpeakerBanner(alarm, "Spotify ($tag)")
                            launchPhoneSpotifyWithFallback(store, spCfg, spUri, alarm)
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
            } else if (alarm.soundSource == SoundSource.SPOTIFY && (spUri.isNotBlank() || alarm.spotifyTitle.isNotBlank())) {
                handler.post {
                    if (currentAlarm?.id == alarm.id) {
                        updateSpeakerBanner(alarm, "Spotify ($tag)")
                        launchPhoneSpotifyWithFallback(store, spCfg, spUri, alarm)
                    }
                }
                return
            }
            if (settings.awayFallbackSpotifyUri.isNotBlank()) {
                val fbSp = ClockMath.toSpotifyAppUri(settings.awayFallbackSpotifyUri)
                    .ifBlank { ClockMath.normalizeSpotifyUri(settings.awayFallbackSpotifyUri) }
                if (fbSp.isNotBlank()) {
                    handler.post {
                        if (currentAlarm?.id == alarm.id) {
                            updateSpeakerBanner(alarm, "${settings.awayFallbackSpotifyTitle.ifBlank { "Spotify" }} ($tag)")
                            launchPhoneSpotifyWithFallback(store, spCfg, fbSp, alarm)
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
        runCatching {
            sendBroadcast(Intent(ACTION_SPEAKER_LABEL_UPDATED).setPackage(packageName).putExtra(EXTRA_SPEAKER_LABEL, label))
        }
    }

    private fun playStreamUrlOnPhone(streamUrl: String, alarm: Alarm, tag: String) {
        stopMediaPlayer()
        updateSpeakerBanner(alarm, "${alarm.spotifyTitle.ifBlank { "Radio" }} ($tag)")
        nowPlayingTracker.startRadio(streamUrl, alarm.spotifyTitle, ma = maArtContext())
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val targetVol = ((maxVol * alarm.volumePercent) / 100).coerceAtLeast(1)
            am.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
        }
        if (LegacyStreamPlayer.isNeeded) {
            playStreamLegacy(streamUrl, alarm)
            return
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

    /** Android 5.x/6.x path of [playStreamUrlOnPhone]: ExoPlayer + OkHttp instead of MediaPlayer. */
    private fun playStreamLegacy(streamUrl: String, alarm: Alarm) {
        val startGain = if (alarm.fadeInSeconds > 0) 0.1f else 1.0f
        val sp = runCatching {
            LegacyStreamPlayer(
                context = this,
                url = streamUrl,
                usage = androidx.media3.common.C.USAGE_ALARM,
                startVolume = startGain,
                onStarted = {
                    if (currentAlarm?.id == alarm.id && alarm.fadeInSeconds > 0) {
                        val steps = 20
                        val stepMs = (alarm.fadeInSeconds * 1000L) / steps
                        for (i in 1..steps) {
                            handler.postDelayed({
                                val gain = 0.1f + 0.9f * (i.toFloat() / steps)
                                streamPlayer?.setVolume(gain)
                            }, i * stepMs)
                        }
                    }
                },
                onFailed = {
                    if (currentAlarm?.id == alarm.id) triggerLocalFallback(alarm, "stream fallback")
                },
            )
        }.getOrNull()
        if (sp == null) {
            triggerLocalFallback(alarm, "fallback")
            return
        }
        streamPlayer = sp
        // Same safety net as the MediaPlayer path, a bit longer: live streams buffer slower on old devices.
        handler.postDelayed({
            if (currentAlarm?.id != alarm.id || streamPlayer !== sp) return@postDelayed
            if (!sp.isPlaying) triggerLocalFallback(alarm, "fallback")
        }, 15_000L)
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
        val res = SpotifyClient.playOnConnectDeviceDetailed(
            cfg = spCfg,
            preferredDeviceId = deviceId,
            preferredDeviceName = deviceName,
            spotifyUri = spotifyUri,
            volumePercent = startVol,
            shuffle = alarm.spotifyShuffle,
            onUpdated = { updated -> store.updateSpotifyConfig { updated } },
        )
        if (!res.ok) {
            Log.w(TAG, "Spotify Connect failed on '$deviceName' ($deviceId): ${res.error}")
            return null
        }
        val devId = res.deviceId ?: return null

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
        val uriToPlay = alarm.spotifyUri.trim()
        val isMediaSource = uriToPlay.startsWith("media-source://", ignoreCase = true)
        val cachedSpk = haCache.speakers.firstOrNull { it.entityId == alarm.haSpeakerEntityId }
        val resolvedIsMa = alarm.haSpeakerIsMusicAssistant || (cachedSpk?.isMusicAssistant == true)
        val targetEntityId = if (!isMediaSource && alarm.soundSource == SoundSource.MUSIC_ASSISTANT && !resolvedIsMa && cachedSpk != null) {
            haCache.speakers.firstOrNull {
                it.isMusicAssistant && it.state != "unavailable" && (
                    (cachedSpk.areaName.isNotBlank() && it.areaName.equals(cachedSpk.areaName, ignoreCase = true)) ||
                        it.name.equals(cachedSpk.name, ignoreCase = true)
                    )
            }?.entityId ?: alarm.haSpeakerEntityId
        } else {
            alarm.haSpeakerEntityId
        }
        val useMaService = !isMediaSource && (resolvedIsMa || haCache.speakers.any { it.entityId == targetEntityId && it.isMusicAssistant })
        activeHaSpeakerEntityId = targetEntityId

        val startVol = if (alarm.fadeInSeconds > 0) (alarm.volumePercent / 4).coerceAtLeast(8) else alarm.volumePercent
        HaClient.setSpeakerVolume(haCfg, targetEntityId, startVol)

        val playRes = if (uriToPlay.isNotBlank()) {
            HaClient.playOnHaSpeakerDetailed(
                config = haCfg,
                speakerEntityId = targetEntityId,
                isMusicAssistant = useMaService,
                mediaUri = uriToPlay,
                mediaType = alarm.spotifyMediaType,
                shuffle = alarm.spotifyShuffle,
                radioMode = alarm.musicRadioMode,
            )
        } else {
            HaServiceResult(-1, "Empty media URI")
        }
        if (!playRes.ok) {
            Log.w(TAG, "HA speaker '$targetEntityId' (ma=$useMaService) failed (${playRes.code}): ${playRes.errorMessage}")
        }
        val played = playRes.ok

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

    private fun launchPhoneSpotifyWithFallback(store: ClockStore, spCfg: SpotifyConfig, rawUri: String, alarm: Alarm) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = ((max * alarm.volumePercent) / 100).coerceAtLeast(1)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }

        val canonicalUri = ClockMath.toSpotifyAppUri(rawUri)
        val hasCanonical = canonicalUri.isNotBlank()

        fun startSpotifyAppIntent(): Boolean = runCatching {
            val intent = when {
                // When direct Spotify API is connected, open the clean URI (without deprecated :play suffix)
                // to wake Spotify Connect on this phone; Connect API then starts exact playback + shuffle.
                spCfg.isConnected && hasCanonical -> {
                    Intent(Intent.ACTION_VIEW, Uri.parse(canonicalUri)).apply {
                        setPackage("com.spotify.music")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                // Without Connect API, MEDIA_PLAY_FROM_SEARCH is the only intent Spotify reliably auto-plays.
                alarm.spotifyTitle.isNotBlank() -> {
                    Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                        setPackage("com.spotify.music")
                        putExtra(android.app.SearchManager.QUERY, alarm.spotifyTitle)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                hasCanonical -> {
                    Intent(Intent.ACTION_VIEW, Uri.parse(canonicalUri)).apply {
                        setPackage("com.spotify.music")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                else -> return false
            }
            startActivity(intent)
            true
        }.getOrDefault(false)

        fun tryPlayOnPhoneConnect(onFinished: (Boolean) -> Unit = {}) {
            if (!spCfg.isConnected || !hasCanonical) {
                onFinished(false)
                return
            }
            io.execute {
                val devs = SpotifyClient.getDevices(store.current.spotifyConfig) { u -> store.updateSpotifyConfig { u } }
                val phoneDev = SpotifyClient.findPhoneConnectDevice(devs)
                    ?: SpotifyClient.matchConnectDevice(devs, "", Build.MODEL)
                if (phoneDev != null && currentAlarm?.id == alarm.id) {
                    val dev = startOnSpotifyConnect(store, store.current.spotifyConfig, phoneDev.id, phoneDev.name, canonicalUri, alarm)
                    if (dev != null) {
                        playingSpotifyDeviceId = dev
                        nowPlayingTracker.startSpotify(store)
                        Log.i(TAG, "Started Spotify directly on phone Connect device '${phoneDev.name}'")
                        onFinished(true)
                        return@execute
                    }
                }
                onFinished(false)
            }
        }

        if (spCfg.isConnected && hasCanonical) {
            // 1. Try playing immediately via Spotify Connect (works even when screen is locked, no app switch needed!)
            tryPlayOnPhoneConnect { startedImmediately ->
                if (!startedImmediately && currentAlarm?.id == alarm.id) {
                    handler.post {
                        if (currentAlarm?.id != alarm.id) return@post
                        val launched = startSpotifyAppIntent()
                        Log.i(TAG, "Woke Spotify app on phone (launched=$launched) for $canonicalUri")
                        // Poll Spotify Connect at 2s, 4.5s, and 7.5s while Spotify registers this Smartphone
                        for (delayMs in longArrayOf(2_000L, 4_500L, 7_500L)) {
                            handler.postDelayed({
                                if (currentAlarm?.id != alarm.id) return@postDelayed
                                if (playingSpotifyDeviceId == null && !am.isMusicActive) {
                                    tryPlayOnPhoneConnect()
                                }
                            }, delayMs)
                        }
                    }
                }
            }
        } else {
            val launched = startSpotifyAppIntent()
            if (!launched) {
                triggerLocalFallback(alarm, "Spotify fallback")
                return
            }
        }

        // 12-second safety watchdog: verify Spotify actually started playing audio, else trigger ringtone
        handler.postDelayed({
            if (currentAlarm?.id != alarm.id || player != null || streamPlayer != null) return@postDelayed
            if (am.isMusicActive) return@postDelayed
            val spDev = playingSpotifyDeviceId
            if (spDev != null && store.current.spotifyConfig.isConnected) {
                io.execute {
                    val active = SpotifyClient.isActivelyPlaying(store.current.spotifyConfig) { u ->
                        store.updateSpotifyConfig { u }
                    }
                    if (!active && !am.isMusicActive && currentAlarm?.id == alarm.id && player == null && streamPlayer == null) {
                        triggerLocalFallback(alarm, "Spotify fallback")
                    }
                }
            } else {
                triggerLocalFallback(alarm, "Spotify fallback")
            }
        }, 12_000L)
    }

    /**
     * Safety watchdog: 12 seconds after requesting playback on Home Assistant / Music Assistant or
     * Spotify Connect, verifies the speaker actually transitioned to 'playing'. If the music service
     * silently failed (expired token, offline speaker, dead stream, internet down), automatically
     * falls back to the phone's standard alarm sound so the user never oversleeps.
     */
    private fun scheduleExternalPlaybackWatchdog(alarm: Alarm, isHaSpeaker: Boolean) {
        handler.postDelayed({
            if (currentAlarm?.id != alarm.id || player != null || streamPlayer != null) return@postDelayed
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
                    Log.w(TAG, "Watchdog: external playback not active after 12s (isHa=$isHaSpeaker), falling back to phone")
                    triggerLocalFallback(alarm, "fallback")
                }
            }
        }, 12_000L)
    }

    private fun triggerLocalFallback(alarm: Alarm, reason: String) {
        handler.post {
            if (currentAlarm?.id != alarm.id) return@post
            val lctx = LocaleHelper.localizedContext(this)
            val phoneLabel = lctx.getString(R.string.common_phone)
            val reasonText = if (reason == "fallback") lctx.getString(R.string.alarm_fallback_tag) else reason
            updateSpeakerBanner(alarm, "$phoneLabel ($reasonText)")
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
                    nowPlayingTracker.startRingtone(ringtoneTitle(alarm, uri))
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
        nowPlayingTracker.startRingtone(LocaleHelper.localizedContext(this).getString(R.string.now_playing_alarm_tone))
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

    /** HA + Music Assistant entry used to look up the current song's cover, or null when MA is not set up. */
    private fun maArtContext(): MaArtContext? {
        val st = ClockStore.get(this).current
        val entry = st.haCache.musicAssistantEntryId
        return if (st.haConfig.isConfigured && entry.isNotBlank()) MaArtContext(st.haConfig, entry) else null
    }

    /** Display name of the ringtone actually played (the alarm's own title when it is the alarm's ringtone). */
    private fun ringtoneTitle(alarm: Alarm, uri: Uri): String {
        if (alarm.ringtoneUri.isNotBlank() && uri.toString() == alarm.ringtoneUri && alarm.ringtoneTitle.isNotBlank()) {
            return alarm.ringtoneTitle
        }
        return runCatching { RingtoneManager.getRingtone(this, uri)?.getTitle(this) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: LocaleHelper.localizedContext(this).getString(R.string.now_playing_alarm_tone)
    }

    private fun handleSnooze(overrideMinutes: Int? = null) {
        val alarm = currentAlarm
        stopPlaybackOnly()
        if (alarm != null && alarm.snoozeEnabled && (alarm.snoozeMaxCount == 0 || snoozeCount < alarm.snoozeMaxCount)) {
            val mins = (overrideMinutes ?: alarm.snoozeMinutes).coerceIn(1, 60)
            AlarmScheduler.scheduleSnooze(this, alarm.id, mins, snoozeCount + 1)
        }
        if (alarm != null) {
            HassClockBridge.pushEvent(this, "snoozed", alarm.id)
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
            HassClockBridge.pushEvent(this, "dismissed", alarm.id)
        }

        if (alarm != null) {
            AlarmScheduler.cancelSnooze(this, alarm.id)
            if (!autoSilenced && alarm.haActionsOnDismiss.isNotEmpty() && store.current.haConfig.isConfigured) {
                val haCfg = store.current.haConfig
                val settings = store.current.settings
                val appCtx = applicationContext
                val dismissActions = alarm.haActionsOnDismiss
                io.execute {
                    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    val dCpuLock = runCatching {
                        pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HassClock:DismissAction")?.apply {
                            setReferenceCounted(false)
                            acquire(15_000L)
                        }
                    }.getOrNull()
                    val dWifiLock = NetworkWakeHelper.acquireWifiLock(appCtx, "HassClock:DismissWifi")
                    try {
                        val allowed = !settings.homeOnlyExternalSpeakers ||
                            HaClient.isUserAtHome(haCfg, settings.personEntityId, homeOnlyExternal = true)
                        if (allowed) {
                            HaClient.executeActions(haCfg, dismissActions, allowExternal = !settings.homeOnlyExternalSpeakers)
                        }
                    } finally {
                        NetworkWakeHelper.releaseQuietly(dWifiLock)
                        NetworkWakeHelper.releaseQuietly(dCpuLock)
                    }
                }
            }
            val sleepActive = SleepModeController.isEffectiveSleepModeActive(this, store.current.bedtime)
            if (!autoSilenced && (alarm.isBedtimeWakeAlarm || sleepActive)) {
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
        streamPlayer?.release()
        streamPlayer = null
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
            Compat.vibrateWaveform(v, longArrayOf(0, 600, 500, 600, 900), 0)
        }
    }

    private fun stopVibration() {
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun cleanupAndStop() {
        currentAlarm = null
        nowPlayingTracker.stop()
        NowPlaying.clear()
        NetworkWakeHelper.releaseQuietly(wifiLock)
        wifiLock = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        Compat.stopForegroundRemove(this)
        stopSelf()
    }

    override fun onDestroy() {
        nowPlayingTracker.shutdown()
        NowPlaying.clear()
        stopPlaybackOnly()
        NetworkWakeHelper.releaseQuietly(wifiLock)
        wifiLock = null
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun ensureChannel() {
        val lctx = LocaleHelper.localizedContext(this)
        Compat.createChannel(this) {
            NotificationChannel(CHANNEL_ID, lctx.getString(R.string.notif_channel_alarms), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setBypassDnd(true)
            }
        }
        // Same notification once the ringing screen is visible: no heads-up banner.
        Compat.createChannel(this) {
            NotificationChannel(QUIET_CHANNEL_ID, lctx.getString(R.string.notif_channel_alarm_active), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        }
    }

    /** Called by AlarmRingingActivity.onResume(): replace the heads-up notification by a quiet one. */
    private fun onRingingScreenShown(): Boolean {
        // Not ringing (e.g. screen recreated after dismiss): let the caller stop this idle start.
        val alarm = currentAlarm ?: return false
        if (ringingScreenShown) return true
        ringingScreenShown = true
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildRingingNotification(alarm))
        }
        return true
    }

    private fun buildRingingNotification(alarm: Alarm): Notification {
        val lctx = LocaleHelper.localizedContext(this)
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

        val quiet = ringingScreenShown
        val b = Compat.notificationBuilder(
            this,
            if (quiet) QUIET_CHANNEL_ID else CHANNEL_ID,
            if (quiet) NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_HIGH,
        )
            .setSmallIcon(R.drawable.ic_notif_alarm)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(fullPi)
        // Full-screen intent only while the ringing screen is not shown yet (it is what brings the
        // screen up when the device is locked / the activity could not be started directly).
        if (!quiet) b.setFullScreenIntent(fullPi, true)
            .addAction(Compat.action(lctx.getString(R.string.common_stop), dismissPi))

        if (alarm.snoozeEnabled) {
            b.addAction(
                Compat.action(lctx.getString(R.string.notif_action_snooze_min, alarm.snoozeMinutes), snoozePi)
            )
        }
        return b.build()
    }

    companion object {
        private const val TAG = "HassClock"
        const val CHANNEL_ID = "hassclock_alarms"
        const val QUIET_CHANNEL_ID = "hassclock_alarm_active"
        const val ACTION_RINGING_SHOWN = "io.github.leerumax.hassclock.svc.ALARM_RINGING_SHOWN"
        const val NOTIF_ID = 4101
        const val ACTION_START = "io.github.leerumax.hassclock.svc.ALARM_START"
        const val ACTION_SNOOZE = "io.github.leerumax.hassclock.svc.ALARM_SNOOZE"
        const val ACTION_SNOOZE_SHORT = "io.github.leerumax.hassclock.svc.ALARM_SNOOZE_SHORT"
        const val ACTION_DISMISS = "io.github.leerumax.hassclock.svc.ALARM_DISMISS"
        const val ACTION_RINGING_CLOSED = "io.github.leerumax.hassclock.RINGING_CLOSED"
        const val ACTION_SPEAKER_LABEL_UPDATED = "io.github.leerumax.hassclock.SPEAKER_LABEL_UPDATED"
        const val EXTRA_SPEAKER_LABEL = "speaker_label"
    }
}
