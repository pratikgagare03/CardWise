# Smart Expenses — guide for coding agents

## What this project is

Smart Expenses is primarily an Android app for tracking card transactions,
statement-cycle rewards, card bills, and fee-waiver progress. The production app
is under `android/`. It uses Kotlin, Jetpack Compose, Room, DataStore, Hilt, and
WorkManager.

Other top-level resources:

- `tracker.html` and `engine.js` are a separate browser-based tracker. Treat them
  as a distinct implementation; Android changes do not automatically apply to it.
- `claude_help artifacts/` contains the Google Apps Script Gmail-feed backend.
- `AUTH_SETUP.md` describes OAuth and Apps Script setup. Follow it when changing
  the authentication/feed integration.

Treat source code as the final authority if this guide becomes stale. Inspect the
relevant implementation and tests before making changes.

## App features

- Google sign-in gates access to the app and Gmail alert sync.
- The Summary screen shows current statement-cycle totals, browsable past
  statement months, built-in and custom card panels, yearly fee-waiver progress,
  and salary-versus-bill cash flow.
- The Compare screen estimates rewards for a payment type and amount.
- The Pending screen supports reviewing uncertain categories, possible
  duplicates, and refund/reversal/decline alerts.
- Transactions can arrive through live SMS, inbox backfill, the optional
  authenticated Gmail feed for mapped add-on cards and Kotak 811 primary
  transactions, or manual entry.
- Settings cover salary and due-day preferences, tracked/custom cards, annual
  fee and waiver details, Gmail sync, and encrypted Google Drive backup/restore.
- The Android home-screen widget shows the cashback total, card cap context,
  quick Compare/refresh actions, pending items, and Kotak last.
- Notifications surface new spends, category confirmation, possible duplicates,
  and transaction alerts.

## Architecture and data flow

```text
Compose UI
  -> HomeViewModel
  -> TransactionRepository
     -> TransactionDao / Room
     -> ConfigStore / DataStore
     -> CashbackEngine (pure Kotlin rules and summaries)

SMS receiver / workers / notification actions
  -> TransactionRepository
  -> database flows update the UI and widget
```

`HomeViewModel` combines transaction, bill, alert, configuration, and selected
month flows into UI state. Keep presentation logic in the UI layer and reusable
reward, cycle, and summary calculations in the Android-independent engine.

### Input processing

- `SmsReceiver` handles new SMS. `InboxBackfillWorker` scans inbox history after
  permission is granted and on app/card setup.
- `SmsParser.parseSmsBlock` returns typed results for spends, refunds/declines,
  bill-due notices, bill payments, or parse failures. Parsing is pure Kotlin and
  should stay independently testable.
- `TransactionRepository` resolves card numbers (including configured
  add-ons), categorizes merchants, deduplicates inserts, and coordinates
  persistence, notifications, and widget refreshes.
- Category corrections are remembered by normalized merchant key in
  `ConfigStore`.
- `AuthRepository` exchanges a foreground-verified Google ID token for a
  per-device Apps Script session. The session token is encrypted with Android
  Keystore; Apps Script stores only its hash, supports revocation, and renews
  its 90-day idle expiry on feed requests. `EmailSyncWorker` uses this session
  for background sync without interactive credential UI. Imported message IDs
  and transaction duplicate checks make retries idempotent. Gmail may import
  mapped add-on cards and the configured Kotak 811 primary card, whose email
  alerts fill in purchases that may not arrive by SMS.
- Matching SMS/email events should merge when their amount, date, merchant, and
  available time/balance identify the same purchase. Same-amount events with
  different valid times stay separate and use the existing possible-duplicate
  notification for confirmation. Email-only primary-card rows from earlier
  syncs remain excluded from reward, review, and comparison calculations,
  except for the explicitly Gmail-enabled Kotak 811 card.
- Bill due/payment events update `card_bills`; backfill replays them oldest to
  newest so payments apply to the bill that existed at that time.

## Important business rules

- `CashbackEngine.kt` is the Android app's source of truth for card cycles,
  category classification, cashback/reward estimates, comparisons, fee waivers,
  duplicate detection, and salary cash-flow calculations.
- Built-in cards are Airtel Axis, HSBC Live+, and Axis Supermoney. Additional
  cards use `CustomCardDef`.
- Custom reward points must remain distinct from cash. Cards with
  `rewardsArePoints = true` may show their estimate in the card panel, but must
  remain excluded from cash totals in both `MainActivity.kt` and
  `WidgetUpdater.kt`. The HDFC Tata Neu Plus preset estimates 1% base NeuCoins
  and 2% for Tanishq. Issuer terms provide 2% on eligible partner Tata Brand
  non-EMI spends, 1% on other non-UPI spends, and up to 1% on eligible UPI
  spends (capped at 500 NeuCoins/month); the current custom model does not
  recognize all partner brands or distinguish the UPI rates.
- The SBI BPCL Octane preset tracks BPCL fuel reward points separately from
  their rupee value and from the surcharge waiver. The POS waiver is capped per
  statement cycle and per transaction; RuPay UPI does not qualify, and GST on
  the surcharge remains payable.
- Airtel Axis terms describe 1% base cashback on eligible spends and round
  cashback down per transaction; they do not state a blanket ₹100 minimum.
  Thus a sub-₹100 base transaction can earn ₹0 because of rounding, not because
  it is categorically ineligible. Axis Supermoney terms separately exclude all
  transactions below ₹100.
- Statement-cycle boundaries are calculated by `cycleOf`; custom debit cards
  may use calendar months. Prefer the engine helpers over duplicating date logic.
- Airtel Axis UPI payments earn 1% base cashback; Compare must use the same
  remaining-cap logic as other base-spend transactions.
- Duplicate imports may be held out of reward totals until resolved. Respect
  `reviewStatus` when adding queries or summary calculations.
- Do not merge same-source SMS/manual purchases solely because card, amount,
  merchant, and date match when both have valid but different transaction
  times. HDFC custom-card SMS timestamps can put the day-of-month immediately
  before the clock time; parse the actual clock portion and repair both invalid
  and date-prefixed legacy times during a matching re-import.
- Keep review reasons distinct: category review asks for a merchant
  classification; duplicate review asks whether matching alerts are one charge
  or two successful purchases.
- Transactions before 2026-11-01 remain stored as history but must not affect
  Compare results or cap-room estimates, and must not appear in transaction review.
- On Summary, keep the salary cash-flow tile immediately after the cashback
  total and before the built-in card panels.
- Unknown merchant categories are reviewable; confirmed corrections teach the
  merchant-memory map. Preserve this behavior when changing categorization.
- The app requests SMS and (Android 13+) notification permissions at runtime.
  Keep permission-dependent work guarded and explain new permissions in the UI.

## Source map

App source paths in this table are relative to
`android/app/src/main/java/in/pratik/smartexpenses/`; build and test paths are
relative to the repository root.

| Area | Important files |
| --- | --- |
| Android startup and navigation | `SmartExpensesApp.kt`, `ui/MainActivity.kt`, `android/app/src/main/AndroidManifest.xml` |
| Screen state and UI | `ui/HomeViewModel.kt`, `ui/CardSummaryScreens.kt`, `ui/CompareScreen.kt`, `ui/UnconfirmedScreen.kt`, `ui/SettingsScreen.kt`, `ui/AddTransactionDialog.kt`, `ui/Components.kt` |
| Reward engine and parsing | `engine/CashbackEngine.kt`, `engine/SmsParser.kt` |
| Persistence and repository | `data/AppDatabase.kt`, `data/TransactionEntity.kt`, `data/AlertEntity.kt`, `data/CardBillEntity.kt`, `data/EmailImportEntity.kt`, `data/TransactionDao.kt`, `data/TransactionRepository.kt`, `data/ConfigStore.kt` |
| Dependency injection / schema migrations | `di/AppModule.kt` |
| SMS, backfill, Gmail, Drive workers | `receiver/SmsReceiver.kt`, `receiver/InboxBackfillWorker.kt`, `receiver/EmailSyncWorker.kt`, `receiver/DriveBackupWorker.kt` |
| Authentication and network | `auth/GoogleAuthManager.kt`, `auth/AuthRepository.kt`, `auth/AuthState.kt`, `network/AuthApiClient.kt` |
| Backup, notification, widget | `backup/DriveBackupManager.kt`, `notification/CategoryNotification.kt`, `notification/NotificationActionReceiver.kt`, `widget/CashbackWidgetProvider.kt`, `widget/WidgetUpdater.kt` |
| Build and dependencies | `android/app/build.gradle.kts`, `android/gradle/libs.versions.toml` |
| Android unit tests | `android/app/src/test/java/in/pratik/smartexpenses/engine/CashbackAndParserTest.kt`, `android/app/src/test/java/in/pratik/smartexpenses/network/AuthApiClientTest.kt` |

## Change guidance

- For reward, cycle, comparison, or fee-waiver changes, update the engine and
  add focused JVM unit tests. Keep the engine free of Android dependencies.
- For parser changes, add representative SMS/email text cases and cover
  malformed or excluded messages.
- For a persisted field or table change, update Room entities/DAO, increment
  `AppDatabase`'s version, add a forward migration in `di/AppModule.kt`, and
  update Drive backup serialization and restore in `DriveBackupManager.kt`.
  Never replace migration history with destructive database recreation.
- For new configuration, update the model in `CashbackEngine.kt`, its
  DataStore encoding/decoding in `ConfigStore.kt`, and the corresponding UI.
- For summary/widget totals, preserve the distinction between cash rewards and
  points; check both the app total and widget total.
- Prefer existing repository, parsing, summary, and formatting helpers over
  duplicating their logic in screens, workers, or widgets.
- Do not commit credentials, ID tokens, passwords, or real user data. The Web
  OAuth client ID is supplied at build time as `GOOGLE_WEB_CLIENT_ID` or
  `-PgoogleWebClientId`; do not hardcode it. See `AUTH_SETUP.md`.
- Keep changes focused and preserve existing behavior unless a task explicitly
  asks to change it.

## Build and test

Run from `android/`:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

The OAuth Web client ID is not required to compile, but Google sign-in requires
it to be configured. Add or run the narrowest relevant unit test before the full
suite when practical.

For a debug APK that must support Google sign-in, pass the Web OAuth client ID
as a Gradle property. Run a clean build when the value changes: Kotlin can inline
the generated `BuildConfig` constant, so an incremental build may keep compiling
against the previous empty value even after the generated Java file is updated.

```sh
./gradlew clean :app:assembleDebug -PgoogleWebClientId=<WEB_OAUTH_CLIENT_ID>
```

Install on a connected device with:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Known test-suite issue observed on 2026-12-01: the test
`auto categorization maps food hotels utilities and excluded online shopping`
expects `DINING` for `ZOMATO CYBS`, while the current engine returns `FOOD`.
Check the current category model and migration before changing either side; this
is separate from NeuCoins display.
