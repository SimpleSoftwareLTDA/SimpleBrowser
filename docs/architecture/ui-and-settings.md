# UI, settings and app infrastructure

See [AGENTS.md](../../AGENTS.md) for the rules.

## Web engine

- The app has one engine, the system WebView, chosen at build time: `app/build.gradle.kts` sets
  `BuildConfig.WEB_ENGINE_CLASS` to `com.simplesoftware.browser.webengine.webview.WebViewWebEngine`.
- The engine registers itself rather than being referenced directly. The engine class has a
  `companion object { init { WebEngineFactory.registerProvider(...) } }`, and
  `SimpleBrowser.initWebEngineStuff()` triggers that registration with
  `Class.forName(BuildConfig.WEB_ENGINE_CLASS)`.
- `WebEngineFactory` holds that one provider (registering another one fails), and `initialize()`, called
  from `MainActivity`, initializes it. There is no engine setting and no switching at runtime.
- **Keep base-app code free of compile-time references to engine classes.** All interaction goes through the
  `WebEngine` interface and `WebEngineFactory`.
- Common code must not check which engine is active either. Engine-specific behavior goes through
  `WebEngineProviderCallback` hooks:
  - whether incognito is supported, and cleanup of its page data;
  - clearing the data of one site with `clearSiteData`/`supportsSiteDataClearing`;
  - failure to create a view;
  - `supportsSetting` for settings only some engines have (see `EngineSpecificSetting`);
  - `warmUp`, for the asynchronous startup;
  - or `WebEngine` properties (for example `stateFilePrefix` of saved tab state files).
- `BrowserTab.webEngine` is created lazily; check `isWebEngineCreated` before touching the engines of all
  tabs.

### Incognito profiles

- Incognito mode keeps cookies, storage, cache and geolocation permissions in the WebView profile
  `incognito` (`WebViewProfiles`, `MULTI_PROFILE`). Normal browsing uses the default profile. Both run
  in the one process of the app.
- A `WebViewEx` is given its profile before anything else is done with it. Cookies of a tab come from
  the `CookieManager` of that profile.
- Leaving incognito closes its tabs, then deletes the profile. WebView refuses to delete a profile that
  is still loaded, so the data are wiped in place and the leftover profile is deleted at the next start
  (`WebViewProfiles.prepare`, from engine `initialize`).
- Directories left by the versions that ran incognito in `:incognito` are deleted at process start
  (files only, off the main thread). WebView starts only after that cleanup finishes.
- Without `MULTI_PROFILE` incognito is not offered: the toggle shows a message, and a session left on
  from an older WebView returns to normal mode and its tabs and files are deleted.
- If a view can not be given the incognito profile, it is not created: it must not fall back to the
  default profile.

### Asynchronous startup

- `SimpleBrowser.onCreate` keeps process startup minimal (AppContext, container, ActiveModelsRepository,
  night mode) so non-browser entrypoints such as `ChannelPostersProvider` do not pay for browser startup.
- `SimpleBrowser.ensureBrowserStarted()` runs lazily on the first access to `SimpleBrowser.container`
  (or from `MainActivity.onCreate`), starting proxy setup, one-time legacy incognito directory cleanup,
  engine registration, ad blocking, update temp cleanup, and notification channel creation.
- `WebViewProfiles.startLegacyCleanup()` persists completion in `Config.legacyIncognitoCleanupDone` so
  subsequent cold starts do not spawn a cleanup thread or stat legacy directories.
- `MainActivity` waits for that cleanup (`WebEngineFactory.awaitEngineReady`). When the start tab is a web
  page (or a web intent arrives), it warms up and initializes the web engine in parallel with
  `BrowserController.loadState()`. When the start tab is the built-in native `HomeScreenView`,
  `WebEngineFactory.warmUp`, `WebEngineFactory.initialize`, and `WebViewProfiles.prepare()` are deferred
  until a web page, non-home tab, or Settings is opened.
- `AutoUpdateModel` is instantiated by `MainActivity` only when `BuildConfig.BUILT_IN_AUTO_UPDATE` is true
  (`generic` flavor).
- Inside `BrowserController.loadState()`, site settings, ad-block readiness, and pending tab writes plus tab
  database load run concurrently, and the start tab's saved engine state file is prefetched off the main
  thread (`TabFilesStore.prefetchEngineState`) so restoring it does not block UI startup.
- `AndroidManifest.xml` removes unused transitive AndroidX Startup initializers (`EmojiCompatInitializer`,
  `ProcessLifecycleInitializer`) from `InitializationProvider` while keeping `ProfileInstallerInitializer`.
- The WebView engine's `warmUp` calls `WebViewStartup`, which starts WebView asynchronously once per
  process with `WebViewCompat.startUpWebView` on a background executor
  (`setShouldRunUiThreadStartUpTasks(false)`). Failures are logged and ignored.
- `WebViewStartupTest` covers it.

### WebView teardown and cache

- `WebViewEx.teardown(clearHistory)` runs before `destroy()`: handler cleanup, dismissing any open
  geolocation prompt and pending `WebViewPagePermissions` dialog/queue, `stopLoading()`, removal of the JS
  interfaces and media web message listener, and `clearHistory()` only when the tab is closed permanently.
- `WebViewWebEngine.dropView` tears the view down before destroying it.
- Clearing the cache uses a temporary WebView created with the application context, destroyed in a
  `finally` block (`clearWebViewCache`), in `WebViewWebEngine`, `WebViewProfiles` and
  `WebViewSiteData`. The temporary view is given the profile of the mode shown.
- `WebViewEx.currentOriginalUrl` is `@Volatile`, because it is read from WebView's background threads.
- `onConsoleMessage` logging is gated behind debug flags, and blocked-ad urls are reported only in debug
  builds.

### Memory trimming

- `MainActivity.onTrimMemory(level)` calls `BrowserController.trimMemory(level)`.
- Below `TRIM_MEMORY_UI_HIDDEN` nothing is released.
- From `TRIM_MEMORY_UI_HIDDEN`, `FaviconsPool.evictBitmaps()` runs and background tabs release their
  thumbnails (an unsaved thumbnail stays until the pending write takes it).
- From `TRIM_MEMORY_BACKGROUND`, `FaviconsPool.clear()` runs and background tabs also release their
  WebView and saved state.
- `FaviconsPool` is sized for low-RAM devices (`ActivityManager.isLowRamDevice` or `<= 2 GiB` total RAM).

## Browser core and engine callbacks

- `browser/BrowserController` (an `ActiveModel`) owns the tabs: their list, the current tab, persistence,
  opening/closing/switching, navigation, the engine events and the browsing history.
- It knows nothing about views: an activity attaches itself as `BrowserController.TabViewHost`, which
  creates engine views (`createTabView`) and provides the UI part of the engine callbacks (`uiHost`).
- The engine of the current tab gets a `WebEngineCallbacks` in `onAttachToWindow`. It is composed of three
  parts, all in `webengine/WebEngineCallbacks.kt`:
  - `TabEngineEvents` (implemented by the controller);
  - `EnginePolicies` (`TabPolicies`: dialogs and new windows blocking, the site view; ads are asked of
    `WebEngineFactory.adBlocker`, see [Ad blocking](adblock.md));
  - `EngineUiHost` (implemented by the activity: menus, dialogs, fullscreen, page scrolling, permissions and
    file picking with result callbacks, downloads as `DownloadRequest`).
- The callbacks are set only while the tab is current, so background tabs report nothing.
- The UI renders `BrowserController.currentTabState` (`StateFlow<CurrentTabState>`) and handles one-time
  `BrowserUiEvent`s from `uiEvents` (a channel with a single collector).
- Other core pieces: `HomePageLinks` (links of the built-in home page), `VisitedHistoryLogger`,
  `HomePageUrl` (resolves `about:home`, engines never get the alias),
  `UrlRouter`/`UrlInputResolver`/`PopupBlockPolicy`, `Downloads.kt`.
- History trimming, the last-item lookup and `homePageLinks` loading are deferred until after the site
  settings, the ad blocker and the tabs finish loading, and run in the background
  (`startBackgroundHistoryLoad`).
- Activities start other activities and ask for permissions through `utils/launchForResult`
  (`utils/ActivityResults.kt`, the ActivityResult registry), never with request codes.

## State models

- Screens keep state in `ActiveModel` subclasses (for example `BrowserController`, `SettingsModel`,
  `AutoUpdateModel` and `DownloadsModel`).
- They get them through `ActiveModelsRepository.get(Model::class, activity)`, not through AndroidX
  ViewModel. A model is released when every activity using it finishes; on configuration changes the
  destroyed activity is detached without clearing the model so it cannot leak.
- Older observable state uses the custom `utils/observable` types (`ObservableValue` and
  `ObservableList`); new code uses `StateFlow`/`Flow` (with immutable values: a `StateFlow` does not
  emit a value equal to the previous one).

## Global singletons

- `AppContext.get()` and `AppContext.provideConfig()` (initialized in `SimpleBrowser.onCreate`) give
  `:app:common` code access to the Application and the `Config` SharedPreferences wrapper.
- The prefs are opened with `MODE_PRIVATE`.
- `backup_rules.xml` (`<full-backup-content>`) and `data_extraction_rules.xml` (`<cloud-backup>` and
  `<device-transfer>`) use a strict `<include>` allowlist containing only `main.xml.xml` (app settings,
  since `SimpleBrowser.MAIN_PREFS_NAME = "main.xml"`). Everything else — including `app_webview`,
  `databases/main.db*`, `files/wvstates`, `files/adblock`, `credentials.xml`, `usage_stats.xml`, and
  `playback_positions.xml` — is excluded because `main.db` combines bookmarks with history, tabs,
  downloads, and paired devices (bookmarks remain exportable via HTML and sync).
- The Room database (`AppDatabase`, its schema version and hand-written migrations are in
  `singleton/AppDatabase.kt`) is opened by `AppContainer.database`.
- The app and the UI reach the data only through the repositories of `AppContainer.data` (`data` package:
  tabs, history, favorites, downloads, host configs), never through DAOs.
- `SimpleBrowser.container` (`AppContainer`; code that only needs a `Context` uses `AppContext.get()`,
  not the `SimpleBrowser` instance) also holds the application-wide `appScope` and `tabWrites`, a
  `SerialWriteQueue` through which all tab database and file writes go: they run one by one and are not
  cancelled with the activity or the model.
- Switching between normal and incognito mode finishes the current activity and starts the other one in
  the same process, after `tabWrites.awaitPending()` and `ActiveModelsRepository.releaseAll()`.
- To restart when `MainActivity` finishes (a setting such as the interface mode), call
  `SimpleBrowser.restartMainActivityAfterFinish`.

## Shells: the TV and the phone UI

- `MainActivity` does what both looks share (the browser core, intents, navigation, incognito, downloads,
  keys and Back) and leaves the look to a `BrowserShell`, which it creates in `onCreate`:
  - `TvShell` (`activity_main.xml`): the bar of the redesign over the page, the virtual cursor;
  - `PhoneShell` (`activity_main_phone.xml`): touch only, `WebViewWebEngine` skips wrapping `WebViewEx`
    in `CursorLayout` (long presses invoke link actions directly), the bottom `PhoneBar`, which
    `ScrollAwayBar` slides away while the user scrolls the page down
    (touches are tracked by the tabs container, `TouchTrackingFrameLayout`), the `PhoneMenuSheet`, the
    `PhoneSiteSheet`, the `PhoneTabSwitcher`, the `PhoneBookmarksView`, the `PhoneDownloadsView` and the
    `PhoneSettingsView` over the window, the `PhoneSnackbar` over the page.
- The shell gets the activity as `BrowserShell.Host` and is told about the engine views, the current tab
  state, UI events, fullscreen and Back.
- Intents from other apps open only `http` and `https` addresses (`MainActivity.isWebUrl`); other schemes,
  such as `javascript:`, `data:`, `file:` or `content:`, are ignored.
- `UiModeSelector` picks the shell from the Interface setting (`Config.interfaceMode`). On Auto, the phone
  UI is for devices that are not a TV, have no leanback feature, have a finger touch screen and are narrower
  than 600dp (no tablets for now). Changing the setting restarts the app.
- The activity is not recreated on rotation or size changes (`configChanges`), so the engine views stay.
- The phone window is drawn edge to edge and `PhoneShell` applies the insets.
- The phone settings have no Remote and cursor category (see [Settings](#settings)).
- The built-in home page is a native view (`HomeScreenView`) shared by both shells, inflated lazily from a
  `ViewStub` on first show and collecting links only while visible, adapting its grid columns and spacing
  for phones and TVs.
- Heavy screens of both shells are inflated lazily from `ViewStub`s
  (see [Lazy screens](cursor-and-back.md#lazy-screens)).

## Site view and site settings

- Showing a site as on a desktop computer, an Android tablet or a phone is an engine capability too. An engine
  implements `SiteViewSupport` (`view`: one of `SiteView`; desktop and tablet use a wide viewport; WebView builds
  the User-Agent and client hints in `SiteViewUserAgent` from the system User-Agent, with Google Chrome in place
  of Android WebView in the client hints), reached through `webEngine.siteView`.
  - Mobile: the system User-Agent and client hints.
  - Tablet: Chrome's reduced Android tablet User-Agent (`Linux; Android 10; K`, no `Mobile`, no WebView signs)
    and client hints that keep the system's Android platform, clear the model, set `mobile` to false and
    `formFactors` to `Tablet` when that hint is supported.
  - Desktop: `X11; Linux x86_64` and Linux/x86/64 client hints, kept as an explicit choice.
- The view is kept per host (`HostConfig.siteView`, the `SiteView.code` in the `desktop_view` column: 0 and 1
  were mobile and desktop; null follows the default). Like ad blocking, `HostConfigRepository` keeps these
  settings of all hosts in memory, loaded before the tabs, so engines ask synchronously.
- The default is `Config.defaultSiteView` (Settings: Default site view), null following the interface:
  `BrowserController.interfaceSiteView`, set by `MainActivity`, mobile on TV and on phones. Tablet and desktop
  stay available as explicit choices. A default saved by an older version as desktop or mobile
  (`default_desktop_view`) is kept.
- The core sets the view before it loads a url or restores a tab. For navigations of the page to another host
  engines ask `EnginePolicies.siteViewOf` (WebView starts the navigation again). A page that still starts
  in the view of another host loads again once (`onPageStarted`).
- The WebView engine always shows Google's sign-in pages in the mobile view (`MobileViewPages`, applied under
  the view the core set, which it keeps). Google refuses sign-in to WebView with a desktop User-Agent, because
  WebView sends the app's package in `X-Requested-With`, which current versions do not let an app turn off.
- The User-Agent setting (Settings, Sites; `Config.userAgent`: Auto, a few browsers of
  `SettingsNavigator.USER_AGENT_PRESETS`, or a custom string) is null by default: the User-Agent then follows
  the view.
- One that is set goes to all pages (`SiteViewSupport.userAgentOverride`, set by the core with the view,
  `BrowserController.onSiteViewSettingsChanged` after a change) in place of the one of the view, which still
  sets the viewport. WebView keeps the client hints of the view (they cannot be dropped once set) and the
  system User-Agent on `MobileViewPages`.
- `WebEngine.userAgentString` only tells the current one (for downloads).
- `CurrentTabState.connection` (`SiteConnection`: no site, secure, http, certificate error; a certificate
  error stays with its host until the user navigates or the tab shows another host) gives the site button its
  sliders or the warning sign in `tbColorDsDanger` (`showSiteConnection`), and the header of the site
  settings its connection line. The built-in home page has no site.
- The site settings are one view, `SiteSettingsView`, in three variants (`siteSettingsVariant`):
  - the TV `SitePanelView` under the site button;
  - the phone `PhoneSiteSheet` (from the site button of the pill or the site header of the menu sheet);
  - the site section of the `PhoneMenuSheet` (rows without icons, no Clear site data).
- Its rows call `BrowserShell.Host` (`toggleSiteAdBlock`, `choosePopupBlockLevel`, `chooseSiteView`,
  `clearSiteData`; the dialogs are in `MainActivity`). The page reloads and the panel or sheet stays open.
- Clear site data asks first and removes the cookies, stored data, cache and session-scoped microphone,
  camera and location grants of the site (`BrowserController.clearSiteData`), not its settings and history.
- `WebViewPagePermissions` allowlists only `RESOURCE_AUDIO_CAPTURE` and `RESOURCE_VIDEO_CAPTURE`, displays
  the requesting origin with localized labels, denies unsupported resources (such as `RESOURCE_MIDI_SYSEX`),
  and exposes active session grants via `WebEngineProviderCallback.sitePermissionsOf` /
  `revokeSitePermissions` so site settings shows a Permissions row with Reset whenever a host holds access.
- `WebViewGeoPermissions` queues geolocation prompts with `retain = false`, tracks session grants in
  `SitePermission.LOCATION`, and revokes them from site settings and on mode switches.
- Blob downloads use `WebMessageListener` (`TVBroBlobDownload`, `WebViewBlobDownloads`) with the real
  `sourceOrigin` and always require user confirmation before downloading.
- Android System WebView supports `getUserMedia` (`RESOURCE_AUDIO_CAPTURE`), not the Web Speech API
  (`SpeechRecognition`); in-app voice input uses `VoiceSearchHelper` (`LANGUAGE_MODEL_WEB_SEARCH` for search
  and `LANGUAGE_MODEL_FREE_FORM` via `dictate`).

## Tabs

- `BrowserTab` (in `:app:common`, engines get it) is a tab in memory: its engine, thumbnail and page state.
  It is read and changed on the main thread only.
- The database keeps `TabEntity` snapshots (`toEntity()`/`fromEntity()`), and `browser/TabFilesStore`
  keeps the files of tabs (engine states, WebP thumbnails), getting and returning file names without touching
  tabs.
- `BrowserController.saveTab` takes the snapshot when called and enqueues the write in `tabWrites`. The
  queue runs on the main thread, so the id and the file names given by earlier writes are applied there.
- A tab is saved when it stops or starts being the current one and when the activity pauses.
- `BrowserController` deletes `wvstates` and `tabthumbs` files that no tab of either mode refers to
  (`TabFilesStore.pruneOrphans`), once per start, 30 s after the first page so it does not compete with its load.
- `BrowserController.navigate` sets `tab.url` before the page starts. A navigation that becomes a download
  (any `EngineUiHost.onDownloadRequested`, seen by the controller through its wrapper of the UI host) gives
  the tab back `BrowserTab.pageUrl`, the page it shows (`about:blank` if none yet), so a restored tab does
  not download the link again.

## Bookmarks

- `FavoriteItem`s are kept in folders: a folder is an item without a url, its contents point to it with
  `parent` (0 is the top level, `FavoritesRepository.ROOT`).
- The bookmarks of the built-in home page are the Home page folder (`FavoritesRepository.HOME_PAGE`, no row
  in the table: they are marked with `homePageBookmark`, hold no folders and are not in the top level).
- In a folder, folders come first, then bookmarks, each by `order` (the newest first among equal orders):
  new items go to the top, new home page bookmarks to the end.
- The home page shows the bookmarks of its folder in that order (a link's `order` is its place on the page)
  and leaves out those it has no room for. `HomePageLinks.load()` is called after bookmarks change.
- **Use the repository (`add`, `moveTo`, `move`, `delete` with the contents of a folder), not the DAO.**
- What the bookmarks screens show and do is in `BookmarksNavigator` (no views: a stack of screens, a folder,
  the form of a bookmark or folder, the choice of a folder, the search of all folders, the bookmarks files in
  Downloads and the ways to import one, rendered through its `Host`). The shells only draw it.
- Export and import use the HTML bookmarks file of Chrome, Firefox and Edge (`data/BookmarksHtml`, a pure
  reader and writer; the Home page folder is marked with `TVBRO_HOME_PAGE` on its H3).
  `FavoritesRepository.importBookmarks` holds the rules of the new folder and merge imports.
- `DeviceBookmarkFiles` (the navigator's `Files`) saves to and lists Downloads as downloads do (MediaStore
  from Android 11, which lists only the app's own files there) and opens the system picker.
- The TV bar keeps Bookmarks, Downloads and Incognito as buttons; History, Phone sync and Settings are in the
  `PopupMenuView` of its ⋮ button (`TvShell.showMoreMenu`).
- The TV shell shows the bookmarks in `BookmarksPanelView`, under the star of the bar, with the row menus in
  a `PopupMenuView` (both are `AnchoredOverlayView`s, which keep the focus inside them while open).
- The phone shell shows it in `PhoneBookmarksView` over the whole window, with the actions of a row in a
  `PhoneActionsSheet` and reordering by dragging. The Bookmark button of the menu sheet adds the page, or
  opens its bookmark.

## History

- `VisitedHistoryLogger` saves a visit (`onVisited` of the engine) after a few seconds, dropping the quick
  ones (redirects).
- A visit gets only a title received for its own url: engines report the visit when the page commits, before
  its title, and pages that change their url themselves (`history.pushState`) start no load, so
  `BrowserController` matches titles with the url of the engine (`webEngine.url`), not `tab.url`.
- What the history screens show and do is in `HistoryNavigator` (no views):
  - the whole history is loaded when a screen opens (`HistoryRepository.all()`; `trim` keeps it small) and
    searched in memory (each word of the query in the title or the url, ignoring case also outside ASCII,
    which SQLite's LIKE does not fold);
  - the options of a row, the selection mode (a long press) with Select all and Delete, Clear all.
- The TV shell shows `HistoryScreenView` over the window (History in the ⋮ menu of the bar), the phone shell
  `PhoneHistoryView` (its search field takes the place of the title). Both are inflated lazily.
- Rows are bound by `HistoryRowBinder`, which marks the words found.

## Favicons

- `FaviconsPool` (in `:app:common`) gives the icon of a host: from memory, from its file in the cache dir
  (`favicons/`, named in `HostConfig.favicon`), else from the network.
- `FaviconExtractor` reads the `<link>`s of the page's head and its web manifest (`/favicon.ico` is always
  the last candidate), and `FaviconExtractor.rank` orders them for `TARGET_SIZE`: the smallest at least
  that big, then the biggest from `MIN_SHARP_SIZE`, then those of unknown size, then the small ones. SVG is
  skipped (BitmapFactory cannot decode it).
- Up to a few are downloaded until one is sharp enough; icons are kept at most `MAX_STORED_SIZE`.
- Saved icon files are decoded directly from disk (`decodeIconFile`), without an intermediate byte array.
- One load per host runs at a time in the pool's own scope (callers only wait, so a recycled row cancels
  nothing), at most a few fetch at once, and a host whose page gave none is not asked again for 10 minutes.
- The icon a web engine reports (WebView's `onReceivedIcon`, mostly 16–32 px) is only provisional:
  `onEngineIcon` shows it at once (`get` gives it, the tab is updated), looks at the page and keeps the
  bigger one.
- A saved icon below `MIN_SHARP_SIZE` whose file is older than a week is looked up again in the background (a
  failed look touches the file); the UI shows the new one when it asks again.
- Nothing is written while incognito mode is on.
- The `favicons/` disk cache is capped (20 MB / 500 files, or 8 MB / 250 files on low-RAM devices):
  `FaviconsPool.trimDiskCache` runs with the cleanup of the tab files and every 20 writes, deletes stale
  `.tmp` files and evicts the least recently used icons. A used icon's file is touched at most once a day,
  except icons below `MIN_SHARP_SIZE` (their date schedules the next look) and in incognito mode.
- The app's requests here have timeouts, a browser User-Agent and follow redirects from http to https
  (`FaviconExtractor.open`).

## Home page

- `about:home` (`Config.HOME_URL_ALIAS`) is resolved by `HomePageUrl` in the core according to the home
  page mode; the built-in home page is identified by `Config.HOME_PAGE_URL` (kept for saved tabs, error
  pages, bookmarks, history, and ad blocking).
- The built-in home page is rendered natively by `HomeScreenView` (`view_home_screen.xml`) using the
  `?attr/tbColorDs…` design-system tokens, light/dark themes, D-pad focus and touch support, a single-source
  search engine picker synced with `Config.searchEngineURL`, a dynamic scrollable shortcut grid (with no
  8-item limit and an Add shortcut tile), and favicons from `FaviconsPool`.
- Home tabs do not instantiate a `WebView` or perform remote HTML/JS fetches; `HomePageLinks` updates the
  native grid directly via `StateFlow`, and `BrowserController` handles Back/Forward transitions between
  the native home screen and the tab's engine (`homeBehindEngine`, `engineBackFromHome`,
  `engineForwardFromHome`).
- Error pages (`error.html`, `warning-certificate.html`) still point their fallback Back button to
  `Config.HOME_PAGE_URL`; `BrowserController.TabEvents` intercepts that URL and opens the native home
  screen without hitting the network.
- Adding or editing home shortcuts uses `FavoriteEditorDialog` (`androidx.appcompat.app.AlertDialog` with
  the design-system dialog overlay, immediately visible fields, and URL validation).

## Error pages

- The certificate warning of WebView (`app/src/main/assets/pages/warning-certificate.html`) and the load
  error page (`app/common/src/main/assets/pages/error.html`) are HTML templates drawn with the tokens of the
  design system (light and dark through `prefers-color-scheme`, a phone layout under 600px).
- The engine fills their `{{name}}` holes with `ErrorPageTemplate.fill` (escaped values: localized strings
  of `:app:common`, the host, the error) before loading them, so they need no bridge to show the error. Only
  "Continue" of the certificate warning calls `SimpleBrowser.reloadWithSslTrust(token)`: the template
  carries a one-time token, and the accepted certificate is tied to the host and certificate of the last
  warning and consumed by the next matching error (`CertificateExceptions`).
- `LoadErrorPage.create` fills the load error page for a `LoadErrorKind` (insecure, dangerous, crashed,
  network, generic: the state of the page, which picks its glyph and buttons). WebView maps its errors to it
  (`WebViewLoadErrors`).
- WebView has no way to restyle its own error page: `WebViewEx.onReceivedError` (main frame only, not for the
  certificate warning) keeps the page, and when WebView's error page finishes loading the page is written over
  it with `document.write` (`WebViewLoadErrors.replaceDocumentScript`), which adds no history entry.
- The script of the page is in a function (the globals of WebView's page stay) and sets `TVBRO_errorPage`.
  When that is not set, the page is loaded with `loadDataWithBaseURL` instead.
- Safe Browsing of WebView is always on (not tied to ad blocking). A hit of the main frame
  (`onSafeBrowsingHit`) is answered with `backToSafety`, so the load fails with `ERROR_UNSAFE_RESOURCE`
  and the page of a dangerous site shows the threat type.
- When the renderer of WebView dies (`onRenderProcessGone`, which returns true: false ends the app), the
  engine drops its view. If Android killed it while the engine was paused (`!didCrash && paused`, for example
  under memory pressure or the app freezer), it leaves `lostPage` empty and skips `onEngineViewLost()`, so
  `BrowserController.onActivityResume()` recreates and restores the tab cleanly via `changeTab()` instead of
  showing a false crash screen. Otherwise, the current tab tells the core (`TabEngineEvents.onEngineViewLost`),
  which attaches a new view, and the engine shows the crashed page for the lost url in it (Reload loads it
  again). A background tab gets a new view, restored from its saved state, when it is shown.

## Settings

- What the settings screens show and do is in `SettingsNavigator` (no views): six categories (Search and home
  page, Sites, Appearance, Remote and cursor, which only the TV interface has, Advanced, About).
- Each category is a list of `Section`s of `Row`s: a `Choice` (`segmented` for 2 or 3 short options,
  else opened as a menu of options), a `Toggle`, a `Slider`, a `Field` of text with an optional button, an
  `Action`, the key of a `ShortcutKey`, a `Link`, `Info`.
- A row that depends on another setting is there only while it applies: the folder of downloads only where
  there is a picker of folders or one is chosen, the address of a custom search engine, the User-Agent string
  while Custom is chosen, the links or the address of the home page, the filter lists while ads are blocked,
  the update channel and a new version while updates are checked.
- The darkening of pages and the tracking protection show only where the engine supports them, the updates
  only in the generic build, the frame rate and the hint about found videos only in the TV interface.
- Settings that are read when the app starts (interface, theme, darkening, engine debugging) are marked After
  restart, and the screens offer Restart now while one differs from the value the process started with
  (`AppSettingsStore.rememberStartupValues`, called in `MainActivity.onCreate`), so nothing exits the app by
  itself.
- The navigator reaches the settings through its `Store` (`AppSettingsStore`: `Config`, `SettingsModel`,
  the ad block and update models). It makes the checks of the engine and the build, and writes through the
  paths that apply a setting: `SettingsModel.keepScreenOn`, `config.theme`, `setSearchEngineURL`, and
  `BrowserController.onSiteViewSettingsChanged` for the default site view and the User-Agent.
- `SettingsShellCallback` gives both shells the dialogs (turning engine debugging on asks first), the key
  capture (`ShortcutKeyDialog`, an AlertDialog with its own window, so keys do not reach the shortcuts of the
  activity; the navigation keys still move its focus), links in a new tab, the update dialog and the restart.
- Texts typed in fields are saved when the field loses the focus, on Done and when the screen closes.
- The TV shell shows `SettingsScreenView` over the window (Settings in the ⋮ menu of the bar): the categories
  on the left (the focused one is shown), its card on the right, its menus in the `PopupMenuView` of the
  shell (`Item.checked` marks the chosen option).
- The phone shell shows `PhoneSettingsView` (the list of categories, then the page of one; menus in the
  `PhoneActionsSheet`).
- Both draw the rows with `SettingsRowsView`, which keeps the view of each row by its id, so the focus stays
  when rows appear or go. The phone page lays `ThemeOverlay.SimpleBrowser.Settings.Phone` over it, which
  gives the `tbSettings…` size attributes their phone values (the TV ones are in `Theme.SimpleBrowser`).
- Switches, sliders and segments are drawn with `ds_switch_*`, `ds_slider_*` and `ds_settings_segment_bg`;
  there is no segmented button library.

## Home screen channels

- On Android TV 8+ (`HomeChannels.isSupported`: a TvProvider; the settings show them only there and in the TV
  interface) the app can publish three preview channels of `TvContract` (`channels` package), each off by
  default (Settings, Search and home page, Android TV home screen):
  - the bookmarks (`Config.channelBookmarksSource`: those of the home page, those right in one folder
    (`channelBookmarksFolder`, the top level too) or all of them, as `FavoritesRepository.channelBookmarks`
    gives them);
  - the open tabs (16:9 posters cut from their thumbnail files; none while incognito mode is on);
  - the finished downloads.
- `HomeChannels.sync` makes the channels of the given kinds what the settings say: an enabled one is created
  (`requestChannelBrowsable`; turning one on in the settings asks the system dialog when it is not shown yet)
  and a disabled one deleted, found by `COLUMN_INTERNAL_PROVIDER_ID` (no ids in prefs, so cleared data or a
  race leaves nothing behind; duplicate channels and programs are deleted).
- `HomeChannels.sync` caches `isSupported(context)` and fast-returns on non-TV devices or when
  `Config.homeChannelsMayExist` is false and requested channels are disabled (defaulting to true so fresh
  installs or cleared prefs still clean up once).
- `ChannelPublisher` queries `channels()` once per sync (including `COLUMN_APP_LINK_INTENT_URI`) instead of
  querying per kind or per channel, writes only the programs that differ, and a weight (the launcher puts heavier programs
  first) follows the place in the list, so a program added at the end changes no other. Downloads, whose new
  ones come first, weigh their id.
- Syncs run one at a time in all processes (a mutex and a lock on `channels.lock`).
- They run when `MainActivity` stops (after `tabWrites`, so the thumbnails are written), when a setting
  changes, and when a download is done (`Mode.UPDATE_EXISTING`: it only refreshes a channel that is there).
- Posters are drawn by the app (`ChannelPosters`, in `noBackupFilesDir` like the secret of the links: the
  posters of tabs show the open pages; favicons only from the app's cache, no network; a file named by a hash
  of what it shows, since the launcher keeps images by uri).
- Opaque posters use `RGB_565`, source bitmaps are recycled after use, and posters are written as
  `WEBP_LOSSY` on Android 11+ (`WEBP` before).
- Posters are served by the exported `ChannelPostersProvider` to the app and system apps only.
- A bookmark tile shows a tab with its url if there is one (`MainActivity.channelBookmarkIntent`), a tab tile
  switches to its tab (`channelTabIntent`), and a download tile goes to `ChannelLaunchActivity`, which
  checks the HMAC token of the link (a secret file of the app) and opens the file as OK on its row does, else
  the downloads screen.
- The provider and that activity run in the process of the app.

## Proxy

- The browser can go through an HTTP proxy (https sites through it with CONNECT) or a SOCKS5 one (Settings,
  Advanced; `Config.proxyEnabled`/`proxyType`/`proxyHost`/`proxyPort`).
- The login is in `Config.proxyUsername`/`proxyPassword`, kept in the prefs file `credentials.xml`, left
  out of backups by `backup_rules.xml` and `data_extraction_rules.xml`.
- `Config.proxy` (`net/ProxySettings.of`) is the proxy in use: null while it is off or its address is not
  complete. Only an HTTP proxy has a login (WebView cannot log in to a SOCKS one).
- Local addresses never go through it (`ProxySettings.BYPASS_DOMAINS` and `BYPASS_NETWORKS`, the same rules
  for the engine and the app), and nothing falls back to a direct connection when it fails: pages show the
  network error.
- `net/AppProxy` (in `:app:common`) holds the proxy of the process (`AppProxy.settings`).
  `browser/ProxySetup.start` sets it from the settings first in `SimpleBrowser.onCreate`, and
  `ProxySetup.apply` (called by `AppSettingsStore` after each change) gives a changed proxy to the engine
  (`WebEngineFactory.applyProxy`, `EngineSpecificSetting.PROXY`) and reloads the current page, so it applies
  at once.
- The engine applies `AppProxy.settings` in `initialize`, before any tab loads: WebView with
  `ProxyController` (`WebViewProxy`, no `DIRECT` rule; it checks the rules itself). When a proxy is active,
  WebView installs `assets/webrtc_proxy_guard.js` via `DOCUMENT_START_SCRIPT` (toggled dynamically by
  `WebViewProxy.apply`) to block WebRTC peer connections across all frames.
- **Never touch `ProxyController` before `initialize`**: it loads WebView. Feature checks of the engine
  may run earlier (`supportsIncognito`).
- The engine answers the login request of the proxy with the saved login unless it was refused
  (`WebViewEx.onReceivedHttpAuthRequest` for the proxy host). Proxy credentials auto-proceed only when the
  current page and its subresources have not targeted the proxy host, and HTTP auth dialogs cancel
  immediately for background or hidden tabs.
- The app's own requests (filter lists, updates, favicons, downloads) open connections with `AppProxy.open`,
  never `URL.openConnection()`: a proxy given to the connection is the only one the HTTP client of Android
  (OkHttp 2.7) uses, while after the proxies of a `ProxySelector` fail it tries a direct connection.
- The built-in player opens HTTP requests through `AppProxy.open` via `AppProxyHttpDataSource` (no direct
  fallback when the proxy fails), and the app installs no process-global `CookieHandler` / `CookieManager`.
- `AppProxy.install`'s default `ProxySelector` (web schemes only; sockets such as the sync connect directly)
  remains only as a fallback for any third-party code that opens HTTP connections itself.
- It also sets the default `Authenticator`, which answers only the proxies connections were opened with, once
  per request: OkHttp asks again without end while the proxy refuses the login of a tunnel.
- **The login is never put on a request (`Proxy-Authorization`)**: the client does not move it to the
  CONNECT, so it would go through the tunnel to the server, also after a redirect to https.
- That client answers a 407 of a tunnel on the same connection, so the app's https requests through a proxy
  with a login need a proxy that keeps the connection after the 407 (Squid does).
- The downloads process does not see later changes of the settings: the proxy goes with each start and resume
  command (`DownloadCommands.KEY_PROXY`) and stays with that download (`HttpDownloadTask`).
- `Utils.isLocalNetworkUrl` still resolves the hosts of pages locally, and external players get no proxy.

## Flavors and updates

- `BUILT_IN_AUTO_UPDATE` (a BuildConfig field) is true only for `generic`. `google` and `foss` have it
  false (`google`: auto-update violates Google Play policies). `foss` adds the `.foss` applicationId
  suffix.
- The auto-updater reads `latest_version.json` from `master` on GitHub. On stable releases,
  `.github/workflows/release.yml` generates `latest_version.json` from the signed APK checksum and
  attaches it to the GitHub Release (and workflow artifacts); `scripts/release.sh sync-latest <version>`
  opens a PR to publish it on protected `master` (see [`docs/releasing.md`](../releasing.md)). The
  published file has a single `release` channel; the update channel setting (`Config.updateChannel`)
  picks from the channels the file lists.
- `UpdateChecker` compares `latestVersionCode` with `BuildConfig.VERSION_CODE`, reads optional
  `changes_i18n` translations alongside default English `changes`, and validates the channel's `url`
  (`https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/...`, no userinfo or traversal).
  Downloads disable automatic redirects (allowing only `https` hops to `github.com` release downloads or
  `*.githubusercontent.com`), write into internal `cacheDir/updates/update.apk` (cleaning legacy
  `externalCacheDir` copies too), enforce a valid lowercase 64-hex `sha256` checksum while streaming
  (fail-closed), and verify package name, strictly newer version code, and matching signing certificates
  via `PackageManager.getPackageArchiveInfo` off the main thread before launching `ACTION_VIEW`.
- User-facing release notes live in `app/src/main/assets/notices/WHATS_NEW.md` (with localized variants
  such as `WHATS_NEW.pt.md` and `WHATS_NEW.es.md`), separate from the technical `CHANGELOG.md`. The
  update dialog (`dialog_update_available.xml`) and *About → What's new* (`showWhatsNewDialog`, available
  on every flavor including `google` and `foss`) format them with `ReleaseNotesFormatter` inside a
  D-pad scrollable `ScrollView`.
- When `SimpleBrowser` starts after upgrading from a previously saved `appVersionCodeMark > 0`,
  `MainActivity` shows a non-blocking toast pointing users to *Settings → About → What's new*.

## Usage statistics

- `UsageStats` (`AppContainer.usageStats`) tells PostHog which features are used. They are on by default, and
  can be turned off in the first-start notice or in *Settings → About → Share usage statistics*. `USAGE_STATS` (a BuildConfig field) is false for `foss`, which
  has neither the setting nor the token.
- The events are the `UsageEvent` enum and every one carries the same `UsageContext`. `record` takes nothing
  else, so that an address, a title or a text can not be sent. A new event or property needs `PRIVACY.md` (and
  its copy in `assets/notices`) changed first.
- `MainActivity` shows the notice (`showUsageNoticeDialog`) once the tabs are loaded, in normal mode only. It
  lists what is sent and what never is, and must be answered: while `UsageStats.noticeNeeded` is true nothing
  is sent or stored. Change its text (all languages) together with `PRIVACY.md`.
- The `usage_stats` prefs hold a random id while the statistics are on. Turning them off deletes it and keeps
  only an `off` mark. The file is left out of backups, so another device shows the notice itself. Nothing is recorded in incognito mode.
- There is no SDK: `UsageStatsSender` posts one small JSON per event through `AppProxy`, with a User-Agent that
  does not tell the device model. Events that fail are dropped; only the opening of the day is tried again.
- Events of debug builds have `debug: true`.

## Look

- Colors come from theme tokens: `?attr/tbColor…` attributes (`values/attrs.xml`) that
  `Theme.SimpleBrowser` maps to the semantic palette in `values/colors.xml` (night values in
  `values-night`).
- Layouts and drawables use the attributes, never hex colors or palette colors directly; code uses
  `Context.themeColor(R.attr…)`.
- Attributes need a themed (activity) context: do not inflate such views or drawables with the application
  context.
- A theme attribute does not resolve in `android:drawable` of a selector item (the drawable fails to load):
  put the color in a `<color>` or `<shape>` element inside the item.
- `ThemeResourcesTest` loads every drawable and color of the app with the app theme.
- The redesigned screens (the TV bar, the phone UI) use the tokens of the "Simple Browser" design system
  instead: `?attr/tbColorDs…` attributes named as in its `tokens.json` (mapped to `ds_…` palette colors,
  night values in `values-night`; `tbColorDsDanger` is only for the glyphs of an insecure connection, never
  a fill), `ds_…` dimens, the `Widget.SimpleBrowser.Text.Address`/`Toast`/`MenuItem`/`TabTitle`/
  `CountBadge` styles and the `ds_…` state drawables (focused also when hovered by the cursor, selected
  when activated or selected).
- The other screens keep the older `tbColor…` palette until they are redesigned.
- Widgets get their look from styles in `values/styles.xml`, set with `style="..."` on each view:
  - `Widget.SimpleBrowser.Button`/`Widget.SimpleBrowser.ImageButton` (the app button background;
    `.Ds.Segment`, `.Ds.Standalone` and `.Ds.Field` are the buttons of the redesigned bar,
    `.Ds.CursorMenu` the round buttons on the plate of the cursor menu);
  - `Widget.SimpleBrowser.Text.*` for text sizes (`Headline`, `Title`, `Subtitle`, `Body`, `Caption`,
    `Badge`; sizes in `values/dimens.xml`).
- These text styles set only `textSize`: a `textAppearance` would replace the default text color of the
  view.
- The theme sets no widget defaults (`buttonStyle` and others), so a view without a style keeps the platform
  look.
- Alert dialogs are the exception: `Theme.SimpleBrowser` sets `alertDialogTheme` to
  `ThemeOverlay.SimpleBrowser.Dialog.Alert` (the `ds_dialog_bg` window, ink text,
  `Widget.SimpleBrowser.DialogButton` buttons, `ds_menu_row_bg` list rows). So dialogs use
  `androidx.appcompat.app.AlertDialog`, never `android.app.AlertDialog` or `ProgressDialog`, which ignore
  it. `DialogThemeTest` checks the day and night looks.
- Repeated spacing values are dimens (`settings_content_padding`, `list_item_padding_*`).
- Icons are one vector per glyph with a role name (`ic_back`, `ic_close`, `ic_favorites`…): white paths
  and `android:tint="@color/icon_tint"`, which gives the icon color and the disabled one for a disabled view,
  so there are no per-color copies or selectors swapping images.
- A view that needs another color sets `app:tint` with a token (`tbColorIconSubtle` for the bookmark edit
  and delete buttons).
- An icon needed at another size in a `wrap_content` button gets a `layer-list` wrapper with the size, not
  a fixed view size: the button is then rounded to pixels like other icons of that size.

## Lists

- Lists are `RecyclerView`s with focusable rows (`Widget.SimpleBrowser.ListItem`: focusable,
  `list_item_bg_selector` background); there is no `ListView` left.
- The rows of the settings are the exception: they are a form (`SettingsRowsView`, see
  [Settings](#settings)), not a list.
- History and downloads are lists grouped by days (`widgets/datedlist`):
  - `DatedListAdapter`: a `ListAdapter` that builds the header rows from the items, diffed in the
    background; act on the new rows in the `submitItems` callback;
  - `StickyHeaderDecoration`: the pinned header of the top day with its shadow; items that are `isPinned`
    make a group of their own before the days, like the downloads in progress;
  - `ListDividerDecoration`: its color and height can be given;
  - `StickyHeaderLayoutManager`: scrolls a focused row out from under the pinned header.
- They are in a `NearestFocusRecyclerView`: focus coming into the list from another view (`nextFocus...`
  set to the list) goes to the row nearest to that view, as in a ListView, and a focus request made while the
  layout is pending keeps the row that got it.
