# Built-in player

See [AGENTS.md](../../AGENTS.md) for the rules. The videos of the page and the video mode are described in
[Cursor and Back](cursor-and-back.md).

## Why and where

- The TV shell plays the videos of pages (`PageVideo`) in a player of its own, on Media3 (ExoPlayer: HLS,
  DASH and files), because the engines draw video into the window (1080p on a 4K TV, at a high CPU cost in
  WebView) and the player gives it a `SurfaceView` layer of its own.
- It is a view over the whole window of the browser activity, `PlayerScreenView`, not an activity.
- The screen is inflated lazily from `stubPlayerScreen` (see [Lazy screens](cursor-and-back.md#lazy-screens)).

## `player/NativePlayer`

- No views. It wraps ExoPlayer, requests the video through `AppProxyHttpDataSource` (using `AppProxy.open`
  directly, with manual redirects up to 10 hops and non-`http(s)` redirects rejected), and tells its state
  as a flow. `Cookie` and `Referer` are excluded from default headers: on each hop `Referer` is computed
  with `ReferrerPolicy.strictOriginWhenCrossOrigin` (fragment and userinfo stripped, origin-only cross-origin,
  omitted on or after an `https` -> `http` downgrade), and `WebEngine.cookieReader()` is queried only when the initial
  video host matches `video.pageUrl`'s host, the hop host matches that host, and no `https` -> `http`
  downgrade has occurred. There is no process-global `CookieHandler` or shared `CookieManager`.
- **Audio focus:** the player takes the audio focus (other apps pause) and pauses when the audio output goes
  away, for example when a Bluetooth headset disconnects (`setAudioAttributes(..., true)`,
  `setHandleAudioBecomingNoisy(true)`).
- **Low-RAM devices:** on `ActivityManager.isLowRamDevice` or devices with `<= 2 GiB` total RAM it uses a
  bounded `DefaultLoadControl` (10 s min, 20 s max, 2 s for playback, 4 s after rebuffer, about 24 MB target
  buffer, no back buffer).
- **Playback position:** `PlaybackPositions` keeps where each video stopped in the `playback_positions`
  preferences: saved every 5 s while it plays and when it pauses, stops or is released, only from 5 s on, and
  removed when it ends or reaches 95% of its duration; live streams are not saved. A video opened from the
  beginning goes on from its saved position (checked against the duration once it is known). A video is known
  by the host of its page, the address of its frame without the fragment, the title of its frame and the path
  of its address without the query, else by the address of the page or of the video; only the 100 videos used
  last are kept. Incognito mode keeps none. A player restored after the activity stopped
  goes back to the position it stopped at.
- Each `NativePlayer` has its own MediaSession id (`SESSION_ID-<n>`), so two players open at the same time
  do not collide.
- **Retry after errors:** `PlaybackRetryPolicy` decides. After an error that a new attempt can fix (a
  timeout, a network failure, an unspecified I/O error, an HTTP 5xx, 408 or 429 answer, or a player behind
  the live window) the player prepares the video again up to 3 times, after 2 s, 4 s and 8 s. A video on
  demand goes on from where it stopped; a live stream, or a player behind the live window, starts at the
  live edge. While an attempt waits, the state shows buffering and no error; OK tries again at once. Other
  errors (decoder, parsing, DRM, other HTTP answers such as 404) show at once. The attempts count again
  only after 10 s of playback without an error. `release()`, which also runs before a new video, cancels
  the waiting attempt and the 10 s timer.

## MediaSession

- `NativePlayer` creates a Media3 `MediaSession` for the player, so remote and media keys and system media
  controllers can control it.
- The session exists only while the activity is resumed: `setResumed(false)` releases it and
  `setResumed(true)` creates it again. Media keys and controllers that the system sends to the session
  cannot start the video in the background. The media keys of the remote reach the app itself while it is in
  the foreground.

## Keys and menu

- The keys are those of the video mode (a `VideoModeController` of its own, whose host takes Down):
  - Left and Right seek;
  - OK plays and pauses;
  - Down (and the Menu key, which a Shield and many TVs keep to themselves) opens the menu;
  - Up shows the seek bar and the title for a while without changing the playback
    (`PlayerScreenView.dispatchPlayerKey()` takes Up before the `VideoModeController` and calls
    `VideoModeController.peek()`).
- The menu (`PlayerTracks`, in a `PopupMenuView` of the player) has:
  - the quality, the audio track, the subtitles and the speed (the speed chosen last is kept in
    `Config.playerPlaybackSpeed` and applied when the next video opens, `NativePlayer.open`; a missing or
    unsupported value means the normal speed, `PlayerTracks.supportedSpeed`);
  - the aspect ratio of the video (`PlayerScreenView.AspectRatio`: Fit, Fill or Zoom, applied to the
    `resizeMode` of the `PlayerView`, Fit for each video);
  - the repeat of the video (`NativePlayer.looping`, off for each video, not for live streams).
- The seek bar tells the menu with the hint "↓ Video settings".
- The media keys of the remote go to the player while it is open (`BrowserShell.onMediaCommand`).
- Back closes the menu, then the player (its callback is the highest).

## Opening and closing

- OK on a row of the Videos panel opens it (the video the page plays goes on from where it is; its options
  keep the other app).
- In the video mode, Down takes the fullscreen video of the page there, from where it is, when the engine
  knows its stream (`PageVideosSupport.mediaVideo`: `PageVideoMatch` of what `media_controls.js` reports
  the media plays and the videos of its frame).
- The page pauses its media (`MediaPlaybackSupport.pausePlayback`) and leaves fullscreen when the player
  opens.
- After `PlayerScreenView.show` reads the page's cookies, `TvShell` hides the WebView container
  (`View.INVISIBLE`, also kept hidden by `updateContentVisibility`) and calls
  `BrowserController.setPageSuspendedByOverlay(true)` to pause the engine behind the player.
  `BrowserController.onActivityResume` keeps the page paused while suspended (re-pausing after restoring a
  dropped view), and switching tabs clears the flag. Closing the player restores visibility and calls
  `setPageSuspendedByOverlay(false)`, which resumes the engine only while the activity is resumed.
- An error offers the video to another app.

## Screen on

- `PlaybackScreenOn` decides `keepScreenOn`: the screen stays on only while the video plays and there is no
  error, and only if the keep screen on setting is on (`Config.keepScreenOn`), as for the fullscreen view of
  a page.
- When the fullscreen view of a page opens, the screen stays on until the page reports the media of that view,
  unless the cached state already says its media is in fullscreen.

## Lifecycle

- `TvShell` forwards the activity lifecycle to the player screen.
- `PlayerScreenView.onStop()` releases ExoPlayer and the hardware decoders while keeping the screen open. It
  saves the video, position, track selection, speed and looping (`SuspendedPlayback`).
- `PlayerScreenView.onStart()` restores a player released in `onStop`, paused at its saved position
  (`playWhenReady = false`), with the saved tracks, speed and repeat.
- `onDestroy` closes the player screen.

## Autoplay

- `Config.allowAutoplayMedia` (off by default) lets the media of pages start without a user gesture:
  `BrowserController` applies it with `WebEngine.setAllowAutoplayMedia`, and WebView sets
  `mediaPlaybackRequiresUserGesture = !config.allowAutoplayMedia`.

## Frame rate

- With `Config.matchFrameRate` (Appearance, Screen; TV only, off by default) the player switches the display
  to the mode that fits the frame rate of the video track (`DisplayModeMatcher`, `FrameRateSwitcher`
  through the window's `preferredDisplayModeId`; Media3 then asks the surface for nothing).
- It gives the mode back when the player closes or the activity pauses.

## Proxy

- `AppProxyHttpDataSource` opens every HTTP connection through `AppProxy.open`, so the built-in player does
  not fall back to a direct connection when the proxy is down (see [Proxy](ui-and-settings.md#proxy)).
  External players get no proxy.

## Tests

- `AppProxyHttpDataSourceTest`: proxy enforcement (no direct fallback), manual redirects (http/https,
  non-http(s) rejection, redirect limit), per-hop `Referer` policy, cookie host/downgrade gating, `Range`
  requests, header stripping, transfer accounting, and close.
- `NativePlayerPlaybackTest`: the MIME type of streams, same-origin vs cross-origin/downgrade `Referer`,
  User-Agent and cookies sent with the video (local HTTP server), the frame rate strategy, start position,
  play, pause, seek, speed, repeat and release.
- `PlayerScreenViewTest`: opening and closing, Back, the title and caption, the menu and Back, the media
  keys, the error panel and opening the video in another app.
- `PlayerScreenViewSessionTest`, `FrameRateSwitcherTest`, `PlaybackScreenOnTest`, `NativePlayerTest`.
- `PlaybackPositionsTest`: the key of a video, what is saved, forgotten and resumed, and the cap of 100 videos.
- `NativePlayerPositionsTest`: opening at the saved position, and checking it against the duration.
- `PlaybackRetryPolicyTest` and `NativePlayerRetryTest`: which errors are tried again, the delays, and the attempts.
