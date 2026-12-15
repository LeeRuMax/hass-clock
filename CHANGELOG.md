# Changelog

All notable changes to HassClock are documented here.

## [0.8.3] - 2026-12-16
### Improved
- **Auto-enable alarm on Save (`MainActivity.kt`):** Tapping **Save** in the alarm editor now automatically enables the alarm (`enabled = true`, clears any active *Skip next*, and enables `bedtime.wakeAlarmEnabled` for the bedtime wake-up alarm), matching standard Android alarm clock UX.

## [0.8.2] - 2026-12-14
### Changed
- **Android 16 (`targetSdk = 36`) Play Store Compliance:** Bumped `targetSdk` from `35` to `36` to satisfy Google Play's Android 16 target API requirement and added graceful `onTimeout()` handling to `WakeUpLightService`.

## [0.8.1] - 2026-12-09
### Fixed
- **Doze-resilient pre-alarm Wi-Fi & Home Assistant warmup (`NetworkWakeHelper.kt`, `AlarmScheduler.kt`, `AlarmReceiver.kt`, `HaClient.kt`, `WakeUpLightService.kt`, `AlarmService.kt`):**
  - Silently schedules a 60-second pre-warmup (`ACTION_WAKEUP_NET_WARMUP` & `ACTION_NET_WARMUP`) before HA wake-up lights and HA alarms to wake CPU + Wi-Fi (`WifiLock` + `PARTIAL_WAKE_LOCK`) and verify local Home Assistant reachability *before* the alarm fires — prevents phones sleeping off-charger in Android Doze / Samsung Sleep Mode from falsely triggering away-mode fallback.
  - Upgraded `HaClient.isLocalReachable()` with a 3-attempt Doze-wake retry loop (instead of failing on a single 2s cold probe) and added dedicated `WifiLock` / `WakeLock` guards across `WakeUpLightService`, `AlarmService`, and async *Actions on dismiss*.

## [0.8.0] - 2026-12-08
### Added
- **Full Bidirectional Bedtime Routine Sync (`protocol: 2`):**
  - Exchanges the complete `bedtime` routine configuration (schedule on/off, live effective active state including Samsung Sleep Mode `mode_id == 100`, bedtime & wake times, repeat days, wake-alarm toggle, phone sleep effects, Samsung Routines bridge toggle, HA bedtime/wake actions, and sleep sound speaker/media/timer) with [LeeRuMax/hass-clock-integration `v0.4.0+`](https://github.com/LeeRuMax/hass-clock-integration).
  - Handles inbound `set_bedtime_active` (toggle Sleep Mode directly from HA dashboards, `switch.hassclock_<name>_bedtime_mode`, or Node-RED/automations) and `update_bedtime` commands, with automatic debounced sync back to HA whenever you edit Bedtime in the app.

## [0.7.3] - 2026-12-07
### Improved
- **Live Samsung Sleep Mode detection & auto-off on alarm dismiss (`SleepModeController.kt`, `BedtimeScreen.kt`, `AlarmService.kt`, `AlarmReceiver.kt`, `ClockWidgets.kt`):**
  - Reads Samsung's public `Settings.Global.mode_id` (`100` = Sleep Mode) so the **Bedtime** screen toggle, home-screen widget, and alarm-dismiss handler always know when Samsung Sleep Mode is active (even when started from Samsung Quick Settings) and automatically send `Sleep Mode OFF` when you dismiss any alarm.
  - Upgraded the silent Samsung Routine bridge notification channel (`hassclock_samsung_routine_bridge_v2`, silent `IMPORTANCE_DEFAULT` with 8s auto-timeout) for reliable matching in Samsung Modes & Routines across One UI 7–9.
  - Added a direct **Routines** shortcut button alongside **Samsung Sleep** in the Bedtime tab and documented the 2-routine setup in `README.md`.

## [0.7.2] - 2026-12-07
### Improved
- **Local Home Assistant `/media` & non-Music-Assistant speaker playback:** `media-source://...` URIs (local HA `/media` audio files and Radio Browser items picked from `custom:hassclock-card`'s new visual Media Browser in `hass-clock-integration v0.3.2+`) now route directly through native Home Assistant `media_player.play_media` with `media_content_type: "music"` on any HA speaker (Google Cast, Sonos, ESPHome, VLC, DLNA, or Music Assistant), with immediate reliable fallback to the phone's own alarm ringtone when the speaker is set to **Phone**.
- **Smarter `update_alarm` media-source inference:** Automatically detects `media-source://`, `http(s)://`, `library://`, `radiobrowser://`, and `spotify:` URIs when edited from Home Assistant even if `sound_source` is omitted or set to `ha_media`.

## [0.7.1] - 2026-12-07
### Added
- **Delete phone timers from Home Assistant (`timer_delete`):** Handles inbound `timer_delete` commands from `custom:hassclock-timers-card` (`hass-clock-integration v0.3.1+`) and removes the matching timer on the phone.

## [0.7.0] - 2026-12-07

- **Bidirectional Companion Webhook Protocol v2 (`protocol: 2`, 100% v1 backwards-compatible):**
  - **Full Editable Alarm Sync (`alarms[]` + `update_alarm`):** Exchanges and applies every per-alarm setting between HassClock Android and [LeeRuMax/hass-clock-integration](https://github.com/LeeRuMax/hass-clock-integration) `v0.3.0` — speaker type & entity (with Music Assistant & Spotify Connect lookup), volume (5–100%) and fade-in ramp, sound source/URI/title/media type/shuffle, wake-up light toggle/duration/lights/areas/Kelvin range, snooze minutes, per-alarm pre-alarm minutes, home-only guard, HA auto-skip condition, HA on-ring / on-dismiss entity actions, and NFC tag ID.
  - **Device Settings Sync (`device_settings` + `update_settings`):** Bidirectional sync for local Do Not Disturb off on alarm, `person.*` home presence entity, and physical Home Assistant button configuration (enabled, entity, single/double/long press actions, and timer control).
  - **Timers Sync (`timers[]` + `timer_start` / `timer_pause` / `timer_cancel`):** Start, create, pause, and cancel countdown timers remotely from HA and keep `TimerService` notifications & ringing state synced with Home Assistant.
  - **World Clock Sync (`world_clocks[]` + `world_clock_add` / `world_clock_remove`):** Add validated IANA time zones and remove world clocks bidirectionally, refreshing home-screen widgets automatically.
  - **Live Stopwatch Sync (`stopwatch` + `stopwatch_action`):** Sync running state, wall-clock `started_at_ms` for smooth live ticking in HA, elapsed time, and lap splits, plus remote `start` / `pause` / `lap` / `reset` commands synced with both the in-app stopwatch and home-screen widget.
  - **Debounced Background Sync:** Local changes to timers, world clocks, stopwatch, physical button settings, person entity, and DND-off automatically trigger debounced off-UI-thread sync when a Companion Webhook is configured (zero overhead in standalone mode).
- **Documentation:** Updated README Companion Webhook setup path (`Settings -> Clock & alarm -> HA Companion Webhook`) and documented pairing with the 4 Lovelace cards in `hass-clock-integration v0.3.0`.

## [0.6.0] - 2026-12-07

- **Full 5-Language Internationalization:** Extracted all user-facing strings across every screen, dialog, activity, service, notification, home-screen widget, and widget picker preview into Android string resources for **English** (default fallback), **Nederlands (Dutch)**, **Deutsch (German)**, **Français (French)**, and **Español (Spanish)**, including locale-aware weekday labels, country names, date formatting, and pluralized relative time / voice announcements.
- **Per-App Language Support (API 26–36):** Added Android 13+ per-app language metadata (`locales_config.xml` + `LocaleManager.applicationLocales`) and an in-app **Settings → Language** picker (*System default*, *English*, *Nederlands*, *Deutsch*, *Français*, *Español*) with full backwards-compatible `Context` wrapping for Android 8–12 and backup/restore persistence.
- **Local Android DND-Off on Alarm:** Added a **Turn off Do Not Disturb on alarm** setting (enabled by default) that turns off Android Do Not Disturb when an alarm rings (when DND permission is granted), working reliably offline and without Home Assistant.
- **Bidirectional Companion Webhook Protocol (`protocol: 1`):** Upgraded webhook sync to exchange full alarm lists, ringing/snooze/dismiss/bedtime status, and remote commands (`set_time`, `set_enabled`, `skip_next`, `create_alarm`, `delete_alarm`, `snooze`, `dismiss`) across local, fallback, and external HA URLs while keeping legacy `has_alarm` / `time` / `next_alarm` fields 100% backwards-compatible.
- **Companion Home Assistant Integration Cross-Integration:** Seamless optional pairing with **[LeeRuMax/hass-clock-integration](https://github.com/LeeRuMax/hass-clock-integration)** (HACS / Marketplace integration, Lovelace card, and Home Assistant Voice Assist) while keeping all standalone/direct Android app features 100% backwards-compatible.
- **Polish & Fixes (since v0.5.2):**
  - Partial light selection indicators on collapsed rooms in the Wake-up Light picker.
  - Fixed 5-second audio preview stop timing and direct Music Assistant routing for Spotify playback on MA speakers.

## v0.5.2

- **Full non-admin Home Assistant user support:** When syncing with a non-admin Home Assistant user token (where `/api/template` returns `401 Unauthorized`), HassClock now automatically falls back to Home Assistant's non-admin WebSocket registries (`config/area_registry/list`, `config/device_registry/list`, `config/entity_registry/list`) so rooms, wake-up lights, and Music Assistant (including per-user Spotify provider filters) all discover and work identically for every family member.

## v0.5.1

- **Capability-aware Wake-up Lights:** Home Assistant sync now detects each light's `supported_color_modes` and Kelvin range (`min_color_temp_kelvin` / `max_color_temp_kelvin`, with legacy mired fallback) so mixed rooms with color bulbs, tunable white bulbs, and plain dimmers each receive the right command.
- **Color lights sunrise progression:** Color-capable lights (`rgb`, `rgbw`, `rgbww`, `hs`, `xy`) follow a smooth 5-stop sunrise color curve from deep red to warm amber (`#ff0000` → `#ff4d00` → `#ff6700` → `#ff8100` → `#ffa700`) alongside the gamma brightness ramp.
- **Configurable white color temperature range:** Tunable white lights (`color_temp`) now let you toggle color-temperature ramping on/off and pick custom start warmth (warm) and end warmth (cooler) in Kelvin (`1800–6500 K`), automatically clamped to each bulb's supported Kelvin limits.
- **More reliable Music Assistant & Spotify playback:**
  - Canonical Spotify URI normalization now also handles Music Assistant `spotify://` / `spotify--*://` URIs across phone, Spotify Connect, and bedtime playback.
  - Direct Spotify alarms on Home Assistant speakers try Spotify Connect first (with bidirectional speaker-name matching, idle-device transfer retry, and post-play volume/shuffle), and Music Assistant library playlists can automatically rescue via signed-in Spotify if Music Assistant rejects playback.
  - Improved Spotify playback on the phone (direct Smartphone Connect trigger when available, clean URI launch without deprecated `:play`, multi-step Connect polling, live speaker badge updates on the ringing screen, and `MEDIA_PLAY_FROM_SEARCH` fallback when not signed into Spotify API).
  - Separate draft state when switching between `Music (MA)` and `Spotify` in the alarm editor, plus live diagnostic feedback under **Test sound (5s)** and no duplicate Home Assistant retries on HTTP 500 errors.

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
