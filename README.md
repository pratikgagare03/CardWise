# CardWise

CardWise is a personal card-spend and rewards tracker. The Android app imports
card alerts, tracks statement cycles and estimated rewards, supports transaction
review, and provides a home-screen widget. A separate browser tracker is also
included.

## Project layout

- `android/` — Kotlin Android app and unit tests.
- `tracker.html`, `engine.js`, and `index.html` — browser-based tracker.
- `claude_help artifacts/Code.gs` — Apps Script Gmail-feed backend.
- `AGENTS.md` — project architecture and coding guidance.
- `AUTH_SETUP.md` — OAuth and Apps Script setup.

## Build and test

From `android/`:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Google sign-in and the optional Gmail feed require local OAuth and Apps Script
configuration. Follow [AUTH_SETUP.md](AUTH_SETUP.md); keep deployment-specific
values and credentials out of commits.