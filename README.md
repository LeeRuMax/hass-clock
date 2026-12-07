# HassClock

A local-first Android alarm clock built for Home Assistant.

HassClock combines everyday alarm, timer, world clock, stopwatch, and bedtime tools with native Home Assistant control. It talks directly to your Home Assistant instance over your local network (with an optional external URL for away-from-home music and state checks), with no cloud relay, no analytics, and no Node-RED required.

> **Companion Home Assistant Integration & 4 Lovelace Cards:** Want full bidirectional alarm settings sync, physical button & DND sync, timers, world clock, stopwatch, native HA entities, 4 dedicated Lovelace dashboard cards, and Home Assistant Voice Assist control (`"Set my alarm to 07:00"`)? Pair HassClock with the optional **[HassClock Home Assistant Integration (HACS / Marketplace)](https://github.com/LeeRuMax/hass-clock-integration)**.
>
> **100% Backwards-Compatible:** The HA integration is completely optional. All standalone and direct features (direct HA REST/WebSocket control, Music Assistant, direct Spotify, wake-up lights, `input_datetime` / webhook sync, physical buttons, NFC, bedtime, and widgets) continue to work out of the box with zero custom components installed on Home Assistant.

> Note: This app is a vibecoded (AI-assisted) personal project built for daily use and shared under the MIT license. The code is open for anyone to inspect, build from source, fork, or improve via pull requests.

## How HassClock Works

Choose the setup that fits your home — every mode is first-class and you can upgrade or switch at any time:

| Mode | What You Need | What You Get |
| :--- | :--- | :--- |
| **Android App Standalone** | This Android app (optional HA Long-Lived Access Token) | Full local alarm clock, timers, world clock, stopwatch, bedtime ZenRule, 8 home-screen widgets, local DND-off on alarm, plus direct HA speakers, Music Assistant, direct Spotify, wake-up lights, auto-skip helpers, physical HA buttons, NFC dismiss, and `input_datetime` / webhook sync. **Zero HA custom integration required.** |
| **HA Integration Standalone** | [HassClock HA Integration](https://github.com/LeeRuMax/hass-clock-integration) (HACS) | Server-side HA alarm entities, 4 dedicated Lovelace cards (Alarms, Timers, World Clock, Stopwatch), Home Assistant Voice Assist intents, and HA automations — even without the Android app. |
| **App + HA Integration Paired (Recommended)** | This Android app + [HassClock HA Integration](https://github.com/LeeRuMax/hass-clock-integration) | Everything above **plus full bidirectional sync (`protocol: 2`, 100% v1 backwards-compatible)** over a Companion Webhook: edit every alarm setting (speaker, volume & fade-in, Music Assistant/Spotify sound, wake-up light & Kelvin curve, snooze, pre-alarm, skip conditions, HA ring/dismiss routines), sync physical HA button & DND settings, and control timers, world clocks, and the live stopwatch from the 4 Lovelace cards or HA Voice Assist — while keeping reliable on-phone fallback ringing, NFC dismiss, local DND-off, and bedtime ZenRule. |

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
- Optional automatic local Android Do Not Disturb off when an alarm rings (works offline and without Home Assistant).
- 5-second audio and speaker preview button inside the alarm editor.

### Smart skip, home presence, NFC, and physical buttons
- Pre-alarm quiet notification (15, 30, or 60 minutes before the alarm and before wake-up light) with a 1-tap Skip button, plus a Skip next toggle on repeating alarm cards.
- Auto-skip via any Home Assistant `input_select.*`, `input_boolean.*`, `calendar.*`, or `binary_sensor.*` state (for example, skipping work alarms when a house mode helper is set to `Vacation` or `Away`).
- Home presence guard (`person.*` and local LAN reachability check): keeps wake-up lights, home speakers, and home routines from firing while you are away. Away from home, the app can stream Music Assistant radio stations directly on your phone (`STREAM_ALARM`), open Spotify on your phone, or fall back to the phone alarm ringtone.
- Physical Home Assistant button control for snooze, short 5-minute snooze, dismiss, and ringing timers. Opens a lightweight WebSocket connection to `/api/websocket` only while an alarm or timer is actively ringing (zero idle background drain). Works with HA `event.*` entities (Zigbee2MQTT v2, ZHA, Matter, Hue, Voice PE, ESPHome), `input_button.*`, `sensor.*_action`, and a custom `hassclock_alarm_action` HA event.
- NFC tag dismiss challenge: scan any NFC tag in the alarm editor to require tapping that tag to turn off the alarm. Includes a 5-second press-and-hold emergency stop so you are never stuck when traveling without the tag.
- Direct next-alarm sync to any Home Assistant `input_datetime.*` helper and/or custom webhook, plus full bidirectional `protocol: 2` Companion Webhook sync (alarms, full per-alarm settings, physical button & DND device settings, timers, world clock, and stopwatch) when paired with [HassClock HA Integration](https://github.com/LeeRuMax/hass-clock-integration) (`v0.3.0+`).

### Timers, world clock, stopwatch, bedtime, widgets, and languages
- Multiple countdown timers with optional Home Assistant voice announcements via Assist Satellite (`assist_satellite.announce`), HA TTS (`tts.speak`, with optional room-presence sensor such as Bermuda or ESPresense), or a local webhook.
- World clock with searchable cities and timezone offsets, plus a persistent stopwatch with lap and split times synced with the stopwatch widget.
- Bedtime and sleep mode with a 24-hour circular schedule slider, Android 15+ native Bedtime ZenRule (`AutomaticZenRule` + `ZenDeviceEffects` for DND, grayscale, dark mode, dim wallpaper, and AOD suppression), a silent notification bridge for Samsung Modes & Routines, and optional HA bedtime/wake actions.
- 8 home screen widgets matching Google Clock and Samsung Clock layouts: Digital pill (2x2), Stacked (2x2), Analog (2x2), Alarm toggle card (4x1), Clock bar + Sleep toggle (4x1), Dual digital / World clock (4x2), Dual analog day/night (4x2), and interactive Stopwatch (2x2), all with live widget picker previews and customizable styles.
- JSON backup and restore via Android's document picker (tokens are excluded by default unless you opt in).
- **5 supported languages:** English (default), Nederlands (Dutch), Deutsch (German), Français (French), and Español (Spanish) across all screens, dialogs, notifications, and widgets. Supports **Android 13+ Per-App Language** (`Settings -> Apps -> HassClock -> Language`) as well as an **in-app Language picker** (`Settings -> Clock & alarm -> Language`) on every supported Android version (API 26–36), styled with Home Assistant's dark and light design tokens.

## Installation

Requires Android 8.0 (API 26) or newer.

> **iOS?** HassClock is currently Android-only because the author does not have an Apple Developer account. Because the app talks directly to standard Home Assistant REST and WebSocket APIs, an iOS port is very doable, and anyone with an Apple Developer account is welcome to fork the project or build an iOS version.

### Option 1: Obtainium (recommended for automatic updates)
1. Install [Obtainium](https://github.com/ImranR98/Obtainium).
2. Add a new app with source URL `https://github.com/LeeRuMax/hass-clock`.
3. Install the latest signed release APK.

### Option 2: Direct APK download
Download the latest `hass-clock-v*.apk` from [GitHub Releases](https://github.com/LeeRuMax/hass-clock/releases) and install it on your phone.

## Home Assistant setup

### Direct setup (no custom HA integration needed)
1. In Home Assistant, go to your profile -> **Security** -> **Long-Lived Access Tokens** and create a token for HassClock (works with both admin and non-admin HA users).
2. Open HassClock -> **Settings** -> **Home Assistant**, enter your local URL (or tap **Scan** to discover it via mDNS) and paste the token.
3. Tap **Sync**. HassClock automatically discovers your areas, lights, speakers, Music Assistant players, routines, persons, buttons, condition helpers, and `input_datetime` entities, and fills in your external URL from HA if configured.
4. Features that do not apply to your setup (for example, if you do not run Music Assistant or have no Assist Satellites) stay out of the way automatically.

### Optional: Pair with the HassClock Home Assistant Integration (bidirectional + 4 Lovelace cards + HA Voice)
1. Install **[HassClock Integration](https://github.com/LeeRuMax/hass-clock-integration)** (`v0.3.0+`) via HACS / Home Assistant Marketplace and copy the Companion Webhook URL (or webhook ID) it provides.
2. Paste that webhook URL/ID into HassClock -> **Settings -> Clock & alarm -> HA Companion Webhook**.
3. HassClock automatically exchanges bidirectional `protocol: 2` payloads (100% backwards-compatible with `protocol: 1`) so every change made from the 4 Lovelace cards (Alarms, Timers, World Clock, Stopwatch) or HA Voice Assist syncs directly to your phone — including full alarm settings, physical button & DND settings, countdown timers, world clocks, and the live stopwatch — while your phone pushes alarm changes, ringing, snooze, dismiss, bedtime, timer, world clock, and stopwatch updates back to Home Assistant.

### Optional: Physical Zigbee buttons
- **Zigbee2MQTT v2:** enable `homeassistant.experimental_event_entities: true` in Zigbee2MQTT, restart Z2M, and tap **Sync** in HassClock. Your buttons appear under **Settings -> Physical HA button** with separate actions for single press, double press, and long press.
- **ZHA / Matter / Hue / Voice PE:** `event.*` button entities are discovered automatically.
- **HA automations:** you can also fire a custom Home Assistant event named `hassclock_alarm_action` with data `{"action": "snooze"}`, `{"action": "snooze_short"}`, or `{"action": "dismiss"}`.

### Optional: Direct Spotify (without Music Assistant)
1. Create an app in the [Spotify Developer Dashboard](https://developer.spotify.com/dashboard).
2. Add `hassclock://spotify-callback` as a Redirect URI.
3. Paste the Client ID under **Settings -> Spotify Direct** and tap **Sign in with Spotify**.

### Optional: Samsung Modes & Routines (native Samsung Sleep Mode)
Samsung locks direct third-party toggling of **Sleep Mode** (`com.samsung.android.app.routines`) behind `signature|privileged` system permissions. HassClock works around this cleanly with zero root or hacks:
- HassClock reads Samsung's active mode (`Settings.Global.mode_id == 100`) so the **Sleep Mode** button at the top of the **Bedtime** tab, home-screen widget, and alarm-dismiss logic always stay in sync with Samsung Sleep Mode — even when toggled from Samsung Quick Settings.
- Whenever you toggle Sleep Mode in HassClock (via the top **Bedtime** button, your schedule, the widget, or dismissing any alarm while Samsung Sleep Mode is active), HassClock posts a silent, auto-expiring notification (`Sleep Mode ON` / `Sleep Mode OFF`) when **Send routine notification** is enabled under **Bedtime -> Samsung Modes & Routines**.

To make Samsung's native **Sleep Mode** (including Eye Comfort Shield, Power Saving, App Restrictions, and Galaxy Watch sync) switch automatically, set up these quick routines once in **Settings -> Modes and Routines -> Routines** (or tap **Open Routines** in HassClock's Bedtime tab):

1. **Routine 1 — Turn Samsung Sleep Mode ON:**
   - **If:** **Notification received** *(grant Modes and Routines Notification Access when prompted)* -> App: **HassClock** -> **Notification with specific keywords**: `Sleep Mode ON`
   - **Then:** **Modes** -> **Turn on mode** -> **Sleep**
2. **Routine 2 — Turn Samsung Sleep Mode OFF** *(Samsung Routines does not offer a direct "Turn off mode" action, so pick either built-in workaround)*:
   - **Option A — Empty `Awake` Mode (100% silent, works while locked):** In **Modes**, tap **Add mode**, name it **Awake** (leave all settings empty). In **Routines**, create a routine: **If** **Notification received** from **HassClock** (`Sleep Mode OFF`) -> **Then** **Modes** -> **Turn on mode** -> **Awake**. Result: **Sleep Mode** exits immediately (restoring all settings and app restrictions); `Awake` stays active with zero settings changed (note: One UI ignores Mode auto-off Duration when triggered from a Routine, so a small mode icon remains in the status bar).
   - **Option B — Bixby command (returns to no active mode / no icon):** Create a Routine: **If** **Notification received** from **HassClock** (`Sleep Mode OFF`) -> **Then** **Bixby** -> **Ask Bixby**: `Turn off Sleep mode` *(may require unlocked screen depending on Bixby settings)*.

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
