package io.github.leerumax.hassclock.data

import android.content.Context
import android.content.SharedPreferences
import io.github.leerumax.hassclock.BuildConfig
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.model.*
import io.github.leerumax.hassclock.util.LocaleHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class ClockState(
    val alarms: List<Alarm> = emptyList(),
    val bedtime: BedtimeConfig = BedtimeConfig(),
    val haConfig: HaConfig = HaConfig(),
    val spotifyConfig: SpotifyConfig = SpotifyConfig(),
    val voiceConfig: VoiceAnnounceConfig = VoiceAnnounceConfig(),
    val haCache: HaCache = HaCache(),
    val worldCities: List<WorldCity> = emptyList(),
    val timers: List<TimerItem> = emptyList(),
    val settings: AppSettings = AppSettings(),
)

/**
 * Thread-safe local JSON persistence backed by SharedPreferences.
 * If build-time private test defaults are provided via BuildConfig (empty in public builds),
 * empty settings are seeded automatically on first launch so testing requires zero manual typing.
 */
class ClockStore private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadInitial())
    val state: StateFlow<ClockState> = _state.asStateFlow()

    val current: ClockState get() = _state.value

    private fun defaultWakeLabel(): String =
        runCatching { LocaleHelper.localizedContext(appContext).getString(R.string.default_wake_label) }
            .getOrDefault("Wake up")

    private fun loadInitial(): ClockState {
        val defaultWakeLabel = defaultWakeLabel()
        val alarms = parseList(prefs.getString(KEY_ALARMS, null), Alarm::fromJson).ifEmpty {
            listOf(
                Alarm(
                    id = "bedtime_wake_alarm",
                    hour = 7,
                    minute = 0,
                    enabled = false,
                    repeatDays = setOf(1, 2, 3, 4, 5),
                    label = defaultWakeLabel,
                    isBedtimeWakeAlarm = true,
                    wakeUpLightEnabled = true,
                    wakeUpDurationMinutes = 15,
                ),
            )
        }
        val bedtime = BedtimeConfig.fromJson(parseObj(prefs.getString(KEY_BEDTIME, null)))

        // Seed optional out-of-repo BuildConfig test defaults when fields are still blank
        val rawHa = HaConfig.fromJson(parseObj(prefs.getString(KEY_HA_CONFIG, null)))
        val haConfig = rawHa.copy(
            localUrl = rawHa.localUrl.ifBlank { BuildConfig.DEFAULT_HA_URL },
            fallbackLocalUrl = rawHa.fallbackLocalUrl.ifBlank { BuildConfig.DEFAULT_HA_FALLBACK_URL },
            externalUrl = rawHa.externalUrl.ifBlank { BuildConfig.DEFAULT_HA_EXTERNAL_URL },
            token = rawHa.token.ifBlank { BuildConfig.DEFAULT_HA_TOKEN },
        )

        val rawSpotify = SpotifyConfig.fromJson(parseObj(prefs.getString(KEY_SPOTIFY_CONFIG, null)))
        val spotifyConfig = if (rawSpotify.clientId.isBlank() && BuildConfig.DEFAULT_SPOTIFY_CLIENT_ID.isNotBlank()) {
            rawSpotify.copy(clientId = BuildConfig.DEFAULT_SPOTIFY_CLIENT_ID)
        } else rawSpotify

        val rawVoice = VoiceAnnounceConfig.fromJson(parseObj(prefs.getString(KEY_VOICE_CONFIG, null)))
        val voiceConfig = if (rawVoice.mode == VoiceAnnounceMode.OFF && rawVoice.webhookUrl.isBlank() && BuildConfig.DEFAULT_VOICE_WEBHOOK_URL.isNotBlank()) {
            rawVoice.copy(
                mode = VoiceAnnounceMode.WEBHOOK,
                webhookUrl = BuildConfig.DEFAULT_VOICE_WEBHOOK_URL,
                webhookFallbackUrl = BuildConfig.DEFAULT_VOICE_WEBHOOK_FALLBACK_URL,
                webhookHeaderName = BuildConfig.DEFAULT_VOICE_WEBHOOK_HEADER.ifBlank { "X-HassClock-Key" },
                webhookHeaderKey = BuildConfig.DEFAULT_VOICE_WEBHOOK_KEY,
                silencePhoneWhenSpoken = true,
                announceTimersByDefault = true,
            )
        } else rawVoice

        val haCache = HaCache.fromJson(parseObj(prefs.getString(KEY_HA_CACHE, null)))
        val worldCities = parseList(prefs.getString(KEY_WORLD_CITIES, null), WorldCity::fromJson)
        val timers = parseList(prefs.getString(KEY_TIMERS, null), TimerItem::fromJson).ifEmpty {
            listOf(
                TimerItem(id = "preset_10s", label = "10 s", totalMs = 10_000L, announceViaVoice = voiceConfig.announceTimersByDefault),
                TimerItem(id = "preset_2m", label = "2 min", totalMs = 120_000L, announceViaVoice = voiceConfig.announceTimersByDefault),
                TimerItem(id = "preset_5m", label = "5 min", totalMs = 300_000L, announceViaVoice = voiceConfig.announceTimersByDefault),
                TimerItem(id = "preset_10m", label = "10 min", totalMs = 600_000L, announceViaVoice = voiceConfig.announceTimersByDefault),
            )
        }
        val settings = AppSettings.fromJson(parseObj(prefs.getString(KEY_SETTINGS, null)))

        // Persist seeded defaults once so background services immediately see them too
        val ed = prefs.edit()
        if (haConfig != rawHa) ed.putString(KEY_HA_CONFIG, haConfig.toJson().toString())
        if (spotifyConfig != rawSpotify) ed.putString(KEY_SPOTIFY_CONFIG, spotifyConfig.toJson().toString())
        if (voiceConfig != rawVoice) ed.putString(KEY_VOICE_CONFIG, voiceConfig.toJson().toString())
        ed.apply()

        return ClockState(alarms, bedtime, haConfig, spotifyConfig, voiceConfig, haCache, worldCities, timers, settings)
    }

    @Synchronized
    fun updateAlarms(transform: (List<Alarm>) -> List<Alarm>): List<Alarm> {
        val next = transform(_state.value.alarms)
            .sortedWith(compareByDescending<Alarm> { it.isBedtimeWakeAlarm }.thenBy { it.hour }.thenBy { it.minute })
        _state.value = _state.value.copy(alarms = next)
        prefs.edit().putString(KEY_ALARMS, JSONArray().apply { next.forEach { put(it.toJson()) } }.toString()).apply()
        return next
    }

    @Synchronized
    fun upsertAlarm(alarm: Alarm) {
        updateAlarms { list ->
            val idx = list.indexOfFirst { it.id == alarm.id }
            if (idx >= 0) list.toMutableList().apply { this[idx] = alarm } else list + alarm
        }
    }

    @Synchronized
    fun deleteAlarm(id: String) {
        updateAlarms { it.filterNot { a -> a.id == id } }
    }

    @Synchronized
    fun replaceAlarms(alarms: List<Alarm>) {
        updateAlarms { alarms }
    }

    @Synchronized
    fun findAlarm(id: String): Alarm? = _state.value.alarms.firstOrNull { it.id == id }

    @Synchronized
    fun updateBedtime(
        syncToBridge: Boolean = true,
        transform: (BedtimeConfig) -> BedtimeConfig,
    ): BedtimeConfig {
        val next = transform(_state.value.bedtime)
        _state.value = _state.value.copy(bedtime = next)
        prefs.edit().putString(KEY_BEDTIME, next.toJson().toString()).apply()
        val wakeId = next.wakeAlarmId
        val existingWake = _state.value.alarms.firstOrNull { it.id == wakeId }
        val defaultLabel = defaultWakeLabel()
        val updatedWake = (existingWake ?: Alarm(id = wakeId, isBedtimeWakeAlarm = true, label = defaultLabel)).copy(
            hour = next.wakeHour,
            minute = next.wakeMinute,
            repeatDays = next.activeDays,
            enabled = next.wakeAlarmEnabled,
            isBedtimeWakeAlarm = true,
        )
        upsertAlarm(updatedWake)
        if (syncToBridge) {
            io.github.leerumax.hassclock.ha.HassClockBridge.pushEventDebounced(appContext)
        }
        return next
    }

    @Synchronized
    fun setSleepModeActive(active: Boolean) {
        val next = _state.value.bedtime.copy(sleepModeActiveNow = active)
        _state.value = _state.value.copy(bedtime = next)
        prefs.edit().putString(KEY_BEDTIME, next.toJson().toString()).apply()
    }

    @Synchronized
    fun updateHaConfig(transform: (HaConfig) -> HaConfig): HaConfig {
        val next = transform(_state.value.haConfig)
        _state.value = _state.value.copy(haConfig = next)
        prefs.edit().putString(KEY_HA_CONFIG, next.toJson().toString()).apply()
        return next
    }

    @Synchronized
    fun updateSpotifyConfig(transform: (SpotifyConfig) -> SpotifyConfig): SpotifyConfig {
        val next = transform(_state.value.spotifyConfig)
        _state.value = _state.value.copy(spotifyConfig = next)
        prefs.edit().putString(KEY_SPOTIFY_CONFIG, next.toJson().toString()).apply()
        return next
    }

    @Synchronized
    fun updateVoiceConfig(transform: (VoiceAnnounceConfig) -> VoiceAnnounceConfig): VoiceAnnounceConfig {
        val next = transform(_state.value.voiceConfig)
        _state.value = _state.value.copy(voiceConfig = next)
        prefs.edit().putString(KEY_VOICE_CONFIG, next.toJson().toString()).apply()
        return next
    }

    @Synchronized
    fun updateHaCache(cache: HaCache) {
        _state.value = _state.value.copy(haCache = cache)
        prefs.edit().putString(KEY_HA_CACHE, cache.toJson().toString()).apply()
    }

    @Synchronized
    fun updateSpotifyCache(playlists: List<MediaCatalogItem>? = null, devices: List<SpotifyDevice>? = null) {
        val cur = _state.value.haCache
        val next = cur.copy(
            cachedPlaylists = playlists ?: cur.cachedPlaylists,
            spotifyDevices = devices ?: cur.spotifyDevices,
        )
        updateHaCache(next)
    }

    @Synchronized
    fun updateMaCache(playlists: List<MediaCatalogItem>? = null, radio: List<MediaCatalogItem>? = null) {
        val cur = _state.value.haCache
        val next = cur.copy(
            cachedMaPlaylists = playlists ?: cur.cachedMaPlaylists,
            cachedMaRadio = radio ?: cur.cachedMaRadio,
        )
        updateHaCache(next)
    }

    @Synchronized
    fun updateWorldCities(transform: (List<WorldCity>) -> List<WorldCity>) {
        val next = transform(_state.value.worldCities)
        _state.value = _state.value.copy(worldCities = next)
        prefs.edit().putString(KEY_WORLD_CITIES, JSONArray().apply { next.forEach { put(it.toJson()) } }.toString()).apply()
    }

    @Synchronized
    fun updateTimers(transform: (List<TimerItem>) -> List<TimerItem>): List<TimerItem> {
        val next = transform(_state.value.timers)
        _state.value = _state.value.copy(timers = next)
        prefs.edit().putString(KEY_TIMERS, JSONArray().apply { next.forEach { put(it.toJson()) } }.toString()).apply()
        return next
    }

    @Synchronized
    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value.settings)
        _state.value = _state.value.copy(settings = next)
        prefs.edit().putString(KEY_SETTINGS, next.toJson().toString()).apply()
    }

    @Synchronized
    fun restoreFromBackup(
        alarms: List<Alarm>,
        bedtime: BedtimeConfig,
        worldCities: List<WorldCity>,
        timers: List<TimerItem>,
        settings: AppSettings,
        haConfig: HaConfig? = null,
        voiceConfig: VoiceAnnounceConfig? = null,
    ) {
        val sortedAlarms = alarms.sortedWith(compareByDescending<Alarm> { it.isBedtimeWakeAlarm }.thenBy { it.hour }.thenBy { it.minute })
        val cur = _state.value
        val nextHa = haConfig ?: cur.haConfig
        val nextVoice = voiceConfig ?: cur.voiceConfig
        _state.value = cur.copy(
            alarms = sortedAlarms,
            bedtime = bedtime,
            worldCities = worldCities,
            timers = timers,
            settings = settings,
            haConfig = nextHa,
            voiceConfig = nextVoice,
        )
        prefs.edit()
            .putString(KEY_ALARMS, JSONArray().apply { sortedAlarms.forEach { put(it.toJson()) } }.toString())
            .putString(KEY_BEDTIME, bedtime.toJson().toString())
            .putString(KEY_WORLD_CITIES, JSONArray().apply { worldCities.forEach { put(it.toJson()) } }.toString())
            .putString(KEY_TIMERS, JSONArray().apply { timers.forEach { put(it.toJson()) } }.toString())
            .putString(KEY_SETTINGS, settings.toJson().toString())
            .putString(KEY_HA_CONFIG, nextHa.toJson().toString())
            .putString(KEY_VOICE_CONFIG, nextVoice.toJson().toString())
            .apply()
    }

    private fun parseObj(raw: String?): JSONObject? =
        if (raw.isNullOrBlank()) null else runCatching { JSONObject(raw) }.getOrNull()

    private fun <T> parseList(raw: String?, fn: (JSONObject) -> T): List<T> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { fn(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val PREFS_NAME = "hass_clock_store_v1"
        private const val KEY_ALARMS = "alarms"
        private const val KEY_BEDTIME = "bedtime"
        private const val KEY_HA_CONFIG = "ha_config"
        private const val KEY_SPOTIFY_CONFIG = "spotify_config"
        private const val KEY_VOICE_CONFIG = "voice_config"
        private const val KEY_HA_CACHE = "ha_cache"
        private const val KEY_WORLD_CITIES = "world_cities"
        private const val KEY_TIMERS = "timers"
        private const val KEY_SETTINGS = "settings"

        @Volatile
        private var instance: ClockStore? = null

        fun get(context: Context): ClockStore =
            instance ?: synchronized(this) {
                instance ?: ClockStore(context).also { instance = it }
            }
    }
}
