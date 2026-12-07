package io.github.leerumax.hassclock

import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.AppSettings
import io.github.leerumax.hassclock.model.BedtimeConfig
import io.github.leerumax.hassclock.model.HaConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class HassClockBridgeTest {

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
    fun buildPayloadIncludesAlarmsAndBackwardsCompatibleNextAlarmFields() {
        val a1 = Alarm(id = "a1", hour = 7, minute = 30, repeatDays = setOf(1, 2, 3, 4, 5), enabled = true, label = "Work")
        val a2 = Alarm(id = "a2", hour = 9, minute = 0, repeatDays = setOf(6, 7), enabled = false, label = "Weekend")
        val st = ClockState(
            alarms = listOf(a1, a2),
            bedtime = BedtimeConfig(sleepModeActiveNow = true),
            settings = AppSettings(personEntityId = "person.alex"),
        )
        val now = ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, ZoneId.of("Europe/Amsterdam"))
        val p = HassClockBridge.buildPayload(st, "ringing", activeAlarmId = "a1", deviceName = "Pixel", now = now)
        assertEquals(1, p.getInt("protocol"))
        assertEquals("ringing", p.getString("event"))
        assertEquals("person.alex", p.getString("person"))
        assertTrue(p.getBoolean("bedtime_active"))
        assertTrue(p.getBoolean("has_alarm"))
        assertEquals("07:30", p.getString("time"))
        assertEquals(2, p.getJSONArray("alarms").length())
        assertEquals("a1", p.getJSONObject("next_alarm").getString("alarm_id"))
    }

    @Test
    fun applyCommandsHandlesBidirectionalMutationsAndActions() {
        val now = ZonedDateTime.of(2026, 12, 7, 6, 0, 0, 0, ZoneId.of("Europe/Amsterdam"))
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
    fun appSettingsTurnOffDndOnAlarmDefaultsTrueAndRoundTrips() {
        assertTrue(AppSettings().turnOffDndOnAlarm)
        val j = AppSettings(turnOffDndOnAlarm = false).toJson()
        assertFalse(AppSettings.fromJson(j).turnOffDndOnAlarm)
        assertTrue(AppSettings.fromJson(JSONObject()).turnOffDndOnAlarm)
    }
}
