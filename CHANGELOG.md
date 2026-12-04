# Changelog

All notable changes to HassClock are documented here.

## v0.5.0

- External Home Assistant URL support (auto-discovered from `/api/config`), with direct phone radio streaming (`STREAM_ALARM`) and Spotify phone fallback when away from home.
- Home presence guard (`person.*` and local LAN reachability check) so wake-up lights, home speakers, voice announcements, and home routines stay local-only when away.
- Physical Home Assistant button control for snooze, short 5-minute snooze, dismiss, and timers via an on-demand `/api/websocket` listener (`event.*`, `input_button.*`, `sensor.*_action`, and custom `hassclock_alarm_action` event).
- Pre-alarm quiet notification (15/30/60 minutes before alarm/wake-up light) with 1-tap Skip, plus 1-tap Skip next / Restore on repeating alarm cards.
- 5-second audio and speaker preview button inside the alarm editor.
- Auto-skip alarms based on any Home Assistant `input_select.*`, `input_boolean.*`, `calendar.*`, or `binary_sensor.*` state.
- NFC tag anti-oversleep dismiss challenge with a 5-second hold emergency bypass.
- Direct next-alarm sync to Home Assistant `input_datetime.*` helpers and/or webhooks.
- JSON backup and restore via Android's Storage Access Framework (tokens excluded by default).
- Complete 8-widget suite (Digital pill, Stacked, Analog, Alarm toggle, Clock bar + Sleep, Dual digital / World, Dual analog day/night, and interactive Stopwatch) with live previews and style customization.
- Authentic Home Assistant dark and light UI in English and Dutch, Music Assistant library/search, direct Spotify OAuth PKCE & Spotify Connect, room wake-up lights, bedtime ZenRule + Samsung Routines bridge, and timer voice announcements.
