# Google Sign-In setup

The Android app uses Credential Manager for foreground Google sign-in. Apps Script verifies the short-lived ID token, checks the Web OAuth client audience and allowed email, then issues a per-device Gmail sync session. Android encrypts that session with Android Keystore; Apps Script stores only its SHA-256 hash and renews its 90-day idle expiry on authenticated feed requests. This lets WorkManager sync in the background without opening sign-in UI. Signing out revokes the session when the network is available.

## Configure OAuth values

Use the existing OAuth clients. The Android OAuth client's package name is `in.pratik.smartexpenses`; its SHA-1 must match the signing key used for the APK. The Web application OAuth client ID is used both as the Android server client ID and the Apps Script audience.

In `claude_help artifacts/Code.gs`, set:

```javascript
const ALLOWED_EMAIL = 'your-personal-account@gmail.com';
const WEB_CLIENT_ID = 'your-web-client-id.apps.googleusercontent.com';
```

For builds on this machine, keep the values in the user-level
`~/.gradle/gradle.properties` file (do not commit it):

```properties
googleWebClientId=your-web-client-id.apps.googleusercontent.com
appsScriptUrl=https://script.google.com/macros/s/your-deployment-id/exec
```

Gradle also accepts the `GOOGLE_WEB_CLIENT_ID` and `APPS_SCRIPT_URL`
environment variables, or the `-PgoogleWebClientId=...` and `-PappsScriptUrl=...`
command-line properties. The Apps Script URL is used as the initial value on a
fresh install; a URL saved in app Settings takes precedence and survives
`adb install -r`. The client ID is a public OAuth identifier, not an API secret.
Do not put an ID token or device session token in Gradle properties, the Apps
Script URL, or source control.

## Deploy Apps Script

1. Update the deployed `Code.gs` with `claude_help artifacts/Code.gs` and `Parser.gs` with `claude_help artifacts/email_parser.js`, keeping the real OAuth values in Apps Script and retaining the Gmail trigger.
2. Keep the existing Gmail and Sheets permissions and external HTTPS request permission. The session flow adds no Google scopes.
3. In **Deploy > Manage deployments**, edit the web app deployment and select a new version. Keep **Execute as: Me** and **Who has access: Anyone**. The endpoint issues sessions only after verifying the ID token and allowed account; feed access requires a valid device session.
4. In Gmail, ensure a filter for `bankalerts@kotak.bank.in` applies the `card-alerts` label; Apps Script only reads messages with that label.
5. Update the app's Apps Script URL on the sign-in screen or in Settings if the deployment URL changed. Existing users should open Settings and tap **Sync now** once after installing the new app version to create a device session; Credential Manager may ask them to authorize the Google account.

Do not run `installTrigger()` again just for this change; the existing time-driven Gmail trigger and parser are preserved.

## Build and check

```sh
cd android
./gradlew clean :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

After deployment and installation, sign in with the allowed Google account and tap **Sync now** once to create the device session. Verify the immediate sync, then allow the approximate six-hour WorkManager schedule to run; Android may defer periodic work for battery and system conditions. Check that add-on imports still work and Kotak primary-card alerts import once, merging with matching SMS alerts. Sign out and repeat with an unlisted Google account; Apps Script should reject session creation with a 403-style JSON response. Apps Script ContentService returns these application status codes in JSON because web apps do not expose arbitrary HTTP status codes through `TextOutput`.
