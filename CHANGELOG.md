# Changelog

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
