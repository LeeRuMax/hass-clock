# HassClock

A local-first Android alarm clock built for Home Assistant.

HassClock combines everyday alarm, timer, world clock, stopwatch, and bedtime tools with native Home Assistant control. It talks directly to your Home Assistant instance over your local network (with an optional external URL for away-from-home music and state checks), with no cloud relay, no analytics, and no Node-RED required.

> Note: This app is a vibecoded (AI-assisted) personal project built for daily use and shared under the MIT license. The code is open for anyone to inspect, build from source, fork, or improve via pull requests.

## Screenshots

| Alarms | Sound & wake-up light | Smart skip & NFC | Physical HA buttons |
| :---: | :---: | :---: | :---: |
| ![Alarms](docs/screenshots/alarms.png) | ![Wake-up light](docs/screenshots/wake-up-light.png) | ![Smart skip and NFC](docs/screenshots/smart-skip.png) | ![Physical HA button settings](docs/screenshots/physical-button.png) |

## What it does

### Alarms and wake-up light
- Play alarms on your phone, any Home Assistant speaker or speaker group (Music Assistant, Sonos, Google Cast, ESPHome, native HA `media_player` groups), or a direct Spotify Connect device.
- Automatic 12-second playback watchdog: if an external speaker, stream, or music service fails to start, the phone alarm tone takes over so you do not oversleep.
- Music Assistant library browser and cross-provider search (playlists, radio stations, albums, tracks, artists, podcasts) with shuffle and radio mode.
- Direct Spotify integration via OAuth 2.0 PKCE (`hassclock://spotify-callback`) if you want Spotify without Music Assistant.
- Room wake-up light: discovers your Home Assistant areas and `light.*` entities (filtering out speaker indicator LEDs) and ramps brightness with a 5-stop sunrise RGB curve for color lights (`#ff0000` to `#ffa700`) and a toggleable warm-to-cool Kelvin range (`1800–6500 K`, clamped per bulb) for tunable white lights over 5 to 30 minutes before the alarm.
- Trigger Home Assistant `scene.*`, `script.*`, or `input_boolean.*` actions when an alarm rings or is dismissed.
- 5-second audio and speaker preview button inside the alarm editor.

### Smart skip, home presence, NFC, and physical buttons
- Pre-alarm quiet notification (15, 30, or 60 minutes before the alarm and before wake-up light) with a 1-tap Skip button, plus a Skip next toggle on repeating alarm cards.
- Auto-skip via any Home Assistant `input_select.*`, `input_boolean.*`, `calendar.*`, or `binary_sensor.*` state (for example, skipping work alarms when a house mode helper is set to `Vacation` or `Away`).
- Home presence guard (`person.*` and local LAN reachability check): keeps wake-up lights, home speakers, and home routines from firing while you are away. Away from home, the app can stream Music Assistant radio stations directly on your phone (`STREAM_ALARM`), open Spotify on your phone, or fall back to the phone alarm ringtone.
- Physical Home Assistant button control for snooze, short 5-minute snooze, dismiss, and ringing timers. Opens a lightweight WebSocket connection to `/api/websocket` only while an alarm or timer is actively ringing (zero idle background drain). Works with HA `event.*` entities (Zigbee2MQTT v2, ZHA, Matter, Hue, Voice PE, ESPHome), `input_button.*`, `sensor.*_action`, and a custom `hassclock_alarm_action` HA event.
- NFC tag dismiss challenge: scan any NFC tag in the alarm editor to require tapping that tag to turn off the alarm. Includes a 5-second press-and-hold emergency stop so you are never stuck when traveling without the tag.
- Direct next-alarm sync to any Home Assistant `input_datetime.*` helper and/or custom webhook.

### Timers, world clock, stopwatch, bedtime, and widgets
- Multiple countdown timers with optional Home Assistant voice announcements via Assist Satellite (`assist_satellite.announce`), HA TTS (`tts.speak`, with optional room-presence sensor such as Bermuda or ESPresense), or a local webhook.
- World clock with searchable cities and timezone offsets, plus a persistent stopwatch with lap and split times synced with the stopwatch widget.
- Bedtime and sleep mode with a 24-hour circular schedule slider, Android 15+ native Bedtime ZenRule (`AutomaticZenRule` + `ZenDeviceEffects` for DND, grayscale, dark mode, dim wallpaper, and AOD suppression), a silent notification bridge for Samsung Modes & Routines, and optional HA bedtime/wake actions.
- 8 home screen widgets matching Google Clock and Samsung Clock layouts: Digital pill (2x2), Stacked (2x2), Analog (2x2), Alarm toggle card (4x1), Clock bar + Sleep toggle (4x1), Dual digital / World clock (4x2), Dual analog day/night (4x2), and interactive Stopwatch (2x2), all with live widget picker previews and customizable styles.
- JSON backup and restore via Android's document picker (tokens are excluded by default unless you opt in).
- English and Dutch UI, following Home Assistant's dark and light design tokens.

## Installation

Requires Android 10 (API 29) or newer.

> **iOS?** HassClock is currently Android-only because the author does not have an Apple Developer account. Because the app talks directly to standard Home Assistant REST and WebSocket APIs, an iOS port is very doable, and anyone with an Apple Developer account is welcome to fork the project or build an iOS version.

### Option 1: Obtainium (recommended for automatic updates)
1. Install [Obtainium](https://github.com/ImranR98/Obtainium).
2. Add a new app with source URL `https://github.com/LeeRuMax/hass-clock`.
3. Install the latest signed release APK.

### Option 2: Direct APK download
Download the latest `hass-clock-v*.apk` from [GitHub Releases](https://github.com/LeeRuMax/hass-clock/releases) and install it on your phone.

## Home Assistant setup

1. In Home Assistant, go to your profile -> **Security** -> **Long-Lived Access Tokens** and create a token for HassClock.
2. Open HassClock -> **Settings** -> **Home Assistant**, enter your local URL (or tap **Scan** to discover it via mDNS) and paste the token.
3. Tap **Sync**. HassClock automatically discovers your areas, lights, speakers, Music Assistant players, routines, persons, buttons, condition helpers, and `input_datetime` entities, and fills in your external URL from HA if configured.
4. Features that do not apply to your setup (for example, if you do not run Music Assistant or have no Assist Satellites) stay out of the way automatically.

### Optional: Physical Zigbee buttons
- **Zigbee2MQTT v2:** enable `homeassistant.experimental_event_entities: true` in Zigbee2MQTT, restart Z2M, and tap **Sync** in HassClock. Your buttons appear under **Settings -> Physical HA button** with separate actions for single press, double press, and long press.
- **ZHA / Matter / Hue / Voice PE:** `event.*` button entities are discovered automatically.
- **HA automations:** you can also fire a custom Home Assistant event named `hassclock_alarm_action` with data `{"action": "snooze"}`, `{"action": "snooze_short"}`, or `{"action": "dismiss"}`.

### Optional: Direct Spotify (without Music Assistant)
1. Create an app in the [Spotify Developer Dashboard](https://developer.spotify.com/dashboard).
2. Add `hassclock://spotify-callback` as a Redirect URI.
3. Paste the Client ID under **Settings -> Spotify Direct** and tap **Sign in with Spotify**.

## Privacy

- All configuration and tokens stay on your device in private app storage (`android:allowBackup="false"`).
- No analytics, crash reporters, ads, or third-party relays.
- Network requests go only to your configured Home Assistant URL(s), Spotify API (only if you sign in), and RadioBrowser API (only when streaming a Music Assistant radio station directly on your phone).

## Build from source

Requirements: JDK 17 and Android SDK 36 (`compileSdk = 36`, `targetSdk = 35`).

```bash
./gradlew testDebugUnitTest assembleDebug
```

For a signed release build:

```bash
./gradlew testDebugUnitTest assembleRelease \
  -PhassClockKeystore=/path/to/release.keystore \
  -PhassClockPasswordFile=/path/to/password
```

## License

MIT. See [LICENSE](LICENSE).
