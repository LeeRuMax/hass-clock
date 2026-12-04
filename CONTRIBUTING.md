# Contributing to HassClock

Pull requests and issues are welcome!

## Development Setup

- Android SDK 36 (JDK 17)
- Run unit tests and debug APK build:

```bash
./gradlew testDebugUnitTest assembleDebug
```

## Guidelines

- Keep the app **local-first**: no cloud relays, analytics, or external tracking.
- Never commit personal Home Assistant URLs, access tokens, or signing keystores.
- Add JUnit tests in `app/src/test/` for scheduling, Home Assistant parsing, and state logic.
