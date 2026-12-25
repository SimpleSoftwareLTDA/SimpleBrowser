# Changelog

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
