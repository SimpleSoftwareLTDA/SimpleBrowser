# Review instructions

## What Important means here

Reserve Important for findings that would break user behavior on Android TV or
phone, leak user browsing data, cause crashes or ANRs, break upgrades/rollbacks,
or violate upstream license terms:

- Incorrect logic, broken D-pad/remote control navigation, focus traps, or
  regressions in video playback and virtual cursor handling
- Threading or lifecycle bugs: blocking I/O or heavy work on the main thread,
  race conditions across WebView callbacks (`shouldInterceptRequest` runs on a
  background thread), or leaked `WebView`, `ExoPlayer`, `ValueAnimator`,
  coroutines, or listeners
- Privacy and security issues: browsing URLs, cookies, credentials, or history
  written to logs or crash reports; unsafe WebView JavaScript interfaces,
  arbitrary `intent://` handling, or unbounded network downloads
- Storage and format compatibility: Room schema changes missing an exported
  schema under `app/schemas/` or a migration test in `AppDatabaseMigrationTest`,
  or `:adblock` `EngineFile` serialization changes without a `FORMAT_VERSION`
  bump
- Store-policy or license regressions: violating `google`/`foss` flavor
  boundaries (e.g., enabling self-update on `google` flavor) or dropping
  required attribution/license notices

Style, naming, and refactoring suggestions are Nit at most.

## Cap the nits

Report at most five Nits per review.

## Do not report

- Anything CI already enforces: Kotlin/Java compilation, Android Lint,
  `buildSrc` warnings-as-errors, and existing unit tests
- Generated files under `build/`, KSP/Room generated outputs, exported schemas
  under `app/schemas/`, and lockfiles (`*.lock`, `gradle.lockfile`)
- Test-only code (`src/test/`) that intentionally uses shortcuts, fakes
  (`FakeWebEngine`), or in-memory databases

## Always check

- New or changed UI works with both Android TV D-pad/remote navigation
  (focusable views, predictable focus order, `KeyEvent` handling) and touch
- Background/main-thread boundaries are respected, especially in WebView
  callbacks, `:adblock` engine access, Room queries, and bitmap decoding
- `minSdk = 24` compatibility: any API added after Android 7.0 is guarded by
  `Build.VERSION.SDK_INT` checks
- Log statements do not leak browsing URLs, query parameters, cookies, or user
  input
- Logic changes in `:adblock`, `:app`, or `:app:common` include or update unit
  tests (Robolectric / JUnit), and Room version bumps include an exported schema
  and `AppDatabaseMigrationTest` coverage
- All code, comments, documentation, and default UI strings are in English
