package io.github.leerumax.hassclock

import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.AppSettings
import io.github.leerumax.hassclock.model.BedtimeConfig
import io.github.leerumax.hassclock.model.ButtonPressAction
import io.github.leerumax.hassclock.model.HaButtonConfig
import io.github.leerumax.hassclock.model.HaCache
import io.github.leerumax.hassclock.model.HaConfig
import io.github.leerumax.hassclock.model.HaEntityAction
import io.github.leerumax.hassclock.model.HaRoutineTarget
import io.github.leerumax.hassclock.model.HaSpeaker
import io.github.leerumax.hassclock.model.SoundSource
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.model.SpotifyDevice
import io.github.leerumax.hassclock.model.TimerItem
import io.github.leerumax.hassclock.model.WorldCity
import io.github.leerumax.hassclock.widget.StopwatchLap
import io.github.leerumax.hassclock.widget.WidgetStopwatchState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class HassClockBridgeTest {

    private val zone = ZoneId.of("Europe/Amsterdam")

    @Test
    fun resolveCandidateUrlsExpandsHaWebhookAcrossLocalAndExternal() {
        val cfg = HaConfig(
            localUrl = "http://192.168.1.10:8123",
            fallbackLocalUrl = "http://192.168.2.10:8123",
            externalUrl = "https://ha.example.com",
            token = "tok",
        )
        val urls = HassClockBridge.resolveCandidateUrls("http://192.168.1.10:8123/api/webhook/hc_abc123", cfg)
        assertEquals(
            listOf(
                "http://192.168.1.10:8123/api/webhook/hc_abc123",
                "http://192.168.2.10:8123/api/webhook/hc_abc123",
                "https://ha.example.com/api/webhook/hc_abc123",
            ),
            urls,
        )
        val bare = HassClockBridge.resolveCandidateUrls("hc_abc123", cfg)
        assertEquals(3, bare.size)
        assertTrue(bare.first().endsWith("/api/webhook/hc_abc123"))
    }

    @Test
    fun buildPayloadIncludesProtocolV2FullAlarmDeviceTimersWorldAndStopwatchAndV1BackwardsCompat() {
        val now = ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, zone)
        val nowMs = now.toInstant().toEpochMilli()
        val a1 = Alarm(
            id = "a1",
            hour = 7,
            minute = 30,
            repeatDays = setOf(1, 2, 3, 4, 5),
            enabled = true,
            label = "Work",
            soundSource = SoundSource.MUSIC_ASSISTANT,
            spotifyUri = "library://playlist/42",
            spotifyTitle = "Morning Chill",
            spotifyMediaType = "playlist",
            spotifyShuffle = true,
            speakerType = SpeakerType.HA_SPEAKER,
            haSpeakerEntityId = "media_player.bedroom_speaker",
            haSpeakerName = "Bedroom Speaker",
            haSpeakerIsMusicAssistant = true,
            volumePercent = 55,
            fadeInSeconds = 45,
            snoozeMinutes = 12,
            wakeUpLightEnabled = true,
            wakeUpDurationMinutes = 20,
            wakeUpAreaIds = listOf("bedroom"),
            wakeUpLightEntityIds = listOf("light.bedside_left", "light.bedside_right"),
            wakeUpWarmToCool = true,
            wakeUpStartKelvin = 2000,
            wakeUpEndKelvin = 4500,
            wakeUpOnlyOnLocalHa = true,
            skipConditionEntityId = "input_select.house_mode",
            skipConditionValue = "Vacation",
            haActionsOnRing = listOf(HaEntityAction("scene.morning", "Morning Scene")),
            haActionsOnDismiss = listOf(HaEntityAction("script.coffee_on", "Coffee On")),
            requireNfcTagId = "04:AA:BB:CC",
            preAlarmMinutes = 15,
        )
        val a2 = Alarm(id = "a2", hour = 9, minute = 0, repeatDays = setOf(6, 7), enabled = false, label = "Weekend")

        val timers = listOf(
            TimerItem(
                id = "t_run",
                label = "Pasta",
                totalMs = 600_000L,
                remainingMs = 420_000L,
                running = true,
                endEpochMs = nowMs + 420_000L,
            ),
            TimerItem(
                id = "t_pause",
                label = "Tea",
                totalMs = 300_000L,
                remainingMs = 120_000L,
                running = false,
            ),
            TimerItem(
                id = "t_idle",
                label = "5 min",
                totalMs = 300_000L,
                remainingMs = 300_000L,
                running = false,
            ),
            TimerItem(
                id = "t_ring",
                label = "Eggs",
                totalMs = 180_000L,
                remainingMs = 0L,
                running = false,
                ringing = true,
            ),
        )
        val cities = listOf(
            WorldCity("America/New_York", "New York", "United States"),
            WorldCity("Asia/Tokyo", "Tokyo", "Japan"),
        )
        val settings = AppSettings(
            personEntityId = "person.alex",
            preAlarmMinutes = 30,
            turnOffDndOnAlarm = false,
            buttonConfig = HaButtonConfig(
                enabled = true,
                entityId = "event.bedside_button",
                friendlyName = "Bedside Button",
                singleAction = ButtonPressAction.SNOOZE,
                doubleAction = ButtonPressAction.SNOOZE_SHORT,
                longAction = ButtonPressAction.DISMISS,
                controlTimers = false,
            ),
        )
        val sw = WidgetStopwatchState(
            running = true,
            accumulatedMs = 5_000L,
            startedElapsedMs = 1_000L,
            laps = listOf(
                StopwatchLap(index = 2, lapMs = 3_000L, totalMs = 7_000L),
                StopwatchLap(index = 1, lapMs = 4_000L, totalMs = 4_000L),
            ),
        )

        val st = ClockState(
            alarms = listOf(a1, a2),
            bedtime = BedtimeConfig(sleepModeActiveNow = true),
            worldCities = cities,
            timers = timers,
            settings = settings,
        )
        val p = HassClockBridge.buildPayload(
            state = st,
            event = "ringing",
            activeAlarmId = "a1",
            deviceName = "Pixel",
            now = now,
            stopwatch = sw,
            nowElapsedMs = 4_000L,
        )

        // Protocol version & v1 backwards-compatible top-level fields
        assertEquals(2, p.getInt("protocol"))
        assertEquals("ringing", p.getString("event"))
        assertEquals("person.alex", p.getString("person"))
        assertTrue(p.getBoolean("bedtime_active"))
        assertTrue(p.getBoolean("has_alarm"))
        assertEquals("07:30", p.getString("time"))
        assertEquals("a1", p.getJSONObject("next_alarm").getString("alarm_id"))

        // Full v2 alarm serialization
        val alarmsArr = p.getJSONArray("alarms")
        assertEquals(2, alarmsArr.length())
        val j1 = alarmsArr.getJSONObject(0)
        assertEquals("a1", j1.getString("id"))
        assertEquals("ha_speaker", j1.getString("speaker_type"))
        assertEquals("Bedroom Speaker", j1.getString("speaker"))
        assertEquals("media_player.bedroom_speaker", j1.getString("speaker_entity_id"))
        assertEquals(55, j1.getInt("volume"))
        assertEquals(45, j1.getInt("volume_ramp_seconds"))
        assertEquals("music_assistant", j1.getString("sound_source"))
        assertEquals("library://playlist/42", j1.getString("sound_uri"))
        assertEquals("Morning Chill", j1.getString("sound_title"))
        assertEquals("playlist", j1.getString("sound_media_type"))
        assertTrue(j1.getBoolean("shuffle"))
        assertTrue(j1.getBoolean("wake_up_light"))
        assertEquals(20, j1.getInt("wake_up_duration"))
        assertEquals(2, j1.getJSONArray("wake_up_lights").length())
        assertEquals("light.bedside_left", j1.getJSONArray("wake_up_lights").getString(0))
        assertEquals("bedroom", j1.getJSONArray("wake_up_areas").getString(0))
        assertTrue(j1.getBoolean("wake_up_ct_enabled"))
        assertEquals(2000, j1.getInt("wake_up_start_kelvin"))
        assertEquals(4500, j1.getInt("wake_up_end_kelvin"))
        assertEquals(12, j1.getInt("snooze_minutes"))
        assertEquals(15, j1.getInt("pre_alarm_minutes"))
        assertTrue(j1.getBoolean("only_when_home"))
        assertEquals("input_select.house_mode", j1.getString("skip_condition_entity"))
        assertEquals("Vacation", j1.getString("skip_condition_state"))
        assertEquals("scene.morning", j1.getString("ha_on_ring_entity"))
        assertEquals("script.coffee_on", j1.getString("ha_on_dismiss_entity"))
        assertEquals("04:AA:BB:CC", j1.getString("nfc_tag_id"))

        // Second alarm inherits AppSettings.preAlarmMinutes when unset (-1)
        val j2 = alarmsArr.getJSONObject(1)
        assertEquals(30, j2.getInt("pre_alarm_minutes"))

        // device_settings
        val ds = p.getJSONObject("device_settings")
        assertFalse(ds.getBoolean("turn_off_dnd_on_alarm"))
        assertEquals("person.alex", ds.getString("person_entity"))
        assertTrue(ds.getBoolean("physical_button_enabled"))
        assertEquals("event.bedside_button", ds.getString("physical_button_entity"))
        assertEquals("snooze", ds.getString("physical_button_single"))
        assertEquals("snooze_short", ds.getString("physical_button_double"))
        assertEquals("dismiss", ds.getString("physical_button_long"))
        assertFalse(ds.getBoolean("physical_button_timers"))

        // timers
        val tArr = p.getJSONArray("timers")
        assertEquals(4, tArr.length())
        assertEquals("running", tArr.getJSONObject(0).getString("state"))
        assertEquals(600L, tArr.getJSONObject(0).getLong("duration_sec"))
        assertEquals(420L, tArr.getJSONObject(0).getLong("remaining_sec"))
        assertEquals(nowMs + 420_000L, tArr.getJSONObject(0).getLong("ends_at_ms"))
        assertEquals("paused", tArr.getJSONObject(1).getString("state"))
        assertEquals(0L, tArr.getJSONObject(1).getLong("ends_at_ms"))
        assertEquals("idle", tArr.getJSONObject(2).getString("state"))
        assertEquals("ringing", tArr.getJSONObject(3).getString("state"))
        assertEquals(0L, tArr.getJSONObject(3).getLong("remaining_sec"))

        // world_clocks
        val wArr = p.getJSONArray("world_clocks")
        assertEquals(2, wArr.length())
        assertEquals("America/New_York", wArr.getJSONObject(0).getString("id"))
        assertEquals("New York", wArr.getJSONObject(0).getString("city"))
        assertEquals("America/New_York", wArr.getJSONObject(0).getString("zone_id"))

        // stopwatch
        val swJson = p.getJSONObject("stopwatch")
        assertTrue(swJson.getBoolean("running"))
        assertEquals(8_000L, swJson.getLong("elapsed_ms"))
        assertEquals(nowMs - 8_000L, swJson.getLong("started_at_ms"))
        val laps = swJson.getJSONArray("laps")
        assertEquals(2, laps.length())
        assertEquals(4_000L, laps.getLong(0))
        assertEquals(7_000L, laps.getLong(1))
    }

    @Test
    fun applyCommandsHandlesProtocolV1BackwardsCompatibility() {
        val now = ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, zone)
        val initial = listOf(
            Alarm(id = "a1", hour = 7, minute = 0, repeatDays = setOf(1, 2, 3, 4, 5), enabled = true, label = "Work"),
            Alarm(id = "a2", hour = 8, minute = 30, repeatDays = emptySet(), enabled = true, label = "Once"),
        )
        val cmds = JSONArray().apply {
            put(JSONObject().put("type", "set_time").put("alarm_id", "a1").put("hour", 7).put("minute", 45))
            put(JSONObject().put("type", "skip_next").put("alarm_id", "a1").put("skip", true))
            put(JSONObject().put("type", "set_enabled").put("alarm_id", "a2").put("enabled", false))
            put(JSONObject().put("type", "create_alarm").put("alarm_id", "a3").put("hour", 6).put("minute", 15).put("label", "Gym"))
            put(JSONObject().put("type", "snooze"))
        }
        val res = HassClockBridge.applyCommands(initial, cmds, now)
        assertTrue(res.changed)
        assertEquals(5, res.appliedCount)
        assertEquals(listOf("snooze"), res.requestedActions)
        val a1 = res.alarms.first { it.id == "a1" }
        assertEquals(7, a1.hour)
        assertEquals(45, a1.minute)
        assertTrue(a1.skipUntilEpochMs > now.toInstant().toEpochMilli())
        assertFalse(res.alarms.first { it.id == "a2" }.enabled)
        assertEquals("Gym", res.alarms.first { it.id == "a3" }.label)
    }

    @Test
    fun applyStateCommandsHandlesUpdateAlarmFullSettingsAndSpeakerCacheLookup() {
        val now = ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, zone)
        val cache = HaCache(
            speakers = listOf(
                HaSpeaker(
                    entityId = "media_player.bedroom_ma",
                    name = "Bedroom Sonos",
                    isMusicAssistant = true,
                ),
            ),
            routineTargets = listOf(
                HaRoutineTarget("scene.sunrise_room", "Sunrise Room", "scene"),
                HaRoutineTarget("script.kettle", "Kettle", "script"),
            ),
            conditionEntities = listOf(
                HaRoutineTarget("input_select.house_mode", "House Mode", "input_select"),
            ),
            spotifyDevices = listOf(
                SpotifyDevice(id = "sp-dev-1", name = "Living Room HiFi"),
            ),
        )
        val st = ClockState(
            alarms = listOf(Alarm(id = "a1", hour = 7, minute = 0, repeatDays = setOf(1, 2, 3, 4, 5), label = "Old")),
            haCache = cache,
        )

        val cmds = JSONArray().apply {
            put(
                JSONObject()
                    .put("type", "update_alarm")
                    .put("alarm_id", "a1")
                    .put("hour", 6)
                    .put("minute", 45)
                    .put("days", JSONArray(listOf(1, 3, 5)))
                    .put("enabled", true)
                    .put("label", "Office")
                    .put("speaker_type", "ha_speaker")
                    .put("speaker_entity_id", "media_player.bedroom_ma")
                    .put("volume", 40)
                    .put("volume_ramp_seconds", 60)
                    .put("sound_source", "music_assistant")
                    .put("sound_uri", "radiobrowser://station/123")
                    .put("sound_title", "Jazz FM")
                    .put("sound_media_type", "radio")
                    .put("shuffle", true)
                    .put("wake_up_light", true)
                    .put("wake_up_duration", 25)
                    .put("wake_up_lights", JSONArray(listOf("light.lamp_1", "light.lamp_2")))
                    .put("wake_up_areas", JSONArray(listOf("bedroom")))
                    .put("wake_up_ct_enabled", false)
                    .put("wake_up_start_kelvin", 2100)
                    .put("wake_up_end_kelvin", 5000)
                    .put("snooze_minutes", 8)
                    .put("pre_alarm_minutes", 20)
                    .put("only_when_home", false)
                    .put("skip_condition_entity", "input_select.house_mode")
                    .put("skip_condition_state", "Holiday")
                    .put("ha_on_ring_entity", "scene.sunrise_room")
                    .put("ha_on_dismiss_entity", "script.kettle")
            )
        }

        val res = HassClockBridge.applyStateCommands(st, cmds, now = now)
        assertTrue(res.alarmsChanged)
        assertEquals(1, res.appliedCount)
        val a = res.alarms.first()
        assertEquals(6, a.hour)
        assertEquals(45, a.minute)
        assertEquals(setOf(1, 3, 5), a.repeatDays)
        assertEquals("Office", a.label)
        assertEquals(SpeakerType.HA_SPEAKER, a.speakerType)
        assertEquals("media_player.bedroom_ma", a.haSpeakerEntityId)
        assertEquals("Bedroom Sonos", a.haSpeakerName)
        assertTrue(a.haSpeakerIsMusicAssistant)
        assertEquals(40, a.volumePercent)
        assertEquals(60, a.fadeInSeconds)
        assertEquals(SoundSource.MUSIC_ASSISTANT, a.soundSource)
        assertEquals("radiobrowser://station/123", a.spotifyUri)
        assertEquals("Jazz FM", a.spotifyTitle)
        assertEquals("radio", a.spotifyMediaType)
        assertTrue(a.spotifyShuffle)
        assertTrue(a.wakeUpLightEnabled)
        assertEquals(25, a.wakeUpDurationMinutes)
        assertEquals(listOf("light.lamp_1", "light.lamp_2"), a.wakeUpLightEntityIds)
        assertEquals(listOf("bedroom"), a.wakeUpAreaIds)
        assertFalse(a.wakeUpWarmToCool)
        assertEquals(2100, a.wakeUpStartKelvin)
        assertEquals(5000, a.wakeUpEndKelvin)
        assertEquals(8, a.snoozeMinutes)
        assertEquals(20, a.preAlarmMinutes)
        assertFalse(a.wakeUpOnlyOnLocalHa)
        assertEquals("input_select.house_mode", a.skipConditionEntityId)
        assertEquals("House Mode", a.skipConditionEntityName)
        assertEquals("Holiday", a.skipConditionValue)
        assertEquals(listOf(HaEntityAction("scene.sunrise_room", "Sunrise Room", "turn_on")), a.haActionsOnRing)
        assertEquals(listOf(HaEntityAction("script.kettle", "Kettle", "turn_on")), a.haActionsOnDismiss)

        // Clearing HA actions and switching speaker to Spotify Connect then Phone
        val clearCmds = JSONArray().apply {
            put(
                JSONObject()
                    .put("type", "update_alarm")
                    .put("alarm_id", "a1")
                    .put("ha_on_ring_entity", "")
                    .put("ha_on_dismiss_entity", "")
                    .put("speaker_type", "spotify_connect")
                    .put("speaker", "Living Room HiFi")
                    .put("volume", 2) // clamped to 5
            )
        }
        val res2 = HassClockBridge.applyStateCommands(st.copy(alarms = res.alarms), clearCmds, now = now)
        val a2 = res2.alarms.first()
        assertTrue(a2.haActionsOnRing.isEmpty())
        assertTrue(a2.haActionsOnDismiss.isEmpty())
        assertEquals(SpeakerType.SPOTIFY_CONNECT, a2.speakerType)
        assertEquals("Living Room HiFi", a2.spotifyDeviceName)
        assertEquals("sp-dev-1", a2.spotifyDeviceId)
        assertEquals(5, a2.volumePercent)
    }

    @Test
    fun applyStateCommandsHandlesUpdateSettingsPhysicalButtonAndDnd() {
        val cache = HaCache(
            buttonEntities = listOf(HaRoutineTarget("event.zigbee_button", "Nightstand Button", "event")),
        )
        val st = ClockState(haCache = cache)
        val cmds = JSONArray().apply {
            put(
                JSONObject()
                    .put("type", "update_settings")
                    .put("turn_off_dnd_on_alarm", false)
                    .put("person_entity", "person.sam")
                    .put("physical_button_enabled", true)
                    .put("physical_button_entity", "event.zigbee_button")
                    .put("physical_button_single", "dismiss")
                    .put("physical_button_double", "off")
                    .put("physical_button_long", "snooze_short")
                    .put("physical_button_timers", false)
            )
        }
        val res = HassClockBridge.applyStateCommands(st, cmds)
        assertTrue(res.settingsChanged)
        assertEquals(1, res.appliedCount)
        assertFalse(res.settings.turnOffDndOnAlarm)
        assertEquals("person.sam", res.settings.personEntityId)
        assertTrue(res.settings.buttonConfig.enabled)
        assertEquals("event.zigbee_button", res.settings.buttonConfig.entityId)
        assertEquals("Nightstand Button", res.settings.buttonConfig.friendlyName)
        assertEquals(ButtonPressAction.DISMISS, res.settings.buttonConfig.singleAction)
        assertEquals(ButtonPressAction.OFF, res.settings.buttonConfig.doubleAction)
        assertEquals(ButtonPressAction.SNOOZE_SHORT, res.settings.buttonConfig.longAction)
        assertFalse(res.settings.buttonConfig.controlTimers)
    }

    @Test
    fun applyStateCommandsHandlesTimerStartPauseCancel() {
        val now = ZonedDateTime.of(2026, 12, 7, 12, 0, 0, 0, zone)
        val nowMs = now.toInstant().toEpochMilli()
        val st = ClockState(
            timers = listOf(TimerItem(id = "preset_5m", label = "5 min", totalMs = 300_000L)),
        )

        // Start existing preset + create new timer
        val startCmds = JSONArray().apply {
            put(JSONObject().put("type", "timer_start").put("timer_id", "preset_5m"))
            put(JSONObject().put("type", "timer_start").put("timer_id", "ha_pasta").put("duration_sec", 480).put("label", "Pasta"))
        }
        val r1 = HassClockBridge.applyStateCommands(st, startCmds, now = now)
        assertTrue(r1.timersChanged)
        assertEquals(2, r1.timers.size)
        val preset = r1.timers.first { it.id == "preset_5m" }
        assertTrue(preset.running)
        assertEquals(nowMs + 300_000L, preset.endEpochMs)
        val pasta = r1.timers.first { it.id == "ha_pasta" }
        assertTrue(pasta.running)
        assertEquals("Pasta", pasta.label)
        assertEquals(480_000L, pasta.totalMs)

        // Pause pasta 2 minutes later
        val later = now.plusSeconds(120)
        val pauseCmds = JSONArray().apply {
            put(JSONObject().put("type", "timer_pause").put("timer_id", "ha_pasta"))
        }
        val r2 = HassClockBridge.applyStateCommands(st.copy(timers = r1.timers), pauseCmds, now = later)
        assertTrue(r2.timersChanged)
        val pausedPasta = r2.timers.first { it.id == "ha_pasta" }
        assertFalse(pausedPasta.running)
        assertEquals(360_000L, pausedPasta.remainingMs)

        // Cancel pasta -> resets to idle
        val cancelCmds = JSONArray().apply {
            put(JSONObject().put("type", "timer_cancel").put("timer_id", "ha_pasta"))
        }
        val r3 = HassClockBridge.applyStateCommands(st.copy(timers = r2.timers), cancelCmds, now = later)
        assertTrue(r3.timersChanged)
        val resetPasta = r3.timers.first { it.id == "ha_pasta" }
        assertFalse(resetPasta.running)
        assertFalse(resetPasta.ringing)
        assertEquals(480_000L, resetPasta.remainingMs)
    }

    @Test
    fun applyStateCommandsHandlesWorldClockAddAndRemove() {
        val st = ClockState(worldCities = listOf(WorldCity("Europe/London", "London")))
        val cmds = JSONArray().apply {
            put(JSONObject().put("type", "world_clock_add").put("zone_id", "Asia/Tokyo").put("city", "Tokyo"))
            put(JSONObject().put("type", "world_clock_add").put("zone_id", "America/New_York")) // fallback city name
            put(JSONObject().put("type", "world_clock_add").put("zone_id", "Invalid/Nowhere")) // ignored
            put(JSONObject().put("type", "world_clock_add").put("zone_id", "Europe/London").put("city", "London")) // duplicate
            put(JSONObject().put("type", "world_clock_remove").put("zone_id", "Europe/London"))
        }
        val res = HassClockBridge.applyStateCommands(st, cmds)
        assertTrue(res.worldCitiesChanged)
        assertEquals(listOf("Asia/Tokyo", "America/New_York"), res.worldCities.map { it.zoneId })
        assertEquals(listOf("Tokyo", "New York"), res.worldCities.map { it.cityName })
    }

    @Test
    fun applyStateCommandsHandlesStopwatchActions() {
        val st = ClockState()
        val rStart = HassClockBridge.applyStateCommands(
            st,
            JSONArray().put(JSONObject().put("type", "stopwatch_action").put("action", "start")),
            stopwatch = WidgetStopwatchState(),
            nowElapsedMs = 10_000L,
        )
        assertTrue(rStart.stopwatchChanged)
        assertTrue(rStart.stopwatch.running)
        assertEquals(10_000L, rStart.stopwatch.startedElapsedMs)

        val rLap = HassClockBridge.applyStateCommands(
            st,
            JSONArray().put(JSONObject().put("type", "stopwatch_action").put("action", "lap")),
            stopwatch = rStart.stopwatch,
            nowElapsedMs = 15_500L,
        )
        assertTrue(rLap.stopwatchChanged)
        assertEquals(1, rLap.stopwatch.laps.size)
        assertEquals(5_500L, rLap.stopwatch.laps.first().totalMs)

        val rPause = HassClockBridge.applyStateCommands(
            st,
            JSONArray().put(JSONObject().put("type", "stopwatch_action").put("action", "pause")),
            stopwatch = rLap.stopwatch,
            nowElapsedMs = 20_000L,
        )
        assertTrue(rPause.stopwatchChanged)
        assertFalse(rPause.stopwatch.running)
        assertEquals(10_000L, rPause.stopwatch.accumulatedMs)

        val rReset = HassClockBridge.applyStateCommands(
            st,
            JSONArray().put(JSONObject().put("type", "stopwatch_action").put("action", "reset")),
            stopwatch = rPause.stopwatch,
            nowElapsedMs = 22_000L,
        )
        assertTrue(rReset.stopwatchChanged)
        assertEquals(WidgetStopwatchState(), rReset.stopwatch)
    }

    @Test
    fun appSettingsTurnOffDndOnAlarmDefaultsTrueAndRoundTrips() {
        assertTrue(AppSettings().turnOffDndOnAlarm)
        val j = AppSettings(turnOffDndOnAlarm = false).toJson()
        assertFalse(AppSettings.fromJson(j).turnOffDndOnAlarm)
        assertTrue(AppSettings.fromJson(JSONObject()).turnOffDndOnAlarm)
    }

    @Test
    fun alarmPreAlarmMinutesAndLowVolumeRoundTrip() {
        val def = Alarm()
        assertEquals(-1, def.preAlarmMinutes)
        assertEquals(-1, Alarm.fromJson(JSONObject()).preAlarmMinutes)

        val custom = Alarm(volumePercent = 5, preAlarmMinutes = 15)
        val parsed = Alarm.fromJson(custom.toJson())
        assertEquals(5, parsed.volumePercent)
        assertEquals(15, parsed.preAlarmMinutes)
    }

    @Test
    fun updateAlarmHandlesHaLocalMediaSourceWithoutExplicitSoundSource() {
        val st = ClockState(
            alarms = listOf(Alarm(id = "a1", hour = 7, minute = 0, soundSource = SoundSource.SYSTEM_ALARM)),
        )
        val cmds = JSONArray().put(
            JSONObject()
                .put("type", "update_alarm")
                .put("alarm_id", "a1")
                .put("speaker_entity_id", "media_player.bedroom_cast")
                .put("sound_uri", "media-source://media_source/local/birds.mp3")
                .put("sound_title", "birds.mp3")
                .put("sound_media_type", "music"),
        )
        val res = HassClockBridge.applyStateCommands(st, cmds)
        assertTrue(res.alarmsChanged)
        val updated = res.alarms.first()
        assertEquals(SpeakerType.HA_SPEAKER, updated.speakerType)
        assertEquals("media_player.bedroom_cast", updated.haSpeakerEntityId)
        assertEquals(SoundSource.MUSIC_ASSISTANT, updated.soundSource)
        assertEquals("media-source://media_source/local/birds.mp3", updated.spotifyUri)
        assertEquals("birds.mp3", updated.spotifyTitle)
        assertEquals("music", updated.spotifyMediaType)
    }

    @Test
    fun bedtimePayloadAndBidirectionalCommandsRoundTrip() {
        val st = ClockState(
            bedtime = BedtimeConfig(
                enabled = true,
                bedtimeHour = 23,
                bedtimeMinute = 15,
                wakeHour = 6,
                wakeMinute = 45,
                activeDays = setOf(1, 2, 3, 4, 5),
                samsungRoutineBridge = true,
                sleepTimerMinutes = 45,
            ),
            haCache = HaCache(
                speakers = listOf(HaSpeaker("media_player.bedroom", "Bedroom", isMusicAssistant = true)),
                routineTargets = listOf(HaRoutineTarget("scene.night", "Night Scene", "scene")),
            ),
        )
        val payload = HassClockBridge.buildPayload(st, "sync", effectiveBedtimeActive = true)
        assertTrue(payload.getBoolean("bedtime_active"))
        val bedJson = payload.getJSONObject("bedtime")
        assertTrue(bedJson.getBoolean("enabled"))
        assertTrue(bedJson.getBoolean("active"))
        assertEquals(23, bedJson.getInt("bedtime_hour"))
        assertEquals(15, bedJson.getInt("bedtime_minute"))
        assertEquals(6, bedJson.getInt("wake_hour"))
        assertEquals(45, bedJson.getInt("wake_minute"))
        assertEquals(45, bedJson.getInt("sleep_timer_minutes"))

        val cmds = JSONArray().apply {
            put(
                JSONObject()
                    .put("type", "update_bedtime")
                    .put("enabled", true)
                    .put("bedtime_hour", 22)
                    .put("bedtime_minute", 45)
                    .put("wake_hour", 7)
                    .put("wake_minute", 15)
                    .put("days", JSONArray(listOf(1, 2, 3, 4, 5, 6, 7)))
                    .put("enable_grayscale", false)
                    .put("ha_bedtime_entity", "scene.night")
                    .put("sleep_sound_uri", "library://playlist/9")
                    .put("sleep_sound_title", "Rain Sounds")
                    .put("sleep_sound_speaker_entity_id", "media_player.bedroom")
                    .put("sleep_timer_minutes", 30),
            )
            put(JSONObject().put("type", "set_bedtime_active").put("active", false))
        }
        val res = HassClockBridge.applyStateCommands(st, cmds)
        assertTrue(res.bedtimeChanged)
        assertEquals(22, res.bedtime.bedtimeHour)
        assertEquals(45, res.bedtime.bedtimeMinute)
        assertEquals(7, res.bedtime.wakeHour)
        assertEquals(15, res.bedtime.wakeMinute)
        assertEquals(setOf(1, 2, 3, 4, 5, 6, 7), res.bedtime.activeDays)
        assertFalse(res.bedtime.enableGrayscale)
        assertEquals("scene.night", res.bedtime.haBedtimeActions.firstOrNull()?.entityId)
        assertEquals("Rain Sounds", res.bedtime.sleepSoundTitle)
        assertEquals("media_player.bedroom", res.bedtime.sleepSoundSpeakerEntityId)
        assertTrue(res.bedtime.sleepSoundSpeakerIsMa)
        assertEquals(listOf("bedtime_off"), res.requestedActions)
    }
}
