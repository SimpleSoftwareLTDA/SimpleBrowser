# Virtual cursor, commands and Back

See [AGENTS.md](../../AGENTS.md) for the rules.

## Virtual cursor

- The cursor is an optional engine capability. An engine that supports it implements `VirtualCursorSupport`
  (cursor vs. direct navigation mode, the `CursorDrawerDelegate`), and the UI reaches it only through
  `webEngine.virtualCursor`.
- The WebView engine wraps every `WebViewEx` (and its fullscreen view) in its own `CursorLayout`.
- The activity's tabs container (`flWebViewContainer`) is a plain `FrameLayout`.
- When another tab is shown, `MainActivity.onRenderedTabChanged` turns the grab and direct navigation modes
  off.
- `CursorDrawerDelegate` (movement, the selection keys, press and grab state) leaves the work to the classes
  next to it:
  - `CursorRenderer` draws;
  - a `PointerEmulator` talks to the page;
  - `CursorScroller` scrolls at the edges (wheel events in mouse mode; in touch mode, the view scroll,
    the engine's `customScrollCallback`, then a mouse wheel `ACTION_SCROLL` fallback — never a synthetic
    touch drag);
  - `PinchZoomGesture` zooms.
- The appear animation of the cursor keeps its `ValueAnimator`, cancels the previous one before starting a new
  one, and cancels it when the cursor goes away.

### Input

- Input reaches the cursor through the `DPADNavigationEventsAdapter` of the surface, which gives it a
  direction vector (`setDirection`, each component in -1..1, (0, 0) stops) and forwards the selection keys
  (`dispatchKeyEvent`).
- The vector comes from one of two channels, the one engaged last (the other one while it is neutral):
  - the D-pad (the direction keys held and the hats of game controllers, whole steps);
  - the left sticks (analog: the deflection past a round dead zone with a response curve, only while
    "Navigate with joystick sticks" is on, `Config.disableMotionAxesDpadNavigation`).
- The cursor's speed ramps up with the acceleration setting and is scaled by the vector, so a new vector
  steers it without stopping it.
- The adapter consumes all joystick motion, since the platform turns unhandled joystick motion into D-pad keys
  of its own, and ignores the D-pad keys made of motion (`isSynthesizedFromMotion`: a joystick source, or a
  fallback key of a game controller).

### Keyboard of page fields

- `generic_injects.js` asks for the keyboard when an editable element gets the focus; while it is up
  `CursorLayout` leaves the keys to it.
- On TV, from Android 11 with WebView 139 or newer, the keyboard of a page field covers the page
  (`PageKeyboardInsets`): the engine gets the insets of the keyboard and shrinks only the visual viewport,
  like Chrome. Sites tell by `innerHeight > visualViewport.height` that the keyboard is up: when the page shrinks
  too, Instagram takes the focus off the recipient field of a new message. The injected script scrolls a focused
  field out from behind the keyboard.
- Everything else shrinks the window: the fields of the app, older systems and older WebViews.

### Hint about typing with the phone

- The first 3 times the keyboard opens for a page field the TV shell shows how to type with the remote of the
  Google TV app (`PhoneTypingHint`), at the top end. It takes no focus and no keys, and goes after 20 s or with
  the keyboard. The steps are always in Settings, Remote and cursor.
- Only where the TV has Google's remote service (not on Fire TV), and not while the phone is the keyboard. The
  plate needs Android 11, where the insets tell that the keyboard is up.

### Pointer emulation

- The emulator is a finger (`TouchEmulator`) or a mouse (`MouseEmulator`: hover, primary button press and
  release with the `ACTION_BUTTON_PRESS`/`RELEASE` events WebView needs, wheel scrolling of the element
  under the cursor), chosen by `CursorDrawerDelegate.pointerMode`.
- The engine sets the mouse for pages in a wide view, desktop or tablet (`SiteViewSupport.view`).
- The cursor surface is a `PointerTarget` (`CursorLayout`): synthetic hover and wheel events skip its D-pad
  adapter, and it gives the pixels of one wheel click of its engine.
- Switching the mode or turning the cursor off cancels the press, the hover and any active pinch in flight.

## Commands

- Browser actions triggered by the user from anywhere (hotkeys of `ShortcutMgr`, voice search) go through
  `browser/BrowserCommands`, which the activity implements.
- The buttons of the TV bar call `BrowserController` from the shell.

## Media keys and page media

- The media keys (play/pause, stop, rewind, fast forward) go to the engine, which runs
  `assets/media_controls.js` in every frame (players are mostly in iframes of other sites).
- WebView injects it (started by `webview_media.js`, reporting to `WebViewMediaControls`). The script reports
  the media of its frame, `MediaFrames` picks the frame (the one with a fullscreen video, else the one that
  started playing last), and the command goes to that frame only (its reply proxy).
- Engines that implement `MediaPlaybackSupport` (`webEngine.mediaPlayback`) also give the state of that media
  (`MediaState`: playing, position, duration, whether it is in the fullscreen view, from the reports of the
  script, `MediaReports`) and seek in it.

## Video mode

- The TV shell uses `MediaPlaybackSupport` for the video mode (`VideoModeController`, no views): while the
  page shows a video in fullscreen the cursor is hidden and the keys control the video.
  - Left and Right seek, faster while held, to where the key goes up.
  - OK plays and pauses.
  - Up and Down give the cursor back, and Back with that cursor hides it again (its callback is above the
    fullscreen one).
- `TvShell` enables video mode without showing `VideoOsdView` (`showOsd = false`), so remote commands
  control the fullscreen web video without overlapping the page's own player controls. The built-in
  player still shows `VideoOsdView`.
- The shell gets the keys first (`BrowserShell.dispatchKeyEvent`), and in fullscreen Back never reaches the
  engine views: the back callbacks decide.

## Videos of the page

- The videos of the page that other apps can play (`PageVideo`: a file a media element plays, or the manifest
  of an HLS or DASH stream, never `blob:` media) are found by `assets/page_videos.js` in every frame: the
  media elements and, through a `PerformanceObserver`, the `.m3u8` and `.mpd` files the page loads.
- WebView runs it with `media_controls.js`. Engines that implement `PageVideosSupport`
  (`webEngine.pageVideosSupport`) give them as a flow. The reports of the frames are kept together by
  `PageVideoList` (one address once, the variants of an HLS stream not apart, cleared when the page changes).
- The TV bar has a Videos button with their number (dimmed without videos, as Back and Forward are).
- Its `VideosPanelView` lists them. OK opens one in the built-in player (see [Player](player.md)). The row
  options open it in a player app chosen in the dialog of Android (`ExternalVideoPlayer`: the Referer of its
  frame, the User-Agent and the cookies of the engine, in `Browser.EXTRA_HEADERS` and the `headers` list of
  MX Player), or copy the address and download a file. The page keeps playing them as before.

### Hint about found videos

- When one of them starts to play with sound in the page (`mediaVideo`; the script reports `muted` too,
  `MediaState.muted`), the TV shell shows a hint plate for a few seconds, `PageVideoHintView`, at the top end
  where the Videos button is, also with the bar hidden. It takes no focus and no keys.
- Its rules are in `PageVideoHintController` (no views):
  - it shows after the video has played for 3 s while nothing covers the page (the shell checks the bar,
    panels, menus, screens, the player and fullscreen on each redraw);
  - never for short videos, at most once per page (the tab and its address without the fragment, kept in
    memory);
  - only while `Config.pageVideoHint` (Settings, Sites) is on.
- `TvShell`'s `pageCoveredDrawListener` is attached only while a page video hint is eligible (`mediaVideo`
  is not null, not fullscreen, activity resumed).
- Back while the hint shows (its callback is just above the one of the menu) opens the bar, then the Videos
  panel at the row of that video (`VideosPanelView.show` with `focusUrl`), so Back, OK plays it in the
  built-in player. The row of the video the page plays says "Playing on the page".

## Back

- Every Back (the BACK/ESCAPE key, the system back callback, the B button of game controllers, the right and
  back buttons of a mouse) goes through `BackNavigationEventsAdapter`.
- One press often comes through more than one of these channels, so an event of another channel within a
  second of the last one taken is the same press.
- It also handles the "long press B" mode of game controllers in the direct navigation mode (remotes still go
  back on a short press).
- The adapter feeds `MainActivity.screenBackDispatcher`, an own `OnBackPressedDispatcher` of the screen.
  Each overlay has an `OnBackPressedCallback` there that it enables while it is shown, registered in
  `onCreate` from the lowest priority (the menu) to the highest (the cursor modes, which come from
  `VirtualCursorSupport.cursorModes`).
- Voice input uses one shared `VoiceSearchHelper` per activity (`MainActivity.voiceSearchHelper`, exposed to
  the shells through `BrowserShell.Host.startVoiceSearch` / `startVoiceDictation`), so global, bookmarks and
  history voice input never fight over `SpeechRecognizer`. It registers its `ActivityResultLauncher`s with the
  activity lifecycle before `STARTED`, requests `RECORD_AUDIO` with rationale and permanently-denied
  settings guidance, checks `SpeechRecognizer.isRecognitionAvailable`, requests transient audio focus while
  listening, cancels then destroys the recognizer on `ON_STOP` or Back, and maps `SpeechRecognizer.ERROR_*`
  codes to localized toasts (`BrowserShell.showMessage`).
  From Android 11 voice input has its own plate (`view_voice_input_plate.xml`) at the bottom center of the
  window, with a cancel button, safe `systemBars` + `displayCutout` + `ime` insets, and animator checks.
  `PhoneBar` also offers voice search on the home prompt and while editing an empty address; Fire TV hides
  voice buttons consistently across bars, home, bookmarks and history and avoids broken Play Store links.
- **Never add overlay callbacks to the activity's `onBackPressedDispatcher`**: it has one always enabled
  callback that goes to the adapter.
- When something else has already handled a Back press in progress (the fullscreen view of WebView leaves
  fullscreen on BACK down), call `consumeCurrentPress()`.
- The shells register their callbacks through `BrowserShell.registerBackCallbacks(dispatcher, fullscreen,
  voiceSearch)`, with `fullscreen` (enabled while a page shows a fullscreen view) and `voiceSearch`
  (highest priority) at their places among them.

## Lazy screens

- Heavy screens and secondary overlays are `ViewStub`s, inflated on first use so cold startup does not build
  hidden view trees:
  - TV (`activity_main.xml`): page video hint, tab menu, site panel, bookmarks panel, downloads panel, videos
    panel, popup menu, cursor menu, downloads screen, history, settings, phone sync, built-in
    player (`stub_tv_*.xml`);
  - phone (`activity_main_phone.xml`): menu sheet, site sheet, tab switcher, bookmarks, downloads, history,
    phone sync, settings, actions sheet (`stub_phone_*.xml`).
- Each shell keeps the inflated view and inflates it through its stub, for example
  `downloadsScreen ?: (vb.stubDownloadsScreen.inflate() as DownloadsScreenView)`.
- **Whenever a lazy screen or overlay is inflated, the shell re-registers its Back callbacks in LIFO priority
  order** (`reregisterBackCallbacks()`), so the new overlay's callback takes its place in the order.
- `ViewStubLazyInflationTest` covers the lazy inflation.
