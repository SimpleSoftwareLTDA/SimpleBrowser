# AGENTS.md

Non-discoverable rules, invariants, and workflow conventions for this repository.
For subsystem design see [`docs/architecture/`](docs/architecture/). For code review rules see [`REVIEW.md`](REVIEW.md).

## Conventions & workflow

- **Language:** English for all code, comments, commit messages, documentation, and default UI strings.
- **Dev variant:** use `genericDebug` for development.
- **Before changing code:** read the relevant doc in `docs/architecture/`. Keep changes small and focused; match existing style and naming.
- **Verification:** run unit tests for the modules you touched and `:app:lintGenericDebug` before committing. Verify claims with code, tests, or a command.
- **Docs:** update the relevant doc in `docs/architecture/` in the same commit when behavior it describes changes.

## Invariants & rules

- **Back:** overlay Back callbacks go to `MainActivity.screenBackDispatcher`, never to the activity's `onBackPressedDispatcher`. When a lazy screen (`ViewStub`) is inflated, the shell re-registers its Back callbacks in LIFO priority order.
- **Main thread:** `BrowserTab` is read and changed on the main thread only. Keep blocking I/O and heavy work off the main thread, especially in WebView callbacks (`shouldInterceptRequest` runs on a background thread), `:adblock` engine access, Room queries, and bitmap decoding.
- **Mode switch:** switching between normal and incognito waits for `tabWrites.awaitPending()` first.
- **Data access:** go through the repositories of `AppContainer.data`, never through DAOs directly.
- **Downloads:** go through `utils/DownloadFiles` for a download's file; `Download.filepath` has three kinds.
- **Look:** use theme tokens (`?attr/tbColor…`, `?attr/tbColorDs…`), never hex or palette colors directly. Dialogs use `androidx.appcompat.app.AlertDialog`.
- **minSdk 24:** guard any API added after Android 7.0 with `Build.VERSION.SDK_INT` checks.
- **Privacy:** logs must not contain browsing URLs, query parameters, cookies, credentials, history, or user input. Keep such logging behind debug flags.
- **Usage statistics:** `UsageStats` is on by default, sends nothing before its first-start notice is answered, and can always be turned off. Its events carry only what `PRIVACY.md` and the notice list.
- **Room:** a database version bump requires its exported schema in `app/schemas/` and a backward-compatible migration test in `AppDatabaseMigrationTest`.
- **Ad-block engine file:** raise `EngineFile.FORMAT_VERSION` whenever what is written changes, and `FilterCompiler.VERSION` whenever parser or compiler output changes for the same lists.
- **WebView startup:** never touch `ProxyController` or `WebViewFeature` before `WebEngineFactory.initialize`, except the engine asking whether a feature is supported.
- **WebView lifecycle:** tear a WebView down with `WebViewEx.teardown(clearHistory)` before `destroy()`, destroy temporary WebViews used to clear the cache, and release memory in `MainActivity.onTrimMemory`.
- **Engines:** keep base-app code free of compile-time references to engine classes; use `WebEngine` and `WebEngineFactory`.
- **Proxy:** open the app's own connections with `AppProxy.open`, never `URL.openConnection()`, and never attach proxy credentials to a request.
- **Flavors:** built-in auto-update is for `generic` only; never enable it on `google` or `foss`.
- **Processes:** browser, incognito, and downloads share one process (incognito uses WebView `MULTI_PROFILE`). Library processes named with the package plus a suffix initialize nothing (`AppProcesses`).
- **Lifecycle:** release `WebView`, `ExoPlayer`, `ValueAnimator`, coroutines, and listeners when their owner goes away.
- **Tests:** logic changes in `:adblock`, `:app`, or `:app:common` include or update unit tests (unit/Robolectric only; there are no instrumented tests).

## Release gotchas

- A release needs a `## <version>` section in `CHANGELOG.md` (technical) and in `app/src/main/assets/notices/WHATS_NEW.md` (short, user-facing), plus the localized `WHATS_NEW.<lang>.md` files.
- `latest_version.json` is written and pushed by `.github/workflows/release.yml` on `release`, not by hand; `RELEASE_NOTES.md` is transient and not committed.
- The app reads `latest_version.json` directly from `master` on GitHub, so pushes to it go live immediately.
- The auto-update channel intentionally has a single `url` (universal generic APK, no ABI splits) and no `urls`.
- Store changelogs live in `metadata/en-US/changelogs/` (F-Droid style).

## Code review policy

- Follow [`REVIEW.md`](REVIEW.md).
- Only findings classified as **Important** in `REVIEW.md` block a PR merge.
- Non-critical review warnings, nits, and suggestions must be opened as separate follow-up GitHub issues instead of blocking the merge once CI is green.
