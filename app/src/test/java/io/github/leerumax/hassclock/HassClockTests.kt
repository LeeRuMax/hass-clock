package io.github.leerumax.hassclock

import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.alarm.TimerService
import io.github.leerumax.hassclock.data.BackupManager
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.ha.HaButtonListener
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.MusicAssistantClient
import io.github.leerumax.hassclock.ha.VoiceAnnouncer
import io.github.leerumax.hassclock.model.*
import io.github.leerumax.hassclock.spotify.SpotifyClient
import io.github.leerumax.hassclock.widget.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class HassClockTests {

    private val zone = ZoneId.of("Europe/Amsterdam")

    @Test
    fun oneShotAlarmTodayInFuture() {
        val now = ZonedDateTime.of(2026, 12, 3, 22, 30, 0, 0, zone)
        val trigger = AlarmScheduler.computeNextTriggerMillis(23, 15, emptySet(), now)
        val expected = ZonedDateTime.of(2026, 12, 3, 23, 15, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, trigger)
    }

    @Test
    fun oneShotAlarmAlreadyPassedRollsToTomorrow() {
        val now = ZonedDateTime.of(2026, 12, 3, 22, 30, 0, 0, zone)
        val trigger = AlarmScheduler.computeNextTriggerMillis(7, 0, emptySet(), now)
        val expected = ZonedDateTime.of(2026, 12, 4, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, trigger)
    }

    @Test
    fun repeatingAlarmSkipsToNextMatchingWeekday() {
        val now = ZonedDateTime.of(2026, 12, 3, 22, 30, 0, 0, zone)
        val trigger = AlarmScheduler.computeNextTriggerMillis(6, 30, setOf(1), now)
        val expected = ZonedDateTime.of(2026, 12, 7, 6, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, trigger)
    }

    @Test
    fun findNextAlarmPicksEarliestEnabled() {
        val now = ZonedDateTime.of(2026, 12, 3, 22, 30, 0, 0, zone)
        val alarms = listOf(
            Alarm(id = "off", hour = 6, minute = 0, enabled = false),
            Alarm(id = "late", hour = 8, minute = 0, enabled = true),
            Alarm(id = "early", hour = 7, minute = 0, enabled = true),
        )
        val next = AlarmScheduler.findNextAlarm(alarms, now)
        assertNotNull(next)
        assertEquals("early", next!!.alarm.id)
    }

    @Test
    fun sunriseCurveIsMonotonicAndSmooth() {
        val start = ClockMath.sunriseBrightnessPct(0f, 100)
        val quarter = ClockMath.sunriseBrightnessPct(0.25f, 100)
        val mid = ClockMath.sunriseBrightnessPct(0.5f, 100)
        val end = ClockMath.sunriseBrightnessPct(1f, 100)
        assertEquals(1, start)
        assertTrue("Expected gentle start, got $quarter", quarter in 4..20)
        assertTrue(mid in 20..40)
        assertEquals(100, end)
        assertTrue(start < quarter && quarter < mid && mid < end)
        assertEquals(2200, ClockMath.sunriseKelvin(0f))
        assertEquals(3600, ClockMath.sunriseKelvin(1f))
    }

    @Test
    fun spotifyUrlNormalizationWorks() {
        assertEquals(
            "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
            ClockMath.normalizeSpotifyUri("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc123"),
        )
        assertEquals(
            "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
            ClockMath.normalizeSpotifyUri("https://open.spotify.com/intl-nl/track/4cOdK2wGLETKBW3PvgPWqT"),
        )
        assertEquals(
            "spotify://playlist/37i9dQZF1DXcBWIGoYBM5M",
            ClockMath.toMusicAssistantMediaId("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
        )
    }

    @Test
    fun alarmBedtimeSpotifyAndVoiceJsonRoundTrip() {
        val original = Alarm(
            hour = 6,
            minute = 45,
            repeatDays = setOf(1, 2, 3, 4, 5),
            label = "Study wake",
            soundSource = SoundSource.SPOTIFY,
            spotifyUri = "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
            spotifyTitle = "Morning Mix",
            spotifyShuffle = true,
            speakerType = SpeakerType.SPOTIFY_CONNECT,
            spotifyDeviceId = "dev_abc123",
            spotifyDeviceName = "Bedroom Speaker",
            wakeUpLightEnabled = true,
            wakeUpDurationMinutes = 15,
            wakeUpAreaIds = listOf("office"),
            wakeUpLightEntityIds = listOf("light.study_dimmer"),
            haActionsOnDismiss = listOf(HaEntityAction("input_boolean.study_sleeping", "Study Sleeping", "turn_off")),
        )
        assertEquals(original, Alarm.fromJson(original.toJson()))

        val sp = SpotifyConfig(clientId = "cid123", refreshToken = "ref456", userDisplayName = "Tester")
        assertTrue(sp.isConnected)
        assertEquals(sp, SpotifyConfig.fromJson(sp.toJson()))

        val vc = VoiceAnnounceConfig(
            mode = VoiceAnnounceMode.WEBHOOK,
            webhookUrl = "http://192.168.1.10:1880/endpoint/speak",
            webhookHeaderName = "X-Test-Key",
            webhookHeaderKey = "secret",
        )
        assertTrue(vc.isReady)
        assertEquals(vc, VoiceAnnounceConfig.fromJson(vc.toJson()))
    }

    @Test
    fun haSyncParserDetectsGenericSpeakerGroupsRoomSpeakersLightsAndTts() {
        val statesJson = """
            [
              {"entity_id":"light.study_dimmer","state":"off","attributes":{"friendly_name":"Study Dimmer"}},
              {"entity_id":"light.bedroom_main","state":"off","attributes":{"friendly_name":"Bedroom Main"}},
              {"entity_id":"light.orphan_lamp","state":"off","attributes":{"friendly_name":"Orphan Lamp"}},
              {"entity_id":"media_player.study_speaker","state":"idle","attributes":{"friendly_name":"Study Speaker","device_class":"speaker","group_members":[]}},
              {"entity_id":"media_player.downstairs_group","state":"idle","attributes":{"friendly_name":"Downstairs","device_class":"speaker","group_members":["media_player.a","media_player.b"]}},
              {"entity_id":"media_player.native_ha_group","state":"idle","attributes":{"friendly_name":"All Speakers","entity_id":["media_player.study_speaker"]}},
              {"entity_id":"tts.piper","state":"2026-01-01","attributes":{"friendly_name":"Piper TTS"}},
              {"entity_id":"assist_satellite.living_pe","state":"idle","attributes":{"friendly_name":"Voice PE"}},
              {"entity_id":"input_boolean.study_sleeping","state":"off","attributes":{"friendly_name":"Study Sleeping"}},
              {"entity_id":"scene.goodnight","state":"scening","attributes":{"friendly_name":"Goodnight"}}
            ]
        """.trimIndent()
        val templateOut = """
            MA_ENTRY|
            MA_ENTS|
            MP_AREA|media_player.study_speaker|Study
            AREA|office|Study|light.study_dimmer
            AREA|bedroom|Bedroom|light.bedroom_main
        """.trimIndent()

        val cache = HaClient.parseSyncData(statesJson, templateOut)
        assertEquals(2, cache.areas.size)
        assertEquals(1, cache.ungroupedLights.size)
        assertEquals(3, cache.speakers.size)
        // Both Sonos/MA group_members and native HA entity_id groups are detected generically
        val groups = cache.speakers.filter { it.isGroup }.map { it.entityId }.toSet()
        assertEquals(setOf("media_player.downstairs_group", "media_player.native_ha_group"), groups)
        val studySpk = cache.speakers.first { it.entityId == "media_player.study_speaker" }
        assertEquals("Study", studySpk.areaName)
        assertFalse(studySpk.isGroup)
        assertEquals(1, cache.ttsEntities.size)
        assertEquals(1, cache.assistSatellites.size)
        assertEquals(2, cache.routineTargets.size)
    }

    @Test
    fun spotifyWebApiParsersExtractPlaylistsDevicesAndSearch() {
        val playlistsJson = """
            {"items":[
              {"name":"Morning Coffee","uri":"spotify:playlist:111","owner":{"display_name":"Alex"},"tracks":{"total":42}}
            ]}
        """.trimIndent()
        val pl = SpotifyClient.parsePlaylists(playlistsJson)
        assertEquals(1, pl.size)
        assertEquals("Morning Coffee", pl[0].title)
        assertEquals("spotify:playlist:111", pl[0].uri)
        assertTrue(pl[0].subtitle.contains("42 tracks"))

        val devicesJson = """
            {"devices":[
              {"id":"d1","name":"Bedroom Speaker","type":"Speaker","is_active":false,"volume_percent":40},
              {"id":"d2","name":"Galaxy S25","type":"Smartphone","is_active":true,"volume_percent":70}
            ]}
        """.trimIndent()
        val devs = SpotifyClient.parseDevices(devicesJson)
        assertEquals(2, devs.size)
        assertEquals("d2", devs[0].id) // active first

        val searchJson = """
            {"playlists":{"items":[{"name":"Chill Vibes","uri":"spotify:playlist:222","owner":{"display_name":"Spotify"}}]},
             "tracks":{"items":[{"name":"Here Comes The Sun","uri":"spotify:track:333","artists":[{"name":"The Beatles"}]}]},
             "albums":{"items":[]}}
        """.trimIndent()
        val found = SpotifyClient.parseSearch(searchJson)
        assertEquals(2, found.size)
        assertEquals("spotify:track:333", found[1].uri)
    }

    @Test
    fun timerVoiceAnnouncementFormatting() {
        assertEquals("Your Pasta timer is done.", VoiceAnnouncer.formatTimerMessage("Pasta", "10 minutes"))
        assertEquals("Your 5 minutes timer is done.", VoiceAnnouncer.formatTimerMessage("5 min", "5 minutes"))
        assertEquals("10 seconds", TimerService.formatSpokenDuration(10))
        assertEquals("5 minutes", TimerService.formatSpokenDuration(300))
        assertEquals("1 hour 30 minutes", TimerService.formatSpokenDuration(5400))
    }

    @Test
    fun capabilitiesDetectSpeakersOnlyLightsOnlyAndRoomPresence() {
        // 1. Fresh user without HA or Spotify
        val emptyCaps = AppCapabilities.from(ClockState())
        assertFalse(emptyCaps.haConnected)
        assertFalse(emptyCaps.hasLights)
        assertFalse(emptyCaps.hasHaSpeakers)
        assertFalse(emptyCaps.hasAnyExternalSpeaker)
        assertFalse(emptyCaps.hasRoomPresence)
        assertFalse(emptyCaps.hasHaRoutines)

        // 2. User with HA connected, speakers only, no lights & no room presence
        val speakersOnlyCache = HaClient.parseSyncData(
            """[{"entity_id":"media_player.sonos_kitchen","state":"idle","attributes":{"friendly_name":"Kitchen Sonos","device_class":"speaker"}}]""",
            "",
        )
        val spkCaps = AppCapabilities.from(
            ClockState(
                haConfig = HaConfig(localUrl = "http://homeassistant.local:8123", token = "tok", lastSyncEpochMs = 1L),
                haCache = speakersOnlyCache,
            )
        )
        assertTrue(spkCaps.haConnected)
        assertTrue(spkCaps.hasHaSpeakers)
        assertTrue(spkCaps.hasAnyExternalSpeaker)
        assertFalse(spkCaps.hasLights)
        assertFalse(spkCaps.hasHaSpeakerGroups)
        assertFalse(spkCaps.hasRoomPresence)

        // 3. User with Bermuda / area_id room presence sensor
        val presenceCache = HaClient.parseSyncData(
            """[{"entity_id":"sensor.bermuda_phone_area","state":"Living Room","attributes":{"friendly_name":"Phone Area","area_id":"living_room"}}]""",
            "",
        )
        assertEquals(1, presenceCache.roomPresenceSensors.size)
        val pCaps = AppCapabilities.from(
            ClockState(
                haConfig = HaConfig(localUrl = "http://homeassistant.local:8123", token = "tok", lastSyncEpochMs = 1L),
                haCache = presenceCache,
            )
        )
        assertTrue(pCaps.hasRoomPresence)
    }

    @Test
    fun widgetAlarmLabelFormatsCorrectly() {
        val dt = ZonedDateTime.of(2026, 12, 4, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        val nl = AlarmScheduler.formatWidgetAlarmLabel(dt, Locale.forLanguageTag("nl-NL"), zone)
        assertTrue("Expected Dutch Friday label, got $nl", nl.endsWith("07:00"))
    }

    @Test
    fun musicAssistantLibraryAndMultiProviderSearchParsersWork() {
        val libJson = JSONObject(
            """
            {"service_response":{"items":[
              {"name":"","uri":"library://playlist/1","media_type":"playlist","favorite":false},
              {"name":"   ","uri":"library://playlist/2","media_type":"playlist","favorite":false},
              {"name":"Morning Radio","uri":"library://radio/7","media_type":"radio","favorite":true},
              {"name":"Superdream","uri":"library://album/9","media_type":"album","version":"Deluxe","favorite":true,"artists":[{"name":"Big Wild"}]}
            ]}}
            """.trimIndent()
        )
        val lib = MusicAssistantClient.parseLibraryResponse(libJson, "playlist")
        assertEquals(2, lib.size) // blank names filtered out!
        assertEquals("Morning Radio", lib[0].title)
        assertEquals("radio", lib[0].mediaType)
        assertTrue(lib[0].subtitle.contains("★"))
        assertEquals("Superdream", lib[1].title)
        assertTrue(lib[1].subtitle.contains("Big Wild"))
        assertTrue(lib[1].subtitle.contains("Deluxe"))

        val searchJson = JSONObject(
            """
            {"service_response":{
              "radio":[{"name":"Radio 538","uri":"radiobrowser://radio/abc123","media_type":"radio"}],
              "playlists":[{"name":"Focus Flow","uri":"apple_music://playlist/pl.123","media_type":"playlist"}],
              "tracks":[{"name":"Yellow","uri":"ytmusic://track/yt123","media_type":"track","artists":[{"name":"Coldplay"}]}],
              "podcasts":[{"name":"Tech Daily","uri":"library://podcast/42","media_type":"podcast"}]
            }}
            """.trimIndent()
        )
        val results = MusicAssistantClient.parseSearchResponse(searchJson)
        assertEquals(4, results.size)
        assertTrue(results[0].subtitle.contains("RadioBrowser"))
        assertTrue(results[1].subtitle.contains("Apple Music"))
        assertTrue(results[2].subtitle.contains("YouTube Music"))
        assertTrue(results[2].subtitle.contains("Coldplay"))
        assertEquals("podcast", results[3].mediaType)

        assertEquals("radio", ClockMath.inferMusicAssistantMediaType("radiobrowser://radio/abc123"))
        assertEquals("podcast", ClockMath.inferMusicAssistantMediaType("library://podcast/42"))
        assertEquals("track", ClockMath.inferMusicAssistantMediaType("ytmusic://track/yt123"))
        assertEquals("spotify://playlist/xyz", ClockMath.toMusicAssistantMediaId("spotify:playlist:xyz"))
        assertEquals("apple_music://album/99", ClockMath.toMusicAssistantMediaId("apple_music://album/99"))
    }

    @Test
    fun musicAssistantSpeakerGroupsAndCapabilityDetectionWork() {
        val statesJson = """
            [
              {"entity_id":"media_player.kitchen_ma","state":"idle","attributes":{"friendly_name":"Kitchen","device_class":"speaker","mass_player_type":"player","group_members":["media_player.kitchen_ma","media_player.living_ma"]}},
              {"entity_id":"media_player.whole_home","state":"idle","attributes":{"friendly_name":"Whole Home","device_class":"speaker","mass_player_type":"group","group_members":["media_player.kitchen_ma","media_player.living_ma"]}}
            ]
        """.trimIndent()
        val tpl = """
            MA_ENTRY|01EXAMPLEMAENTRYID12345678
            MA_ENTS|media_player.kitchen_ma,media_player.whole_home
        """.trimIndent()

        val cache = HaClient.parseSyncData(statesJson, tpl)
        val kitchen = cache.speakers.first { it.entityId == "media_player.kitchen_ma" }
        val group = cache.speakers.first { it.entityId == "media_player.whole_home" }
        assertTrue(kitchen.isMusicAssistant)
        assertFalse("Temporarily synced MA player must not be misclassified as a speaker group", kitchen.isGroup)
        assertTrue(group.isMusicAssistant)
        assertTrue(group.isGroup)

        val caps = AppCapabilities.from(
            ClockState(
                haConfig = HaConfig(localUrl = "http://homeassistant.local:8123", token = "tok", lastSyncEpochMs = 1L),
                haCache = cache,
            )
        )
        assertTrue(caps.hasMusicAssistant)
        assertEquals(2, caps.maSpeakerCount)
        assertEquals(1, caps.maSpeakerGroupCount)
        assertTrue(caps.hasAnyMusicService)

        // Alarm with SoundSource.MUSIC_ASSISTANT + musicRadioMode round-trips cleanly
        val maAlarm = Alarm(
            soundSource = SoundSource.MUSIC_ASSISTANT,
            spotifyUri = "library://radio/7",
            spotifyTitle = "Morning Radio",
            spotifyMediaType = "radio",
            musicRadioMode = true,
            speakerType = SpeakerType.HA_SPEAKER,
            haSpeakerEntityId = "media_player.whole_home",
            haSpeakerName = "Whole Home",
            haSpeakerIsMusicAssistant = true,
        )
        assertEquals(maAlarm, Alarm.fromJson(maAlarm.toJson()))
    }

    @Test
    fun indicatorLightsAreFilteredOutWhileRealLightsRemain() {
        val statesJson = """
            [
              {"entity_id":"light.study_dimmer","state":"off","attributes":{"friendly_name":"Study Light"}},
              {"entity_id":"light.study_speaker_study_speaker_led","state":"off","attributes":{"friendly_name":"Study LED"}},
              {"entity_id":"light.voice_pe_led_ring","state":"off","attributes":{"friendly_name":"Voice PE LED Ring"}},
              {"entity_id":"light.living_led_strip","state":"off","attributes":{"friendly_name":"Living LED Strip"}},
              {"entity_id":"light.tv_ambilight","state":"off","attributes":{"friendly_name":"TV Ambilight"}},
              {"entity_id":"light.dryer_drum_light","state":"off","attributes":{"friendly_name":"Dryer Drum Light"}}
            ]
        """.trimIndent()
        val tpl = """
            AREA|study|Study|light.study_dimmer,light.study_speaker_study_speaker_led
            AREA|living|Living Room|light.living_led_strip,light.tv_ambilight,light.voice_pe_led_ring
        """.trimIndent()
        val cache = HaClient.parseSyncData(statesJson, tpl)
        val studyLights = cache.areas.first { it.areaId == "study" }.lights.map { it.entityId }
        val livingLights = cache.areas.first { it.areaId == "living" }.lights.map { it.entityId }.toSet()
        assertEquals(listOf("light.study_dimmer"), studyLights)
        assertEquals(setOf("light.living_led_strip", "light.tv_ambilight"), livingLights)
        assertTrue(cache.ungroupedLights.isEmpty())
    }

    @Test
    fun widgetFormattersDualCitiesAndStopwatchStateWork() {
        // Repeat days strip
        assertEquals("M D W D V", WidgetFormatters.formatRepeatDaysStrip(setOf(1, 2, 3, 4, 5), dutch = true))
        assertEquals("Elke dag", WidgetFormatters.formatRepeatDaysStrip((1..7).toSet(), dutch = true))
        assertEquals("Once", WidgetFormatters.formatRepeatDaysStrip(emptySet(), dutch = false))

        // Timezone offsets and daytime check
        val now = ZonedDateTime.of(2026, 12, 4, 8, 15, 0, 0, ZoneId.of("Europe/Amsterdam"))
        assertEquals("Lokaal", WidgetFormatters.formatZoneOffset("Europe/Amsterdam", now, dutch = true))
        assertEquals("-1 u", WidgetFormatters.formatZoneOffset("Europe/London", now, dutch = true))
        assertEquals("-6 h", WidgetFormatters.formatZoneOffset("America/New_York", now, dutch = false))
        assertTrue(WidgetFormatters.isDaytime("Europe/Amsterdam", now))
        assertFalse(WidgetFormatters.isDaytime("America/New_York", now)) // 02:15 -> night

        // Dual city resolution uses saved world cities and respects explicit overrides
        val (d1, d2) = WidgetFormatters.resolveDualCities(
            WidgetConfig(),
            listOf(WorldCity("Asia/Tokyo", "Tokyo")),
            ZoneId.of("Europe/Amsterdam"),
        )
        assertEquals("Europe/Amsterdam", d1.zoneId)
        assertEquals("Amsterdam", d1.cityName)
        assertEquals("Asia/Tokyo", d2.zoneId)

        val customCfg = WidgetConfig(
            style = WidgetStyle.LIGHT,
            showSeconds = true,
            city1Zone = "America/New_York",
            city1Name = "New York",
            city2Zone = "Europe/London",
            city2Name = "London",
        )
        assertEquals(customCfg, WidgetConfig.fromJson(customCfg.toJson(), WidgetKind.WORLD))
        val (c1, c2) = WidgetFormatters.resolveDualCities(customCfg, emptyList(), ZoneId.of("Europe/Amsterdam"))
        assertEquals("New York", c1.cityName)
        assertEquals("London", c2.cityName)

        // Stopwatch toggle/pause/resume + laps JSON persistence math
        val s0 = WidgetStopwatchState()
        assertEquals(0L, s0.currentElapsedMs(1000L))
        val s1 = s0.toggled(1000L)
        assertTrue(s1.running)
        assertEquals(2500L, s1.currentElapsedMs(3500L))
        val s1Lap = s1.withLap(3500L)
        assertEquals(1, s1Lap.laps.size)
        assertEquals(2500L, s1Lap.laps[0].lapMs)
        val s2 = s1Lap.toggled(3500L)
        assertFalse(s2.running)
        assertEquals(2500L, s2.currentElapsedMs(9000L))
        assertEquals(s2, WidgetStopwatchState.fromJson(s2.toJson()))
        val s3 = s2.toggled(9000L)
        assertEquals(3500L, s3.currentElapsedMs(10_000L))
        assertEquals(6500L, s3.chronometerBase(10_000L))
        val s3Lap = s3.withLap(10_000L)
        assertEquals(2, s3Lap.laps.size)
        assertEquals(1000L, s3Lap.laps[0].lapMs)
        assertEquals(3500L, s3Lap.laps[0].totalMs)
    }

    @Test
    fun haConfigLocalVsExternalUrlSafetyOrdering() {
        val cfg = HaConfig(
            localUrl = "http://homeassistant.local:8123/",
            fallbackLocalUrl = "http://10.0.0.5:8123",
            externalUrl = "https://ha.example.com/",
            token = "tok",
            lastKnownWorkingUrl = "https://ha.example.com",
        )
        assertEquals(listOf("http://homeassistant.local:8123", "http://10.0.0.5:8123"), cfg.localUrls())
        // When allowExternal = false (home-only lights/speakers), external URL must NEVER appear even if it was lastKnownWorkingUrl!
        assertEquals(
            listOf("http://homeassistant.local:8123", "http://10.0.0.5:8123"),
            cfg.candidateUrls(allowExternal = false),
        )
        // When allowExternal = true, lastKnownWorkingUrl is tried first followed by locals
        assertEquals(
            listOf("https://ha.example.com", "http://homeassistant.local:8123", "http://10.0.0.5:8123"),
            cfg.candidateUrls(allowExternal = true),
        )
        assertTrue(cfg.isExternalUrl("https://ha.example.com/"))
        assertFalse(cfg.isExternalUrl("http://homeassistant.local:8123"))
    }

    @Test
    fun skipNextOccurrenceJumpsExactlyOneAndExpiresCleanly() {
        // Friday 2026-12-04 09:00
        val friMorning = ZonedDateTime.of(2026, 12, 4, 9, 0, 0, 0, zone)
        val sat07 = ZonedDateTime.of(2026, 12, 5, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        val sun07 = ZonedDateTime.of(2026, 12, 6, 7, 0, 0, 0, zone).toInstant().toEpochMilli()

        // Daily 07:00 without skip -> Saturday 07:00
        assertEquals(sat07, AlarmScheduler.computeNextTriggerMillis(7, 0, (1..7).toSet(), friMorning, 0L))
        // Skipping Saturday 07:00 -> jumps to Sunday 07:00
        assertEquals(sun07, AlarmScheduler.computeNextTriggerMillis(7, 0, (1..7).toSet(), friMorning, sat07))

        // Weekday [Mon-Fri] alarm: on Thursday 22:00, normal next is Friday 07:00; skipping jumps to Monday 07:00
        val thuNight = ZonedDateTime.of(2026, 12, 3, 22, 0, 0, 0, zone)
        val fri07 = ZonedDateTime.of(2026, 12, 4, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        val mon07 = ZonedDateTime.of(2026, 12, 7, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(fri07, AlarmScheduler.computeNextTriggerMillis(7, 0, setOf(1, 2, 3, 4, 5), thuNight, 0L))
        assertEquals(mon07, AlarmScheduler.computeNextTriggerMillis(7, 0, setOf(1, 2, 3, 4, 5), thuNight, fri07))
    }

    @Test
    fun haButtonListenerParsesAllButtonStylesAndCustomEvents() {
        val cfg = HaButtonConfig(
            enabled = true,
            entityId = "event.bedside_button",
            singleAction = ButtonPressAction.SNOOZE,
            doubleAction = ButtonPressAction.SNOOZE_SHORT,
            longAction = ButtonPressAction.DISMISS,
        )

        // 1. HA event.* entity (single / double / long)
        val evSingle = JSONObject(
            """{"type":"event","event":{"event_type":"state_changed","data":{"entity_id":"event.bedside_button","old_state":{"state":"2026-12-04T06:00:00"},"new_state":{"state":"2026-12-04T07:00:01","attributes":{"event_type":"single_press"}}}}}"""
        )
        assertEquals(ButtonPressAction.SNOOZE, HaButtonListener.parseIncomingEvent(evSingle, "event.bedside_button", cfg))

        val evDouble = JSONObject(
            """{"type":"event","event":{"event_type":"state_changed","data":{"entity_id":"event.bedside_button","old_state":{"state":"2026-12-04T07:00:01"},"new_state":{"state":"2026-12-04T07:00:05","attributes":{"event_type":"double_press"}}}}}"""
        )
        assertEquals(ButtonPressAction.SNOOZE_SHORT, HaButtonListener.parseIncomingEvent(evDouble, "event.bedside_button", cfg))

        val evLong = JSONObject(
            """{"type":"event","event":{"event_type":"state_changed","data":{"entity_id":"event.bedside_button","old_state":{"state":"2026-12-04T07:00:05"},"new_state":{"state":"2026-12-04T07:00:10","attributes":{"event_type":"long_press"}}}}}"""
        )
        assertEquals(ButtonPressAction.DISMISS, HaButtonListener.parseIncomingEvent(evLong, "event.bedside_button", cfg))

        // Unrelated entity is ignored
        val evOther = JSONObject(
            """{"type":"event","event":{"event_type":"state_changed","data":{"entity_id":"event.other_button","old_state":{"state":"a"},"new_state":{"state":"b","attributes":{"event_type":"long_press"}}}}}"""
        )
        assertNull(HaButtonListener.parseIncomingEvent(evOther, "event.bedside_button", cfg))

        // 2. HA input_button.* timestamp change
        val evInputBtn = JSONObject(
            """{"type":"event","event":{"event_type":"state_changed","data":{"entity_id":"input_button.stop_alarm","old_state":{"state":"2026-12-03T07:00:00"},"new_state":{"state":"2026-12-04T07:00:00"}}}}"""
        )
        assertEquals(ButtonPressAction.SNOOZE, HaButtonListener.parseIncomingEvent(evInputBtn, "input_button.stop_alarm", cfg))

        // 3. Legacy sensor.*_action
        val evSensor = JSONObject(
            """{"type":"event","event":{"event_type":"state_changed","data":{"entity_id":"sensor.bedside_action","old_state":{"state":""},"new_state":{"state":"hold"}}}}"""
        )
        assertEquals(ButtonPressAction.DISMISS, HaButtonListener.parseIncomingEvent(evSensor, "sensor.bedside_action", cfg))

        // 4. Custom Node-RED / HA event hassclock_alarm_action (works even with empty watchedEntityId!)
        val evCustom = JSONObject(
            """{"type":"event","event":{"event_type":"hassclock_alarm_action","data":{"action":"dismiss"}}}"""
        )
        assertEquals(ButtonPressAction.DISMISS, HaButtonListener.parseIncomingEvent(evCustom, "", cfg))
    }

    @Test
    fun haConditionMatchingAndV5EntityDiscoveryWork() {
        assertTrue(HaClient.matchesConditionValue("Vakantie", "Vakantie, Afwezig"))
        assertTrue(HaClient.matchesConditionValue("afwezig", "Vakantie,Afwezig"))
        assertTrue(HaClient.matchesConditionValue("off", "off"))
        assertFalse(HaClient.matchesConditionValue("Normaal", "Vakantie,Afwezig"))

        val statesJson = """
            [
              {"entity_id":"person.alex","state":"home","attributes":{"friendly_name":"Alex"}},
              {"entity_id":"event.voice_button_press","state":"2026-12-04","attributes":{"friendly_name":"Voice Button"}},
              {"entity_id":"input_button.stop_alarm","state":"2026-12-04","attributes":{"friendly_name":"Stop Alarm"}},
              {"entity_id":"input_select.house_mode","state":"Normal","attributes":{"friendly_name":"House Mode"}},
              {"entity_id":"binary_sensor.workday_sensor","state":"on","attributes":{"friendly_name":"Workday"}},
              {"entity_id":"calendar.holidays","state":"off","attributes":{"friendly_name":"Holidays"}},
              {"entity_id":"input_datetime.next_alarm","state":"07:00:00","attributes":{"friendly_name":"Next Alarm"}}
            ]
        """.trimIndent()
        val cache = HaClient.parseSyncData(statesJson, "")
        assertEquals(1, cache.persons.size)
        assertEquals(2, cache.buttonEntities.size)
        assertEquals(3, cache.conditionEntities.size)
        assertEquals(1, cache.dateTimeEntities.size)
    }

    @Test
    fun backupExportExcludesSecretsByDefaultAndV5ModelsRoundTrip() {
        val alarm = Alarm(
            hour = 7,
            minute = 15,
            repeatDays = setOf(1, 2, 3, 4, 5),
            skipUntilEpochMs = 1796450400000L,
            skipConditionEntityId = "input_select.house_mode",
            skipConditionEntityName = "House Mode",
            skipConditionValue = "Vacation",
            requireNfcTagId = "04:AA:BB:CC",
            requireNfcTagName = "Bathroom",
            buttonEntityIdOverride = "event.bedside_button",
            buttonNameOverride = "Bedside",
        )
        assertEquals(alarm, Alarm.fromJson(alarm.toJson()))

        val settings = AppSettings(
            preAlarmMinutes = 30,
            personEntityId = "person.alex",
            homeOnlyExternalSpeakers = true,
            awayFallbackMode = AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE,
            awayFallbackSpotifyUri = "spotify:playlist:abc",
            awayFallbackSpotifyTitle = "Travel Wake",
            nextAlarmSyncEntityId = "input_datetime.next_alarm",
            nextAlarmWebhookUrl = "https://example.com/hook",
            buttonConfig = HaButtonConfig(
                enabled = true,
                entityId = "event.bedside_button",
                friendlyName = "Bedside",
                singleAction = ButtonPressAction.SNOOZE,
                doubleAction = ButtonPressAction.SNOOZE_SHORT,
                longAction = ButtonPressAction.DISMISS,
                controlTimers = true,
            ),
        )
        assertEquals(settings, AppSettings.fromJson(settings.toJson()))

        val state = ClockState(
            alarms = listOf(alarm),
            settings = settings,
            haConfig = HaConfig(localUrl = "http://homeassistant.local:8123", externalUrl = "https://ha.example.com", token = "SUPER_SECRET_TOKEN"),
            voiceConfig = VoiceAnnounceConfig(mode = VoiceAnnounceMode.WEBHOOK, webhookUrl = "http://10.0.0.1:1880/speak", webhookHeaderKey = "MY_SECRET_KEY"),
        )
        val safeJson = BackupManager.exportToJson(state, includeSecrets = false)
        assertFalse("Secrets must be stripped by default", safeJson.contains("SUPER_SECRET_TOKEN"))
        assertFalse("Webhook key must be stripped by default", safeJson.contains("MY_SECRET_KEY"))
        assertTrue(safeJson.contains("https://ha.example.com"))
        assertTrue(safeJson.contains("04:AA:BB:CC"))

        val fullJson = BackupManager.exportToJson(state, includeSecrets = true)
        assertTrue(fullJson.contains("SUPER_SECRET_TOKEN"))
        assertTrue(fullJson.contains("MY_SECRET_KEY"))
    }
}
