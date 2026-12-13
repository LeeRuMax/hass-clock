package io.github.leerumax.hassclock.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.pow
import kotlin.math.roundToInt

enum class SpeakerType { PHONE, SPOTIFY_CONNECT, HA_SPEAKER }
enum class SoundSource { SYSTEM_ALARM, MUSIC_ASSISTANT, SPOTIFY }
enum class VoiceAnnounceMode { OFF, WEBHOOK, HA_TTS, HA_SATELLITE }
enum class ButtonPressAction { OFF, SNOOZE, SNOOZE_SHORT, DISMISS }
enum class AwayFallbackMode { PHONE_RINGTONE, MUSIC_PHONE_THEN_RINGTONE }

data class HaButtonConfig(
    val enabled: Boolean = false,
    val entityId: String = "",
    val friendlyName: String = "",
    val singleAction: ButtonPressAction = ButtonPressAction.SNOOZE,
    val doubleAction: ButtonPressAction = ButtonPressAction.SNOOZE_SHORT,
    val longAction: ButtonPressAction = ButtonPressAction.DISMISS,
    val controlTimers: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("entityId", entityId)
        put("friendlyName", friendlyName)
        put("singleAction", singleAction.name)
        put("doubleAction", doubleAction.name)
        put("longAction", longAction.name)
        put("controlTimers", controlTimers)
    }

    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) HaButtonConfig() else HaButtonConfig(
            enabled = o.optBoolean("enabled", false),
            entityId = o.optString("entityId", ""),
            friendlyName = o.optString("friendlyName", ""),
            singleAction = runCatching { ButtonPressAction.valueOf(o.optString("singleAction")) }.getOrDefault(ButtonPressAction.SNOOZE),
            doubleAction = runCatching { ButtonPressAction.valueOf(o.optString("doubleAction")) }.getOrDefault(ButtonPressAction.SNOOZE_SHORT),
            longAction = runCatching { ButtonPressAction.valueOf(o.optString("longAction")) }.getOrDefault(ButtonPressAction.DISMISS),
            controlTimers = o.optBoolean("controlTimers", true),
        )
    }
}

/** A single Home Assistant entity action triggered by an alarm or bedtime transition. */
data class HaEntityAction(
    val entityId: String,
    val friendlyName: String = entityId,
    val action: String = "turn_on",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("entityId", entityId)
        put("friendlyName", friendlyName)
        put("action", action)
    }

    companion object {
        fun fromJson(o: JSONObject) = HaEntityAction(
            entityId = o.optString("entityId"),
            friendlyName = o.optString("friendlyName", o.optString("entityId")),
            action = o.optString("action", "turn_on"),
        )
    }
}

data class Alarm(
    val id: String = UUID.randomUUID().toString(),
    val hour: Int = 7,
    val minute: Int = 0,
    val enabled: Boolean = true,
    /** ISO day numbers 1=Mon .. 7=Sun. Empty = one-shot next occurrence. */
    val repeatDays: Set<Int> = emptySet(),
    val label: String = "",
    val isBedtimeWakeAlarm: Boolean = false,

    // Sound, Music Assistant & direct Spotify
    val soundSource: SoundSource = SoundSource.SYSTEM_ALARM,
    val ringtoneUri: String = "",
    val ringtoneTitle: String = "",
    /** Media URI/URL (library://..., radiobrowser://..., spotify:playlist:..., apple_music://..., ytmusic://..., etc.). */
    val spotifyUri: String = "",
    val spotifyTitle: String = "",
    val spotifyMediaType: String = "playlist",
    val spotifyShuffle: Boolean = false,
    val musicRadioMode: Boolean = false,

    // Speaker routing (Phone, direct Spotify Connect device, or any Home Assistant speaker/group)
    val speakerType: SpeakerType = SpeakerType.PHONE,
    val spotifyDeviceId: String = "",
    val spotifyDeviceName: String = "",
    val haSpeakerEntityId: String = "",
    val haSpeakerName: String = "",
    val haSpeakerIsMusicAssistant: Boolean = false,
    val volumePercent: Int = 65,
    val fadeInSeconds: Int = 30,
    val vibrate: Boolean = true,

    // Snooze
    val snoozeEnabled: Boolean = true,
    val snoozeMinutes: Int = 10,
    val snoozeMaxCount: Int = 3,

    // Wake-up light (Home Assistant — generic rooms & lights)
    val wakeUpLightEnabled: Boolean = false,
    val wakeUpDurationMinutes: Int = 15,
    val wakeUpTargetBrightnessPct: Int = 100,
    val wakeUpWarmToCool: Boolean = true,
    val wakeUpStartKelvin: Int = 2200,
    val wakeUpEndKelvin: Int = 4000,
    val wakeUpAreaIds: List<String> = emptyList(),
    val wakeUpLightEntityIds: List<String> = emptyList(),
    val wakeUpOnlyOnLocalHa: Boolean = true,

    // Home Assistant routines on ring / dismiss
    val haActionsOnRing: List<HaEntityAction> = emptyList(),
    val haActionsOnDismiss: List<HaEntityAction> = emptyList(),

    // Skip next occurrence, HA auto-skip condition, NFC dismiss & physical HA button override
    val skipUntilEpochMs: Long = 0L,
    val skipConditionEntityId: String = "",
    val skipConditionEntityName: String = "",
    val skipConditionValue: String = "",
    val requireNfcTagId: String = "",
    val requireNfcTagName: String = "",
    val buttonEntityIdOverride: String = "",
    val buttonNameOverride: String = "",
    /** Per-alarm override for pre-alarm quiet notification minutes (-1 = inherit AppSettings.preAlarmMinutes). */
    val preAlarmMinutes: Int = -1,
) {
    fun formattedTime(): String = "%02d:%02d".format(hour, minute)

    fun speakerDisplayName(phoneLabel: String): String = when (speakerType) {
        SpeakerType.SPOTIFY_CONNECT -> spotifyDeviceName.ifBlank { "Spotify Connect" }
        SpeakerType.HA_SPEAKER -> haSpeakerName.ifBlank { haSpeakerEntityId.ifBlank { phoneLabel } }
        SpeakerType.PHONE -> phoneLabel
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("hour", hour)
        put("minute", minute)
        put("enabled", enabled)
        put("repeatDays", JSONArray(repeatDays.sorted()))
        put("label", label)
        put("isBedtimeWakeAlarm", isBedtimeWakeAlarm)
        put("soundSource", soundSource.name)
        put("ringtoneUri", ringtoneUri)
        put("ringtoneTitle", ringtoneTitle)
        put("spotifyUri", spotifyUri)
        put("spotifyTitle", spotifyTitle)
        put("spotifyMediaType", spotifyMediaType)
        put("spotifyShuffle", spotifyShuffle)
        put("musicRadioMode", musicRadioMode)
        put("speakerType", speakerType.name)
        put("spotifyDeviceId", spotifyDeviceId)
        put("spotifyDeviceName", spotifyDeviceName)
        put("haSpeakerEntityId", haSpeakerEntityId)
        put("haSpeakerName", haSpeakerName)
        put("haSpeakerIsMusicAssistant", haSpeakerIsMusicAssistant)
        put("volumePercent", volumePercent)
        put("fadeInSeconds", fadeInSeconds)
        put("vibrate", vibrate)
        put("snoozeEnabled", snoozeEnabled)
        put("snoozeMinutes", snoozeMinutes)
        put("snoozeMaxCount", snoozeMaxCount)
        put("wakeUpLightEnabled", wakeUpLightEnabled)
        put("wakeUpDurationMinutes", wakeUpDurationMinutes)
        put("wakeUpTargetBrightnessPct", wakeUpTargetBrightnessPct)
        put("wakeUpWarmToCool", wakeUpWarmToCool)
        put("wakeUpStartKelvin", wakeUpStartKelvin)
        put("wakeUpEndKelvin", wakeUpEndKelvin)
        put("wakeUpAreaIds", JSONArray(wakeUpAreaIds))
        put("wakeUpLightEntityIds", JSONArray(wakeUpLightEntityIds))
        put("wakeUpOnlyOnLocalHa", wakeUpOnlyOnLocalHa)
        put("haActionsOnRing", JSONArray().apply { haActionsOnRing.forEach { put(it.toJson()) } })
        put("haActionsOnDismiss", JSONArray().apply { haActionsOnDismiss.forEach { put(it.toJson()) } })
        put("skipUntilEpochMs", skipUntilEpochMs)
        put("skipConditionEntityId", skipConditionEntityId)
        put("skipConditionEntityName", skipConditionEntityName)
        put("skipConditionValue", skipConditionValue)
        put("requireNfcTagId", requireNfcTagId)
        put("requireNfcTagName", requireNfcTagName)
        put("buttonEntityIdOverride", buttonEntityIdOverride)
        put("buttonNameOverride", buttonNameOverride)
        put("preAlarmMinutes", preAlarmMinutes)
    }

    companion object {
        fun fromJson(o: JSONObject): Alarm {
            val days = mutableSetOf<Int>()
            val dArr = o.optJSONArray("repeatDays")
            if (dArr != null) {
                for (i in 0 until dArr.length()) days += dArr.optInt(i)
            }
            return Alarm(
                id = o.optString("id", UUID.randomUUID().toString()),
                hour = o.optInt("hour", 7).coerceIn(0, 23),
                minute = o.optInt("minute", 0).coerceIn(0, 59),
                enabled = o.optBoolean("enabled", true),
                repeatDays = days,
                label = o.optString("label", ""),
                isBedtimeWakeAlarm = o.optBoolean("isBedtimeWakeAlarm", false),
                soundSource = runCatching { SoundSource.valueOf(o.optString("soundSource")) }.getOrDefault(SoundSource.SYSTEM_ALARM),
                ringtoneUri = o.optString("ringtoneUri", ""),
                ringtoneTitle = o.optString("ringtoneTitle", ""),
                spotifyUri = o.optString("spotifyUri", ""),
                spotifyTitle = o.optString("spotifyTitle", ""),
                spotifyMediaType = o.optString("spotifyMediaType", "playlist"),
                spotifyShuffle = o.optBoolean("spotifyShuffle", false),
                musicRadioMode = o.optBoolean("musicRadioMode", false),
                speakerType = runCatching { SpeakerType.valueOf(o.optString("speakerType")) }.getOrDefault(SpeakerType.PHONE),
                spotifyDeviceId = o.optString("spotifyDeviceId", ""),
                spotifyDeviceName = o.optString("spotifyDeviceName", ""),
                haSpeakerEntityId = o.optString("haSpeakerEntityId", ""),
                haSpeakerName = o.optString("haSpeakerName", ""),
                haSpeakerIsMusicAssistant = o.optBoolean("haSpeakerIsMusicAssistant", false),
                volumePercent = o.optInt("volumePercent", 65).coerceIn(5, 100),
                fadeInSeconds = o.optInt("fadeInSeconds", 30).coerceIn(0, 120),
                vibrate = o.optBoolean("vibrate", true),
                snoozeEnabled = o.optBoolean("snoozeEnabled", true),
                snoozeMinutes = o.optInt("snoozeMinutes", 10).coerceIn(1, 60),
                snoozeMaxCount = o.optInt("snoozeMaxCount", 3).coerceIn(0, 10),
                wakeUpLightEnabled = o.optBoolean("wakeUpLightEnabled", false),
                wakeUpDurationMinutes = o.optInt("wakeUpDurationMinutes", 15).coerceIn(1, 60),
                wakeUpTargetBrightnessPct = o.optInt("wakeUpTargetBrightnessPct", 100).coerceIn(5, 100),
                wakeUpWarmToCool = o.optBoolean("wakeUpWarmToCool", true),
                wakeUpStartKelvin = o.optInt("wakeUpStartKelvin", 2200).coerceIn(1800, 6500),
                wakeUpEndKelvin = o.optInt("wakeUpEndKelvin", 4000).coerceIn(1800, 6500),
                wakeUpAreaIds = o.optJSONArray("wakeUpAreaIds").toStringList(),
                wakeUpLightEntityIds = o.optJSONArray("wakeUpLightEntityIds").toStringList(),
                wakeUpOnlyOnLocalHa = o.optBoolean("wakeUpOnlyOnLocalHa", true),
                haActionsOnRing = o.optJSONArray("haActionsOnRing").toActionList(),
                haActionsOnDismiss = o.optJSONArray("haActionsOnDismiss").toActionList(),
                skipUntilEpochMs = o.optLong("skipUntilEpochMs", 0L),
                skipConditionEntityId = o.optString("skipConditionEntityId", ""),
                skipConditionEntityName = o.optString("skipConditionEntityName", ""),
                skipConditionValue = o.optString("skipConditionValue", ""),
                requireNfcTagId = o.optString("requireNfcTagId", ""),
                requireNfcTagName = o.optString("requireNfcTagName", ""),
                buttonEntityIdOverride = o.optString("buttonEntityIdOverride", ""),
                buttonNameOverride = o.optString("buttonNameOverride", ""),
                preAlarmMinutes = o.optInt("preAlarmMinutes", -1).let { if (it < 0) -1 else it.coerceIn(0, 120) },
            )
        }
    }
}

data class SpotifyConfig(
    val clientId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtEpochMs: Long = 0L,
    val userDisplayName: String = "",
    val pendingVerifier: String = "",
    val pendingState: String = "",
) {
    val isConnected: Boolean get() = clientId.isNotBlank() && refreshToken.isNotBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        put("clientId", clientId)
        put("accessToken", accessToken)
        put("refreshToken", refreshToken)
        put("expiresAtEpochMs", expiresAtEpochMs)
        put("userDisplayName", userDisplayName)
        put("pendingVerifier", pendingVerifier)
        put("pendingState", pendingState)
    }

    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) SpotifyConfig() else SpotifyConfig(
            clientId = o.optString("clientId", ""),
            accessToken = o.optString("accessToken", ""),
            refreshToken = o.optString("refreshToken", ""),
            expiresAtEpochMs = o.optLong("expiresAtEpochMs", 0L),
            userDisplayName = o.optString("userDisplayName", ""),
            pendingVerifier = o.optString("pendingVerifier", ""),
            pendingState = o.optString("pendingState", ""),
        )
    }
}

data class SpotifyDevice(
    val id: String,
    val name: String,
    val type: String = "Speaker",
    val isActive: Boolean = false,
    val volumePercent: Int = 50,
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("type", type); put("isActive", isActive); put("volumePercent", volumePercent)
    }
    companion object {
        fun fromJson(o: JSONObject) = SpotifyDevice(
            o.optString("id"), o.optString("name"), o.optString("type", "Speaker"),
            o.optBoolean("isActive"), o.optInt("volumePercent", 50),
        )
    }
}

data class VoiceAnnounceConfig(
    val mode: VoiceAnnounceMode = VoiceAnnounceMode.OFF,
    val webhookUrl: String = "",
    val webhookFallbackUrl: String = "",
    val webhookHeaderName: String = "X-HassClock-Key",
    val webhookHeaderKey: String = "",
    val haTtsEntityId: String = "",
    val haSpeakerEntityId: String = "",
    val haRoomPresenceEntityId: String = "",
    val haSatelliteEntityId: String = "",
    val silencePhoneWhenSpoken: Boolean = true,
    val announceTimersByDefault: Boolean = true,
) {
    val isReady: Boolean
        get() = when (mode) {
            VoiceAnnounceMode.OFF -> false
            VoiceAnnounceMode.WEBHOOK -> webhookUrl.isNotBlank()
            VoiceAnnounceMode.HA_TTS -> haTtsEntityId.isNotBlank() && (haSpeakerEntityId.isNotBlank() || haRoomPresenceEntityId.isNotBlank())
            VoiceAnnounceMode.HA_SATELLITE -> haSatelliteEntityId.isNotBlank()
        }

    fun candidateWebhookUrls(): List<String> = listOf(webhookUrl, webhookFallbackUrl)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode.name)
        put("webhookUrl", webhookUrl)
        put("webhookFallbackUrl", webhookFallbackUrl)
        put("webhookHeaderName", webhookHeaderName)
        put("webhookHeaderKey", webhookHeaderKey)
        put("haTtsEntityId", haTtsEntityId)
        put("haSpeakerEntityId", haSpeakerEntityId)
        put("haRoomPresenceEntityId", haRoomPresenceEntityId)
        put("haSatelliteEntityId", haSatelliteEntityId)
        put("silencePhoneWhenSpoken", silencePhoneWhenSpoken)
        put("announceTimersByDefault", announceTimersByDefault)
    }

    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) VoiceAnnounceConfig() else VoiceAnnounceConfig(
            mode = runCatching { VoiceAnnounceMode.valueOf(o.optString("mode")) }.getOrDefault(VoiceAnnounceMode.OFF),
            webhookUrl = o.optString("webhookUrl", ""),
            webhookFallbackUrl = o.optString("webhookFallbackUrl", ""),
            webhookHeaderName = o.optString("webhookHeaderName", "X-HassClock-Key"),
            webhookHeaderKey = o.optString("webhookHeaderKey", ""),
            haTtsEntityId = o.optString("haTtsEntityId", ""),
            haSpeakerEntityId = o.optString("haSpeakerEntityId", ""),
            haRoomPresenceEntityId = o.optString("haRoomPresenceEntityId", ""),
            haSatelliteEntityId = o.optString("haSatelliteEntityId", ""),
            silencePhoneWhenSpoken = o.optBoolean("silencePhoneWhenSpoken", true),
            announceTimersByDefault = o.optBoolean("announceTimersByDefault", true),
        )
    }
}

/** Samsung-style Bedtime + Night Mode (Android ZenDeviceEffects + Samsung Routines bridge + HA routines). */
data class BedtimeConfig(
    val enabled: Boolean = false,
    val bedtimeHour: Int = 23,
    val bedtimeMinute: Int = 0,
    val wakeHour: Int = 7,
    val wakeMinute: Int = 0,
    val activeDays: Set<Int> = setOf(1, 2, 3, 4, 5, 6, 7),
    val wakeAlarmEnabled: Boolean = true,
    val wakeAlarmId: String = "bedtime_wake_alarm",

    val enableDnd: Boolean = true,
    val enableGrayscale: Boolean = true,
    val enableDarkMode: Boolean = true,
    val enableDimWallpaper: Boolean = true,
    val suppressAmbientDisplay: Boolean = true,

    val samsungRoutineBridge: Boolean = true,

    val haBedtimeActions: List<HaEntityAction> = emptyList(),
    val haWakeActions: List<HaEntityAction> = emptyList(),

    val sleepSoundTitle: String = "",
    val sleepSoundUri: String = "",
    val sleepSoundMediaType: String = "playlist",
    val sleepSoundSpeakerType: SpeakerType = SpeakerType.PHONE,
    val sleepSoundSpotifyDeviceId: String = "",
    val sleepSoundSpeakerEntityId: String = "",
    val sleepSoundSpeakerName: String = "",
    val sleepSoundSpeakerIsMa: Boolean = false,
    val sleepTimerMinutes: Int = 30,

    val sleepModeActiveNow: Boolean = false,
) {
    fun sleepDurationMinutes(): Int {
        val bed = bedtimeHour * 60 + bedtimeMinute
        val wake = wakeHour * 60 + wakeMinute
        val diff = wake - bed
        return if (diff > 0) diff else diff + 24 * 60
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("bedtimeHour", bedtimeHour)
        put("bedtimeMinute", bedtimeMinute)
        put("wakeHour", wakeHour)
        put("wakeMinute", wakeMinute)
        put("activeDays", JSONArray(activeDays.sorted()))
        put("wakeAlarmEnabled", wakeAlarmEnabled)
        put("wakeAlarmId", wakeAlarmId)
        put("enableDnd", enableDnd)
        put("enableGrayscale", enableGrayscale)
        put("enableDarkMode", enableDarkMode)
        put("enableDimWallpaper", enableDimWallpaper)
        put("suppressAmbientDisplay", suppressAmbientDisplay)
        put("samsungRoutineBridge", samsungRoutineBridge)
        put("haBedtimeActions", JSONArray().apply { haBedtimeActions.forEach { put(it.toJson()) } })
        put("haWakeActions", JSONArray().apply { haWakeActions.forEach { put(it.toJson()) } })
        put("sleepSoundTitle", sleepSoundTitle)
        put("sleepSoundUri", sleepSoundUri)
        put("sleepSoundMediaType", sleepSoundMediaType)
        put("sleepSoundSpeakerType", sleepSoundSpeakerType.name)
        put("sleepSoundSpotifyDeviceId", sleepSoundSpotifyDeviceId)
        put("sleepSoundSpeakerEntityId", sleepSoundSpeakerEntityId)
        put("sleepSoundSpeakerName", sleepSoundSpeakerName)
        put("sleepSoundSpeakerIsMa", sleepSoundSpeakerIsMa)
        put("sleepTimerMinutes", sleepTimerMinutes)
        put("sleepModeActiveNow", sleepModeActiveNow)
    }

    companion object {
        fun fromJson(o: JSONObject?): BedtimeConfig {
            if (o == null) return BedtimeConfig()
            val days = mutableSetOf<Int>()
            val dArr = o.optJSONArray("activeDays")
            if (dArr != null) {
                for (i in 0 until dArr.length()) days += dArr.optInt(i)
            } else {
                days.addAll(1..7)
            }
            return BedtimeConfig(
                enabled = o.optBoolean("enabled", false),
                bedtimeHour = o.optInt("bedtimeHour", 23).coerceIn(0, 23),
                bedtimeMinute = o.optInt("bedtimeMinute", 0).coerceIn(0, 59),
                wakeHour = o.optInt("wakeHour", 7).coerceIn(0, 23),
                wakeMinute = o.optInt("wakeMinute", 0).coerceIn(0, 59),
                activeDays = days,
                wakeAlarmEnabled = o.optBoolean("wakeAlarmEnabled", true),
                wakeAlarmId = o.optString("wakeAlarmId", "bedtime_wake_alarm"),
                enableDnd = o.optBoolean("enableDnd", true),
                enableGrayscale = o.optBoolean("enableGrayscale", true),
                enableDarkMode = o.optBoolean("enableDarkMode", true),
                enableDimWallpaper = o.optBoolean("enableDimWallpaper", true),
                suppressAmbientDisplay = o.optBoolean("suppressAmbientDisplay", true),
                samsungRoutineBridge = o.optBoolean("samsungRoutineBridge", true),
                haBedtimeActions = o.optJSONArray("haBedtimeActions").toActionList(),
                haWakeActions = o.optJSONArray("haWakeActions").toActionList(),
                sleepSoundTitle = o.optString("sleepSoundTitle", ""),
                sleepSoundUri = o.optString("sleepSoundUri", ""),
                sleepSoundMediaType = o.optString("sleepSoundMediaType", "playlist"),
                sleepSoundSpeakerType = runCatching { SpeakerType.valueOf(o.optString("sleepSoundSpeakerType")) }.getOrDefault(SpeakerType.PHONE),
                sleepSoundSpotifyDeviceId = o.optString("sleepSoundSpotifyDeviceId", ""),
                sleepSoundSpeakerEntityId = o.optString("sleepSoundSpeakerEntityId", ""),
                sleepSoundSpeakerName = o.optString("sleepSoundSpeakerName", ""),
                sleepSoundSpeakerIsMa = o.optBoolean("sleepSoundSpeakerIsMa", false),
                sleepTimerMinutes = o.optInt("sleepTimerMinutes", 30).coerceIn(5, 180),
                sleepModeActiveNow = o.optBoolean("sleepModeActiveNow", false),
            )
        }
    }
}

data class HaConfig(
    val localUrl: String = "",
    val fallbackLocalUrl: String = "",
    val externalUrl: String = "",
    val token: String = "",
    val lastKnownWorkingUrl: String = "",
    val lastSyncEpochMs: Long = 0L,
    val haVersion: String = "",
) {
    val isConfigured: Boolean get() = (localUrl.isNotBlank() || externalUrl.isNotBlank()) && token.isNotBlank()

    fun isExternalUrl(url: String): Boolean {
        val ext = externalUrl.trim().trimEnd('/')
        return ext.isNotEmpty() && url.trim().trimEnd('/').equals(ext, ignoreCase = true)
    }

    fun localUrls(): List<String> = listOf(localUrl, fallbackLocalUrl)
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }
        .distinct()

    fun candidateUrls(allowExternal: Boolean = true): List<String> {
        val locals = localUrls()
        val ext = if (allowExternal) externalUrl.trim().trimEnd('/') else ""
        val ordered = mutableListOf<String>()
        val last = lastKnownWorkingUrl.trim().trimEnd('/')
        if (last.isNotEmpty() && (allowExternal || !isExternalUrl(last))) {
            ordered += last
        }
        ordered.addAll(locals)
        if (ext.isNotEmpty()) ordered += ext
        return ordered.distinct()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("localUrl", localUrl)
        put("fallbackLocalUrl", fallbackLocalUrl)
        put("externalUrl", externalUrl)
        put("token", token)
        put("lastKnownWorkingUrl", lastKnownWorkingUrl)
        put("lastSyncEpochMs", lastSyncEpochMs)
        put("haVersion", haVersion)
    }

    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) HaConfig() else HaConfig(
            localUrl = o.optString("localUrl", ""),
            fallbackLocalUrl = o.optString("fallbackLocalUrl", ""),
            externalUrl = o.optString("externalUrl", ""),
            token = o.optString("token", ""),
            lastKnownWorkingUrl = o.optString("lastKnownWorkingUrl", ""),
            lastSyncEpochMs = o.optLong("lastSyncEpochMs", 0L),
            haVersion = o.optString("haVersion", ""),
        )
    }
}

data class HaLight(
    val entityId: String,
    val name: String,
    val areaId: String = "",
    val areaName: String = "",
    val supportsColor: Boolean = false,
    val supportsColorTemp: Boolean = false,
    val minColorTempKelvin: Int = 2000,
    val maxColorTempKelvin: Int = 6500,
    val capabilitiesSynced: Boolean = false,
) {
    fun toJson() = JSONObject().apply {
        put("entityId", entityId)
        put("name", name)
        put("areaId", areaId)
        put("areaName", areaName)
        put("supportsColor", supportsColor)
        put("supportsColorTemp", supportsColorTemp)
        put("minColorTempKelvin", minColorTempKelvin)
        put("maxColorTempKelvin", maxColorTempKelvin)
        put("capabilitiesSynced", capabilitiesSynced)
    }
    companion object {
        fun fromJson(o: JSONObject) = HaLight(
            entityId = o.optString("entityId"),
            name = o.optString("name"),
            areaId = o.optString("areaId"),
            areaName = o.optString("areaName"),
            supportsColor = o.optBoolean("supportsColor", false),
            supportsColorTemp = o.optBoolean("supportsColorTemp", false),
            minColorTempKelvin = o.optInt("minColorTempKelvin", 2000).coerceIn(1000, 10000),
            maxColorTempKelvin = o.optInt("maxColorTempKelvin", 6500).coerceIn(1000, 10000),
            capabilitiesSynced = o.optBoolean("capabilitiesSynced", false),
        )
    }
}

data class HaArea(
    val areaId: String,
    val name: String,
    val lights: List<HaLight> = emptyList(),
) {
    fun toJson() = JSONObject().apply {
        put("areaId", areaId); put("name", name)
        put("lights", JSONArray().apply { lights.forEach { put(it.toJson()) } })
    }
    companion object {
        fun fromJson(o: JSONObject): HaArea {
            val l = mutableListOf<HaLight>()
            val a = o.optJSONArray("lights")
            if (a != null) for (i in 0 until a.length()) l += HaLight.fromJson(a.getJSONObject(i))
            return HaArea(o.optString("areaId"), o.optString("name"), l)
        }
    }
}

data class HaSpeaker(
    val entityId: String,
    val name: String,
    val state: String = "",
    val isMusicAssistant: Boolean = false,
    val isGroup: Boolean = false,
    val areaName: String = "",
    val deviceClass: String = "",
) {
    fun toJson() = JSONObject().apply {
        put("entityId", entityId); put("name", name); put("state", state)
        put("isMusicAssistant", isMusicAssistant); put("isGroup", isGroup)
        put("areaName", areaName); put("deviceClass", deviceClass)
    }
    companion object {
        fun fromJson(o: JSONObject) = HaSpeaker(
            o.optString("entityId"), o.optString("name"), o.optString("state"),
            o.optBoolean("isMusicAssistant"), o.optBoolean("isGroup"),
            o.optString("areaName", ""), o.optString("deviceClass", ""),
        )
    }
}

data class HaRoutineTarget(
    val entityId: String,
    val name: String,
    val domain: String,
) {
    fun toJson() = JSONObject().apply {
        put("entityId", entityId); put("name", name); put("domain", domain)
    }
    companion object {
        fun fromJson(o: JSONObject) = HaRoutineTarget(
            o.optString("entityId"), o.optString("name"), o.optString("domain")
        )
    }
}

data class MediaCatalogItem(
    val title: String,
    val subtitle: String = "",
    val uri: String,
    val mediaType: String = "playlist",
    val source: String = "",
) {
    fun toJson() = JSONObject().apply {
        put("title", title); put("subtitle", subtitle); put("uri", uri); put("mediaType", mediaType); put("source", source)
    }
    companion object {
        fun fromJson(o: JSONObject) = MediaCatalogItem(
            o.optString("title"), o.optString("subtitle"), o.optString("uri"),
            o.optString("mediaType", "playlist"), o.optString("source", ""),
        )
    }
}

data class HaCache(
    val areas: List<HaArea> = emptyList(),
    val ungroupedLights: List<HaLight> = emptyList(),
    val speakers: List<HaSpeaker> = emptyList(),
    val routineTargets: List<HaRoutineTarget> = emptyList(),
    val ttsEntities: List<HaRoutineTarget> = emptyList(),
    val assistSatellites: List<HaRoutineTarget> = emptyList(),
    val roomPresenceSensors: List<HaRoutineTarget> = emptyList(),
    val persons: List<HaRoutineTarget> = emptyList(),
    val buttonEntities: List<HaRoutineTarget> = emptyList(),
    val conditionEntities: List<HaRoutineTarget> = emptyList(),
    val dateTimeEntities: List<HaRoutineTarget> = emptyList(),
    val musicAssistantEntryId: String = "",
    val cachedPlaylists: List<MediaCatalogItem> = emptyList(),
    val cachedMaPlaylists: List<MediaCatalogItem> = emptyList(),
    val cachedMaRadio: List<MediaCatalogItem> = emptyList(),
    val spotifyDevices: List<SpotifyDevice> = emptyList(),
) {
    fun allLights(): List<HaLight> = areas.flatMap { it.lights } + ungroupedLights

    fun resolveLights(areaIds: List<String>, lightEntityIds: List<String>): List<String> =
        resolveLightObjects(areaIds, lightEntityIds).map { it.entityId }

    fun resolveLightObjects(areaIds: List<String>, lightEntityIds: List<String>): List<HaLight> {
        val byId = allLights().associateBy { it.entityId }
        val out = LinkedHashMap<String, HaLight>()
        lightEntityIds.filter { it.startsWith("light.") }.forEach { eid ->
            out[eid] = byId[eid] ?: HaLight(eid, eid)
        }
        if (areaIds.isNotEmpty()) {
            val set = areaIds.toSet()
            areas.filter { it.areaId in set }.forEach { area ->
                area.lights.forEach { light -> out[light.entityId] = light }
            }
        }
        return out.values.toList()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("areas", JSONArray().apply { areas.forEach { put(it.toJson()) } })
        put("ungroupedLights", JSONArray().apply { ungroupedLights.forEach { put(it.toJson()) } })
        put("speakers", JSONArray().apply { speakers.forEach { put(it.toJson()) } })
        put("routineTargets", JSONArray().apply { routineTargets.forEach { put(it.toJson()) } })
        put("ttsEntities", JSONArray().apply { ttsEntities.forEach { put(it.toJson()) } })
        put("assistSatellites", JSONArray().apply { assistSatellites.forEach { put(it.toJson()) } })
        put("roomPresenceSensors", JSONArray().apply { roomPresenceSensors.forEach { put(it.toJson()) } })
        put("persons", JSONArray().apply { persons.forEach { put(it.toJson()) } })
        put("buttonEntities", JSONArray().apply { buttonEntities.forEach { put(it.toJson()) } })
        put("conditionEntities", JSONArray().apply { conditionEntities.forEach { put(it.toJson()) } })
        put("dateTimeEntities", JSONArray().apply { dateTimeEntities.forEach { put(it.toJson()) } })
        put("musicAssistantEntryId", musicAssistantEntryId)
        put("cachedPlaylists", JSONArray().apply { cachedPlaylists.forEach { put(it.toJson()) } })
        put("cachedMaPlaylists", JSONArray().apply { cachedMaPlaylists.forEach { put(it.toJson()) } })
        put("cachedMaRadio", JSONArray().apply { cachedMaRadio.forEach { put(it.toJson()) } })
        put("spotifyDevices", JSONArray().apply { spotifyDevices.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject?): HaCache {
            if (o == null) return HaCache()
            fun <T> parse(arr: JSONArray?, fn: (JSONObject) -> T): List<T> {
                val res = mutableListOf<T>()
                if (arr != null) for (i in 0 until arr.length()) res += fn(arr.getJSONObject(i))
                return res
            }
            return HaCache(
                areas = parse(o.optJSONArray("areas"), HaArea::fromJson),
                ungroupedLights = parse(o.optJSONArray("ungroupedLights"), HaLight::fromJson),
                speakers = parse(o.optJSONArray("speakers"), HaSpeaker::fromJson),
                routineTargets = parse(o.optJSONArray("routineTargets"), HaRoutineTarget::fromJson),
                ttsEntities = parse(o.optJSONArray("ttsEntities"), HaRoutineTarget::fromJson),
                assistSatellites = parse(o.optJSONArray("assistSatellites"), HaRoutineTarget::fromJson),
                roomPresenceSensors = parse(o.optJSONArray("roomPresenceSensors"), HaRoutineTarget::fromJson),
                persons = parse(o.optJSONArray("persons"), HaRoutineTarget::fromJson),
                buttonEntities = parse(o.optJSONArray("buttonEntities"), HaRoutineTarget::fromJson),
                conditionEntities = parse(o.optJSONArray("conditionEntities"), HaRoutineTarget::fromJson),
                dateTimeEntities = parse(o.optJSONArray("dateTimeEntities"), HaRoutineTarget::fromJson),
                musicAssistantEntryId = o.optString("musicAssistantEntryId", ""),
                cachedPlaylists = parse(o.optJSONArray("cachedPlaylists"), MediaCatalogItem::fromJson),
                cachedMaPlaylists = parse(o.optJSONArray("cachedMaPlaylists"), MediaCatalogItem::fromJson),
                cachedMaRadio = parse(o.optJSONArray("cachedMaRadio"), MediaCatalogItem::fromJson),
                spotifyDevices = parse(o.optJSONArray("spotifyDevices"), SpotifyDevice::fromJson),
            )
        }
    }
}

data class WorldCity(
    val zoneId: String,
    val cityName: String,
    val country: String = "",
) {
    fun toJson() = JSONObject().apply {
        put("zoneId", zoneId); put("cityName", cityName); put("country", country)
    }
    companion object {
        fun fromJson(o: JSONObject) = WorldCity(
            o.optString("zoneId"), o.optString("cityName"), o.optString("country")
        )
    }
}

data class TimerItem(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val totalMs: Long,
    val remainingMs: Long = totalMs,
    val running: Boolean = false,
    val endEpochMs: Long = 0L,
    val ringing: Boolean = false,
    val announceViaVoice: Boolean = true,
    val voiceAnnounced: Boolean = false,
) {
    fun currentRemainingMs(nowMs: Long = System.currentTimeMillis()): Long {
        if (!running) return remainingMs.coerceAtLeast(0L)
        return (endEpochMs - nowMs).coerceAtLeast(0L)
    }

    fun toJson() = JSONObject().apply {
        put("id", id); put("label", label); put("totalMs", totalMs)
        put("remainingMs", remainingMs); put("running", running)
        put("endEpochMs", endEpochMs); put("ringing", ringing)
        put("announceViaVoice", announceViaVoice); put("voiceAnnounced", voiceAnnounced)
    }

    companion object {
        fun fromJson(o: JSONObject) = TimerItem(
            id = o.optString("id", UUID.randomUUID().toString()),
            label = o.optString("label", ""),
            totalMs = o.optLong("totalMs", 60_000L),
            remainingMs = o.optLong("remainingMs", 60_000L),
            running = o.optBoolean("running", false),
            endEpochMs = o.optLong("endEpochMs", 0L),
            ringing = o.optBoolean("ringing", false),
            announceViaVoice = o.optBoolean("announceViaVoice", true),
            voiceAnnounced = o.optBoolean("voiceAnnounced", false),
        )
    }
}

data class AppSettings(
    val showSecondsOnWorldClock: Boolean = false,
    val autoSilenceMinutes: Int = 10,
    val volumeButtonAction: String = "snooze",
    val preAlarmMinutes: Int = 30,
    val personEntityId: String = "",
    val homeOnlyExternalSpeakers: Boolean = true,
    val awayFallbackMode: AwayFallbackMode = AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE,
    val awayFallbackSpotifyUri: String = "",
    val awayFallbackSpotifyTitle: String = "",
    val nextAlarmSyncEntityId: String = "",
    val nextAlarmWebhookUrl: String = "",
    val turnOffDndOnAlarm: Boolean = true,
    val appLanguage: String = "",
    val buttonConfig: HaButtonConfig = HaButtonConfig(),
    /** Alarms tab: one line per alarm instead of the full card. */
    val compactAlarmList: Boolean = false,
) {
    fun toJson() = JSONObject().apply {
        put("showSecondsOnWorldClock", showSecondsOnWorldClock)
        put("autoSilenceMinutes", autoSilenceMinutes)
        put("volumeButtonAction", volumeButtonAction)
        put("preAlarmMinutes", preAlarmMinutes)
        put("personEntityId", personEntityId)
        put("homeOnlyExternalSpeakers", homeOnlyExternalSpeakers)
        put("awayFallbackMode", awayFallbackMode.name)
        put("awayFallbackSpotifyUri", awayFallbackSpotifyUri)
        put("awayFallbackSpotifyTitle", awayFallbackSpotifyTitle)
        put("nextAlarmSyncEntityId", nextAlarmSyncEntityId)
        put("nextAlarmWebhookUrl", nextAlarmWebhookUrl)
        put("turnOffDndOnAlarm", turnOffDndOnAlarm)
        put("appLanguage", appLanguage)
        put("buttonConfig", buttonConfig.toJson())
        put("compactAlarmList", compactAlarmList)
    }
    companion object {
        fun fromJson(o: JSONObject?) = if (o == null) AppSettings() else AppSettings(
            showSecondsOnWorldClock = o.optBoolean("showSecondsOnWorldClock", false),
            autoSilenceMinutes = o.optInt("autoSilenceMinutes", 10),
            volumeButtonAction = o.optString("volumeButtonAction", "snooze"),
            preAlarmMinutes = o.optInt("preAlarmMinutes", 30).coerceIn(0, 120),
            personEntityId = o.optString("personEntityId", ""),
            homeOnlyExternalSpeakers = o.optBoolean("homeOnlyExternalSpeakers", true),
            awayFallbackMode = runCatching { AwayFallbackMode.valueOf(o.optString("awayFallbackMode")) }.getOrDefault(AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE),
            awayFallbackSpotifyUri = o.optString("awayFallbackSpotifyUri", ""),
            awayFallbackSpotifyTitle = o.optString("awayFallbackSpotifyTitle", ""),
            nextAlarmSyncEntityId = o.optString("nextAlarmSyncEntityId", ""),
            nextAlarmWebhookUrl = o.optString("nextAlarmWebhookUrl", ""),
            turnOffDndOnAlarm = o.optBoolean("turnOffDndOnAlarm", true),
            appLanguage = o.optString("appLanguage", ""),
            buttonConfig = HaButtonConfig.fromJson(o.optJSONObject("buttonConfig")),
            compactAlarmList = o.optBoolean("compactAlarmList", false),
        )
    }
}

object ClockMath {
    fun sunriseBrightnessPct(progress: Float, targetPct: Int, minPct: Int = 1): Int {
        val p = progress.coerceIn(0f, 1f).toDouble()
        val tgt = targetPct.coerceIn(minPct, 100)
        val curved = p.pow(1.85)
        return (minPct + (tgt - minPct) * curved).roundToInt().coerceIn(minPct, tgt)
    }

    fun sunriseKelvin(progress: Float, startK: Int = 2200, endK: Int = 4000): Int {
        val p = progress.coerceIn(0f, 1f)
        return (startK + (endK - startK) * p).roundToInt()
    }

    fun clampKelvin(kelvin: Int, minK: Int, maxK: Int): Int {
        val lo = minOf(minK, maxK).coerceAtLeast(1000)
        val hi = maxOf(minK, maxK).coerceAtMost(10000)
        return kelvin.coerceIn(lo, hi)
    }

    /**
     * Fixed 5-stop sunrise RGB color progression for color-capable lights:
     *   0% -> #ff0000 (255, 0, 0)
     *  25% -> #ff4d00 (255, 77, 0)
     *  50% -> #ff6700 (255, 103, 0)
     *  75% -> #ff8100 (255, 129, 0)
     * 100% -> #ffa700 (255, 167, 0)
     */
    val SUNRISE_RGB_STOPS: List<Triple<Int, Int, Int>> = listOf(
        Triple(255, 0, 0),
        Triple(255, 77, 0),
        Triple(255, 103, 0),
        Triple(255, 129, 0),
        Triple(255, 167, 0),
    )

    fun sunriseRgb(progress: Float): Triple<Int, Int, Int> {
        val p = progress.coerceIn(0f, 1f)
        val scaled = p * (SUNRISE_RGB_STOPS.size - 1)
        val idx = scaled.toInt().coerceIn(0, SUNRISE_RGB_STOPS.size - 2)
        val frac = scaled - idx
        val a = SUNRISE_RGB_STOPS[idx]
        val b = SUNRISE_RGB_STOPS[idx + 1]
        return Triple(
            (a.first + (b.first - a.first) * frac).roundToInt().coerceIn(0, 255),
            (a.second + (b.second - a.second) * frac).roundToInt().coerceIn(0, 255),
            (a.third + (b.third - a.third) * frac).roundToInt().coerceIn(0, 255),
        )
    }

    fun normalizeSpotifyUri(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val webRegex = Regex("""https?://open\.spotify\.com/(?:intl-[a-z]{2}/)?(track|album|playlist|artist|episode|show)/([A-Za-z0-9]+)""")
        webRegex.find(s)?.let { m ->
            return "spotify:${m.groupValues[1]}:${m.groupValues[2]}"
        }
        return s
    }

    /**
     * Converts any Spotify web URL, Music Assistant Spotify URI (`spotify://playlist/...` or
     * `spotify--instance://playlist/...`), or canonical `spotify:playlist:...` URI into a
     * canonical Spotify app / Web API URI (`spotify:type:id`). Returns `""` for non-Spotify URIs.
     */
    fun toSpotifyAppUri(raw: String): String {
        val norm = normalizeSpotifyUri(raw)
        if (norm.isEmpty()) return ""
        val maSpotifyRegex = Regex("""^spotify(?:--[A-Za-z0-9_-]+)?://(track|album|playlist|artist|episode|show)/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
        maSpotifyRegex.find(norm)?.let { m ->
            return "spotify:${m.groupValues[1].lowercase()}:${m.groupValues[2]}"
        }
        val canonicalRegex = Regex("""^spotify:(track|album|playlist|artist|episode|show):([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
        canonicalRegex.find(norm)?.let { m ->
            return "spotify:${m.groupValues[1].lowercase()}:${m.groupValues[2]}"
        }
        return ""
    }

    fun isSpotifyUri(raw: String): Boolean = toSpotifyAppUri(raw).isNotBlank()

    fun toMusicAssistantMediaId(raw: String): String {
        val norm = normalizeSpotifyUri(raw)
        val appUri = toSpotifyAppUri(norm)
        if (appUri.isNotEmpty() && !norm.contains("://")) {
            val parts = appUri.split(":")
            if (parts.size >= 3) return "spotify://${parts[1]}/${parts[2]}"
        }
        return norm
    }

    private val VALID_MA_TYPES = setOf("artist", "album", "audiobook", "folder", "playlist", "podcast", "track", "radio")

    fun inferMusicAssistantMediaType(uri: String, fallback: String = "playlist"): String {
        val clean = uri.trim().lowercase()
        val fb = fallback.lowercase().takeIf { it in VALID_MA_TYPES } ?: "playlist"
        if (clean.isEmpty()) return fb
        val schemePath = Regex("""^[a-z0-9_+-]+://(artist|album|audiobook|folder|playlist|podcast|track|radio)/""")
        schemePath.find(clean)?.let { return it.groupValues[1] }
        if (clean.startsWith("spotify:")) {
            val parts = clean.split(":")
            if (parts.size >= 2) {
                val mapped = when (parts[1]) {
                    "episode", "show" -> "podcast"
                    else -> parts[1]
                }
                if (mapped in VALID_MA_TYPES) return mapped
            }
        }
        if (clean.startsWith("radiobrowser://") || clean.startsWith("tunein://")) return "radio"
        return fb
    }
}

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return List(length()) { optString(it) }.filter { it.isNotEmpty() }
}

private fun JSONArray?.toActionList(): List<HaEntityAction> {
    if (this == null) return emptyList()
    return List(length()) { HaEntityAction.fromJson(getJSONObject(it)) }
}
