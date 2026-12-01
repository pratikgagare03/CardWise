# Google Sign-In setup

The Android app now gets short-lived Google ID tokens through Credential Manager and sends them only in an HTTPS JSON POST body. Apps Script verifies each token with Google's `tokeninfo` endpoint and checks the Web OAuth client audience plus the one allowed email. The old shared sync token is removed from the app configuration when the app starts or sync settings are saved.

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
Do not put an ID token in Gradle properties or the Apps Script URL.

## Deploy Apps Script

1. Replace the existing Apps Script `Code.gs` with `claude_help artifacts/Code.gs`. Keep the current `Parser.gs` and Gmail trigger unchanged.
2. Save the two OAuth configuration values above. If Apps Script asks to re-authorize, keep the existing Gmail and Sheets permissions and approve the external HTTPS request permission used to verify tokens.
3. Deploy the web app as **Execute as: Me** and **Who has access: Anyone**. The endpoint is publicly reachable, but it returns no sheet data until the ID token is verified and the account matches `ALLOWED_EMAIL`.
4. Update the app's Apps Script URL on the sign-in screen or in Settings if the deployment URL changed.

Do not run `installTrigger()` again just for this change; the existing time-driven Gmail trigger and parser are preserved.

## Build and check

```sh
cd android
./gradlew clean :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

After deployment and installation, sign in with the allowed Google account, tap **Sync now** in Settings, and check that the existing add-on card behavior still imports only add-on rows. Sign out and repeat with an unlisted Google account; Apps Script should reject it with a 403-style JSON response. Apps Script ContentService returns these application status codes in JSON because web apps do not expose arbitrary HTTP status codes through `TextOutput`.
