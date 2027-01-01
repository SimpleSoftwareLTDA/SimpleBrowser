# Google Play Store Release Checklist

This guide tracks everything needed to publish the `google` flavor of **Simple Browser for TV** (`com.simplesoftware.browser`) on Google Play as a **paid app from the first release**.

## Already prepared in the repository

- **No self-update in `google`:** `BuildConfig.BUILT_IN_AUTO_UPDATE = false` in [app/build.gradle.kts](../app/build.gradle.kts).
- **No `REQUEST_INSTALL_PACKAGES` in `google`:** removed via [app/src/google/AndroidManifest.xml](../app/src/google/AndroidManifest.xml), and `BuildConfig.CAN_INSTALL_APKS = false` gates direct APK install actions (`Action.OPEN` is used instead of `Action.INSTALL`).
- **Privacy & backup hygiene:** `android.webkit.WebView.MetricsOptOut = true`, no ads or analytics SDKs (usage statistics are on by default, after a notice that can turn them off, see `UsageStats`), `credentials.xml` excluded from backups, and local-network sync documented in [PRIVACY.md](../PRIVACY.md).
- **TV quality baseline:** `LEANBACK_LAUNCHER`, `android:banner`, optional hardware features (`required="false"`), and bundled Baseline Profiles (`:baselineprofile` + `profileinstaller`).
- **Target SDK & native libs:** `targetSdk = 37` (meets API 36+ mobile and API 34+ TV rules) and no `.so` native libraries in `:app` (unaffected by the 16 KB page-size rule).
- **License attribution:** app name, `applicationId`, and *About* screen meet the modified-binary conditions in [LICENSE.md](../LICENSE.md).

## Before uploading the first release

1. **Create the Play Console developer account and merchant profile**
   - Required to sell a paid app (Google Payments verification + tax/bank info).
   - If using a **new personal account** (created after Nov 13, 2023), plan for the mandatory **Closed Testing** phase: at least **12 testers continuously opted in for 14 consecutive days** before Production access is unlocked. Organization accounts are exempt.

2. **Create the app as *Paid* from the very start**
   - Google Play does **not** allow switching a free app to paid later. Select **Paid** when creating the listing and set your symbolic price per region.
   - No `Google Play Billing` integration is needed for an upfront paid download.

3. **Prepare store listing images at Play-compliant sizes**
   - `metadata/en-US/images/icon.png` is currently `192x192`; export a **`512x512`** 32-bit PNG (sRGB, max 1 MB, square, no pre-rounded corners).
   - `metadata/en-US/images/tvScreenshots/` are currently `1280x720`; capture at least 2 screenshots at **`1920x1080`** (16:9, no alpha).
   - `metadata/en-US/images/phoneScreenshots/` are currently `800x480`; replace with `1080x1920` or `1920x1080` captures for better presentation.
   - `featureGraphic.png` (`1024x500`) and `tvBanner.png` (`1280x720`) already match the required dimensions (confirm they have no alpha channel).

4. **Build and sign the `google` App Bundle (`.aab`)**
   ```bash
   KEYSTORE_PATH=/path/to/upload.jks \
   KEYSTORE_PASSWORD=... \
   KEY_ALIAS=... \
   KEY_PASSWORD=... \
   ./gradlew :app:bundleGoogleRelease
   ```
   Output: `app/build/outputs/bundle/googleRelease/app-google-release.aab`.
   Enable **Play App Signing** when uploading to Play Console.

5. **Update `assetlinks.json` for App Links**
   - Copy the **SHA-256 app signing certificate fingerprint** from Play Console into `public/.well-known/assetlinks.json` for `sb.robsoncassiano.software` so QR code pairing opens directly in the Play Store build.

6. **Complete Play Console *App content* declarations**
   - **Privacy Policy URL:** `https://github.com/SimpleSoftwareLTDA/SimpleBrowser/blob/master/PRIVACY.md`
   - **Data Safety:** the usage statistics (`UsageStats`, on by default, users can turn them off in the first-start notice and in Settings) must be declared as collected, optional, encrypted in transit, for analytics: *App interactions* and *Device or other IDs* (the random installation id). Nothing else is collected; phone-to-TV sync runs directly over the local network (encrypted).
   - **Foreground service permissions (`FOREGROUND_SERVICE_DATA_SYNC`):** used by `DownloadService` for user-initiated file downloads with a persistent notification. Record a short unlisted YouTube video demonstrating starting a download and the active notification.
   - **Permissions declaration (`REQUEST_INSTALL_PACKAGES`):** not needed for the `google` flavor (removed from its merged manifest).
