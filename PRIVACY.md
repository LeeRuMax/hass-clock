# Privacy Policy for HassClock

Last updated: December 4, 2026

HassClock is an open-source, local-first Android alarm clock for Home Assistant (`io.github.leerumax.hassclock`).

## Data collection and sharing

HassClock does not collect, store on external servers, sell, or share any personal data. The app contains no ads, no analytics, and no third-party crash reporters.

## Data stored on your device

All alarms, timers, world cities, bedtime preferences, Home Assistant URLs, Long-Lived Access Tokens, and optional Spotify OAuth tokens are stored strictly locally on your device in private app storage (`android:allowBackup="false"`).

If you use the optional JSON export feature, the backup file is saved only to the location you choose, and secret tokens are excluded by default unless you explicitly turn on "Include tokens".

## Network connections

HassClock only sends network requests to endpoints you configure or opt into:

- Your configured Home Assistant server URL(s) (local LAN and optional external URL) to sync rooms, lights, speakers, routines, presence, buttons, and next-alarm helpers.
- Spotify Web API (`accounts.spotify.com` and `api.spotify.com`), only if you explicitly sign in with Spotify Direct.
- RadioBrowser public directory API (`api.radio-browser.info`), only when resolving a Music Assistant radio station to stream directly on your phone.
- Optional user-configured webhook URLs for timer announcements or next-alarm sync.

## Permissions

- Exact alarms (`SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM`) and full-screen intent (`USE_FULL_SCREEN_INTENT`): required to ring alarms accurately and wake the lock screen when an alarm triggers.
- Notifications (`POST_NOTIFICATIONS`) and Do Not Disturb access (`ACCESS_NOTIFICATION_POLICY`): required for alarm/timer notifications and optional Bedtime Sleep Mode.
- NFC (`NFC`): optional, used only if you register an NFC tag to dismiss an alarm.

## Contact

For privacy questions or issues, please open an issue at https://github.com/LeeRuMax/hass-clock/issues.
