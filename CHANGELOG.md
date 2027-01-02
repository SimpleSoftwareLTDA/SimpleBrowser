# Changelog

## 1.2.8 (2027-01-02)

- Hardened LAN device sync (`PROTOCOL = 2`): ephemeral ECDH P-256 + HKDF key exchange, private/link-local IP literal restriction (`SyncLink`), explicit pairing confirmation dialogs on phone, dedicated executor with total/per-IP/unauthenticated caps and monotonic 15 s deadlines, 4 KB pre-auth frame cap with chunked reads and JSON nesting depth limit, immediate session revocation on forget/`stop()` with per-request DB rechecks, and synchronized `SyncSettings.deviceId` initialization. **TV and phone both need 1.2.8 to pair and sync** (PR #125).
- Hardened WebView, auth, permissions, and entry points: restricted `fileChooserResult` to `content:` URIs (rejecting own provider authorities), made HTTP auth prompts show host/realm with cross-origin warnings and ignore background tabs, suppressed automatic proxy login when the page targets the proxy host, queued non-persistent location grants (`WebViewGeoPermissions`) with revocation in the site panel, gated `intent:` links behind user gesture/main frame/confirmation, blocked `javascript:` in `UrlRouter`, protected same-tab routing with a process-local token, hardened `reloadWithSslTrust`, added `webrtc_proxy_guard.js` when a proxy is active, and replaced the blob bridge with origin-aware `WebViewBlobDownloads` (`WebMessageListener`, 16 MB cap, confirmation dialog) (PR #125).
- Hardened ad-block, favicons, player, and downloads: linear CSS selector validation (`FilterCompiler.VERSION = 8`), bounded filter downloads/lines with atomic commit on compile success (skipping >16 KB lines on pre-existing local lists), 256 KB manifest cap and linear `<link>` scanner, `AppProxyHttpDataSource` routing all player hops through `AppProxy.open` with sticky HTTPS→HTTP downgrade dropping cookies and `Referer`, `ReferrerPolicy` (`strict-origin-when-cross-origin`), removed global `CookieHandler.setDefault`, omitted `DOWNLOAD_URI`/`REFERER_URI` from MediaStore in incognito, stripped Unicode direction controls and enforced `.apk` extension, added same-host cookie filtering for external players, and scrubbed release logs (PR #125).
- Hardened backups, auto-updates, and CI: switched backups to an allowlist (`main.xml.xml` only), enforced internal cache + HTTPS GitHub allowlist + manual redirects + fail-closed `sha256` + `PackageManager` package/version/signature verification in `UpdateChecker`, added `distributionSha256Sum` to the Gradle wrapper, removed dead `InternalIntentToken`, split `release.yml` into `validate-and-build` → `sign` → `publish` with pinned action SHAs and `environment: release`, and updated release publishing to attach `latest_version.json` to the release for PR-based sync via `scripts/release.sh` under `protect-master` (PR #125).
- Kept rich web text fields focused when the TV on-screen keyboard opens (`PageKeyboardInsets` + `generic_injects.js`), fixing the Instagram recipient field losing focus (PR #123).
- Added a TV keyboard hint explaining how to type with the phone (`PhoneTypingHint`) and a one-time prompt asking whether the TV accepts text from the phone across 16 locales (PR #124).

## 1.2.7 (2027-01-01)

- Fixed three high-severity security findings: restricted external intents in `MainActivity.handleIntent` to `http` and `https` schemes (`MainActivity.isWebUrl`), switched built-in player cookies to per-request lookup via `PlayerCookies` so redirects and stream segments on other hosts never receive page cookies, and gated certificate warning acceptance (`CertificateExceptions`) behind a one-time token bound to the warned host and certificate (PR #121).
- Capped and cleaned on-disk storage: limited the favicon disk cache to 20 MB / 500 files (8 MB / 250 files on low-RAM devices) with LRU eviction while preserving incognito privacy and small-icon upgrade schedules, pruned orphaned tab state and thumbnail files (`TabFilesStore.pruneOrphans`) 30 s after first page load, and deleted previous regional ad-block filter files when switching lists (PR #120).
- Fixed TV D-pad navigation getting stuck after the on-screen keyboard closes itself (`CursorLayout` now bounds soft-input requests to 1.5 s before deferring to window insets on Android 11+), refined editable element detection (`disabled`, `readOnly`, `contenteditable="plaintext-only"`) and view/activity lifecycle guards in `AndroidJSInterface`, and removed unused deprecated `canZoomIn()`/`canZoomOut()` from `WebEngine` (PR #118).
- Added usage statistics sent to PostHog, on by default after a first-start notice that lists what is sent and what never is, and can turn them off. Nothing is sent or stored until the notice is answered, and nothing in incognito mode; the choice can be changed in *Settings → About → Share usage statistics*. Events carry no addresses, searches, typed text, file names or device model. There is no SDK (`UsageStatsSender` posts through `AppProxy`), and the `foss` build has no statistics. Updated `PRIVACY.md` (PR #116).

## 1.2.7-rc1 (2027-01-01)

- Added usage statistics sent to PostHog, on by default after a first-start notice that lists what is sent and what never is, and can turn them off. Nothing is sent or stored until the notice is answered, and nothing in incognito mode; the choice can be changed in *Settings → About → Share usage statistics*. Events carry no addresses, searches, typed text, file names or device model. There is no SDK (`UsageStatsSender` posts through `AppProxy`), and the `foss` build has no statistics. Updated `PRIVACY.md` (PR #116).

## 1.2.6 (2026-12-30)

- Redesigned the end-user changelog flow: separated user-facing notes (`app/src/main/assets/notices/WHATS_NEW*.md`) from technical `CHANGELOG.md`, added `ReleaseNotesFormatter` (HTML escaping, clean bullets, Markdown cleanup, newest-first ordering, locale fallback), built a D-pad scrollable `dialog_update_available.xml` with installed vs. available version summary, added optional `changes_i18n` and rolling 10-entry history to `latest_version.json` in `release.yml`, added *About → What's new* across all flavors, added a non-blocking post-upgrade toast, and translated the 4 new strings into all 16 locales (PR #113).
- Polished the *About* screen: displayed `versionCode`, bundled `PRIVACY.md` offline under `assets/notices/`, and moved notice asset loading off the main thread (PR #112).
- Hardened WebView defaults by explicitly disabling `allowFileAccess` (API 24–29) and declaring `android.webkit.WebView.EnableSafeBrowsing = true` in `AndroidManifest.xml`, with unit test coverage (PR #111).
- Updated dependencies and tooling: Gradle wrapper `9.9.4`, Kotlin `2.4.21`, KSP `2.3.16`, `core-ktx` `1.20.0`, `webkit` `1.18.0`, `lifecycle` `2.11.1`, `media3` `1.11.2`, and `robolectric` `4.18.1` (PR #111).

## 1.2.5 (2026-12-29)

- Applied high-ROI design patterns across sync, AdBlock, core/data, and UI lifecycle: reused ciphers/buffers, bounded sessions, snapshotted bookmarks, optimized cosmetic hiding and parallel list downloads, batched blocked-ad callbacks, async tab restore, transactional imports, event-driven UI lifecycle, clear-on-hide overlays, favicon fast-paths, and thread-safe cached `DateFormat` formatters (`-21%` AdBlock p99, `-49.7%` hiding styles, `-11.6%` TV Home cold start, and `121 → 67` Home views) (PR #110).
- Prevented cross-instance `PlaybackPositions` eviction by reading `KEY_RECENT` from `SharedPreferences` on writes while still skipping redundant `KEY_RECENT` writes and `apply()` calls (PR #110).
- Applied the pure OLED black (`#000000`) and gold (`#dfb15b`) dark mode palette across the app, error/certificate pages, and phone sync page.
- Hardened injected JS assets and the `AndroidJSInterface` bridge.
- Kept active tab engines alive when a stale activity detaches.
- Regenerated Baseline and Startup Profiles.
- Build and tooling updates: pinned Java 21 with `mise`, removed the space from `rootProject.name`, enabled Gradle build caches and parallel builds, and switched release signing reads to Gradle environment providers.

## 1.2.4 (2026-12-28)

- Replaced the virtual cursor edge touch-drag scroll hack with mouse wheel (`ACTION_SCROLL`) events so holding D-pad arrows on video pages no longer triggers false clicks (PR #103).
- Memory-mapped AdBlock `engine.bin` read-only (`~99.95%` lower retained Java heap), compacted it to format v3 (`-24.3%` on disk), gzip-compressed cached filter lists (`-66.9%` on disk), streamed download-to-gzip compilation, and trimmed redundant parsing, matching, and cosmetic work (PR #104, #106, #107, #108, #109).
- Paused and hid the background WebView while the built-in player (`PlayerScreenView`) plays video, cutting background renderer CPU sharply while restoring cleanly on Back (PR #105).
- Eliminated unnecessary work across startup, sync, JS/WebView, and core/UI: on-demand `SyncServer`/NSD on TV, lazy `HomeScreenView` (`ViewStub`) and WebView initialization, `HomeChannels` and legacy cleanup guards, leaner injected scripts (`element_hiding.js`, `generic_injects.js`, `media_controls.js`, `page_videos.js`), vsync-paced `PinchZoomGesture`, reduced download/database/thumbnail churn, and `ConstraintLayout` removal (PR #109).
- Hardened microphone permissions, voice input, and dictation compliance, and prepared the `google` flavor for Google Play release (PR #101, #102).
- Updated CI and release workflows to use `setup-gradle@v6` and the pre-installed Android SDK (PR #100).

## 1.2.3 (2026-12-26)

- Replaced the WebView home page with a native `HomeScreenView`, avoiding WebView creation on the home screen (PR #95).
- Fixed `Activity`, `View`, and `WebView` retention leaks across lifecycle and mode switches, reducing cold start time and memory usage on Android TV with lazy overlay `ViewStub`s, a lightweight `TabsView`, hardware-layered bar transitions, unused startup initializer removal, and low-RAM caps on devices with ≤ 2 GiB RAM (PR #97).
- Streamed AdBlock `engine.bin` loading with early header fingerprint validation, optimized `generic_injects.js` (`passive` touch listener and leaf-node short-circuit), and gated sensitive URL, host, history, and content logs behind debug checks (PR #94, #97).
- Kept TV video mode remote commands active over fullscreen web videos without drawing `VideoOsdView` on top of the page's own player controls (PR #92).
- Hardened the release workflow with version/changelog/tag/branch validation, unit test & lint gates, temporary keystore cleanup, `apksigner` verification, `.sha256` checksums, rebase-and-retry sync, and Android SDK caching.

## 1.2.3-rc1 (2026-12-26)

- Kept TV video mode remote commands active over fullscreen web videos without drawing `VideoOsdView` on top of the page's own player controls (PR #92).

## 1.2.2 (2026-12-26)

- Ran the browser, incognito mode (via WebView `MULTI_PROFILE`), and downloads in a single process, with safe startup cleanup and foreground mode switching (PR #87).
- Added desktop and tablet site view modes, with Mobile as the default on TV (PR #75).
- Persisted built-in player playback speed and resume position, and added retries for transient playback errors (PR #76, #81, #85).
- Allowed fullscreen on embedded video iframes and added a `video/*` MIME fallback when launching external video players (PR #77, #82).
- Validated `ETag`/`If-Range` headers before resuming partial downloads and prevented download filename collisions (PR #79, #83).
- Improved virtual cursor link targeting (`document.elementFromPoint`), D-pad forwarding to the on-screen keyboard while editing web fields, initial WebView focus, and About dialog D-pad scrolling (PR #73, #74, #78, #80, #84, #86).
- Fixed `LocalVideoServer` HTTP headers and suffix byte ranges, fixed TV journey detection in `:baselineprofile`, and regenerated Baseline and Startup Profiles with `NativePlayer` and Media3 coverage (PR #89).
- Restored the active tab silently on resume instead of showing a crash screen when Android kills the WebView renderer while paused, preserving saved state across repeated pauses (PR #90).
- Updated `release.yml` to skip overwriting `latest_version.json` on pre-releases.

## 1.2.2-rc1 (2026-12-26)

- Ran the browser, incognito mode (via WebView `MULTI_PROFILE`), and downloads in a single process, with safe startup cleanup and foreground mode switching (PR #87).
- Added desktop and tablet site view modes, with Mobile as the default on TV (PR #75).
- Persisted built-in player playback speed and resume position, and added retries for transient playback errors (PR #76, #81, #85).
- Allowed fullscreen on embedded video iframes and added a `video/*` MIME fallback when launching external video players (PR #77, #82).
- Validated `ETag`/`If-Range` headers before resuming partial downloads and prevented download filename collisions (PR #79, #83).
- Improved virtual cursor link targeting (`document.elementFromPoint`), D-pad forwarding to the on-screen keyboard while editing web fields, initial WebView focus, and About dialog D-pad scrolling (PR #73, #74, #78, #80, #84, #86).
- Updated `release.yml` to skip overwriting `latest_version.json` on pre-releases.

## 1.2.1 (2026-12-25)

- Added Baseline Profile and Startup Profile generation and bundled the generated profiles in `app/src/main/generated/baselineProfiles/`.
- Flattened the TV layout, optimized tab strip binding, deferred saves through `SerialWriteQueue`, and added Perfetto trace sections.
- Optimized memory and bitmaps in `ChannelPosters`, `ChannelSources`, and `FaviconsPool`; removed deprecated `MODE_MULTI_PROCESS`; cancelled the cursor `ValueAnimator`; and marked `WebViewEx.currentOriginalUrl` `@Volatile`.
- Fixed Kotlin, coroutine, lifecycle, runtime safety, and local network hostname handling (PR #30).
- Fixed WebView, cursor, and intent stability issues: desktop User-Agent metadata on Fire OS, mixed content compatibility mode, detached cursor long-press, multi-file uploads, malformed external intents, and thumbnail capture on detached tabs (PR #53).
- Removed dead commented-out code, updated comments, and expanded the unit test suite.

## 1.2.0 (2026-12-25)

- Improved the built-in Android TV video player: audio focus handling, keeping the screen on only during active playback, a live autoplay setting, Media3 `MediaSession` integration for remote and media keys, D-pad Up to show the seek bar without pausing, and an Aspect Ratio selector (`Fit`, `Fill`, `Zoom`) in the player menu with 16 translations.
- Optimized memory and performance: fixed WebView teardown and cache leaks, tuned the TV player lifecycle and low-RAM buffers, improved memory trimming, optimized ad-block updates, startup database ordering, home favicons, element hiding, and TV pre-draw, started the WebView asynchronously, and lazy-inflated heavy screens.
- Restored the upstream license text and added license and third-party notices in About.
- Expanded the deterministic unit test suite (861 tests), resolved all Android Lint errors, and removed dead `HardwareCodecs` code.

## 1.1.3 (2026-11-01)

- Aligned virtual cursor updates with display VSYNC (`postOnAnimation`) and cached cursor speed and acceleration settings in memory.
- Released native `WebView` resources (`WebView.destroy()`) immediately when closing or trimming inactive tabs.
- Scaled down tab thumbnail bitmaps (`960x540` max) and skipped synchronous thumbnail capture while a video is playing on the page.
- Eliminated per-frame object allocations in `TvShell` pre-draw listeners, closed `MediaDrm` instances in `WebViewEx`, and optimized favicon filename hex encoding and batch tab file removal.

## 1.1.2 (2026-11-01)

- Fixed adaptive launcher icon (`AdaptiveIconDrawable`) rendering as a vertical yellow bar in the Android app drawer by converting the foreground layer to a native `108dp` vector drawable.
- Fixed TV soft keyboard navigation when editing web page inputs.
- Fixed Back button freeze and failure to open the address bar on TV when a hardware-decoded video is playing on the page.

## 1.1.1 (2026-11-01)

- Aligned the TV and phone pairing domain and URI scheme (`https://sb.robsoncassiano.software/sync` and `simplebrowser://sync`).
- Security fixes (signing the internal process-kill token, origin guard and size limit on the blob download bridge, download filename sanitization, and neutralizing component targets in external intents).

## 1.1.0 (2026-11-01)

- **WebView-only focus.** The project now ships only the WebView variant
  (`geckoExcluded`), using the system WebView. Rationale: broader reach and
  distribution, since WebView is preinstalled on all Android TV/Google TV
  devices, avoids bundling an engine in the APK, and keeps the app lightweight.
- Removed the GeckoView variant (`geckoIncluded`) and the `app/gecko` module.
- Simplified the release workflow and `latest_version.json` (1 universal APK per release).
