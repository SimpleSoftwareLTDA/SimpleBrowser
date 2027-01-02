# Downloads

See [AGENTS.md](../../AGENTS.md) for the rules.

## Process and service

- `DownloadService` runs in the process of the app, so downloads go on while the browser switches between
  normal and incognito mode.
- `SimpleBrowser.onCreate` initializes nothing in processes the app does not know (`AppProcesses`: an
  unreadable process name is taken for the app).
- The browser reaches it through `AppContainer.downloadService` (`DownloadServiceClient`):
  `DownloadCommands` (start, cancel, pause, resume) in `Message`s of a `Messenger`, which wait until the
  service is bound. The service is in the same process, so a read end of a pipe in a command is the
  service's after it is sent.
- The activity keeps it bound only while it is started and a download is in progress or a downloads screen or
  panel is shown (`DownloadServiceNeed`). A row a dead process left in progress counts, so the service starts
  and marks it. Otherwise the service does not stay bound.
- While the browser is bound, the service is started too (`onBind`/`onRebind`). It stops itself only when
  nothing is bound, running or waiting for the database (`stopIfIdle`, a second after the last `onUnbind`).
  The launcher unbinds right after it sends a command, and a service that was only bound was destroyed before
  it handled it (its successor took the new row for one a dead process left).
- Nothing comes back through the binder: the database is the only state.

## Rows and state

- `DownloadLauncher` inserts the row of a new download before it sends the start. `Download.status` is one of
  in progress, paused, done, failed, cancelled; `error` keeps a reason (see `Download.Error`).
- The service writes the progress every second and the end. On its start it makes the downloads a dead process
  left in progress paused (resumable) or failed.
- `DownloadsModel` turns the Room flows into `DownloadItem` snapshots with speeds and `DownloadEvent`s
  (a download ended). The database is opened without multi-instance invalidation: only this process writes it.

## Engine and blob data

- Responses a web engine fetched itself and blob data are copied into a reliable pipe whose read end goes
  with the start command. A cut pipe fails the download.

## HTTP and resuming

- `HttpDownloads` requests files (redirects followed by hand up to 10 hops, non-`http(s)` redirects rejected,
  `Referer` computed on every hop with `ReferrerPolicy.strictOriginWhenCrossOrigin` (and suppressed after
  an `https` -> `http` downgrade), cookies sent only to the initial host case-insensitively and never after
  an `https` -> `http` downgrade, no content encoding).
- A download is resumable when the server gives byte ranges and its size. Pause keeps the file (pending in
  MediaStore on Android 11+), and resume asks for the rest with Range and If-Range (`decideRange`), and only when
  the partial file has a validator of its version: its strong ETag, else its Last-Modified (`ifRangeValidator`).
  Without a validator no Range is sent, and the whole file is downloaded again. A 206 or 416 whose ETag,
  Last-Modified or size differs from the stored one (a server that ignored If-Range) also starts the file again
  (`responseIsOtherVersion`), so the rest of another version is never appended to the partial file.
- Cookies are never stored: resume and "Download again" take them from the engine of the current tab
  (`BrowserShell.Host.downloadCommands`).
- Incognito downloads keep no `referer` in Room, pass `DownloadCommands.KEY_INCOGNITO`, and omit both
  `DOWNLOAD_URI` and `REFERER_URI` from MediaStore on Android 11+ (passing `KEY_REFERER` in memory only for
  HTTP requests). Non-incognito downloads write `ReferrerPolicy.stripFragmentAndUserInfo(download.url)` to
  `DOWNLOAD_URI` and `ReferrerPolicy.originOf(download.refererHeader)` to `REFERER_URI`.
- Release logs omit download filenames, paths, folder URIs, and document URIs (detailed messages are gated
  behind `BuildConfig.DEBUG`).

## Names

- The name of a download is chosen by `DownloadUtils.guessFileName`, then made safe by `DownloadUtils.safeFileName`.
- `DownloadUtils.safeFileName` also strips Unicode format and bidi control characters (`Character.FORMAT`,
  such as U+200E/200F, U+202A–202E, U+2066–2069, and U+FEFF).
- `DownloadUtils.ensureApkExtension` appends `.apk` when the normalized MIME type is
  `application/vnd.android.package-archive` and the filename does not already end with `.apk`. It is applied
  in `guessFileName`, `HttpDownloads.readFile`, `DownloadLauncher`, and `DownloadService`.
- It comes from the `Content-Disposition` header, else from the last segment of the path of the url. The header
  parameters are read in any order: `filename*` (RFC 5987, also RFC 2231 continuations) before `filename`,
  quoted or not, and RFC 2047 encoded words in `filename` are decoded.
- The extension of a name of the header is kept even when the type of the response says another one. The
  extension of a name of the url is kept too, unless it is one of a server handler (`download.aspx`,
  `get.php`) and the type gives the real one. A name without an extension gets the one of the type.
- For a download the service requests itself, the response replaces the name only when it has a
  `Content-Disposition` header (`HttpDownloads`).

## Where files go

- Files go to the public Downloads directory, or to a folder the user chose (Settings, Advanced) with the
  picker of the Storage Access Framework (`utils/DownloadFolder`).
- The chosen folder is a tree uri in `Config.downloadFolderUri` with a persisted grant. The option is there
  only where some app takes `ACTION_OPEN_DOCUMENT_TREE`; many TVs have none.
- The folder goes with each start and resume command (`DownloadCommands.KEY_FOLDER`, as the proxy does).
- `DownloadLauncher` sends it only while the grant is kept and the folder is there (a removed USB drive);
  else it tells the user and the file goes to Downloads.
- A lost grant does not come back, so the launcher also resets the setting. The service falls back too when it
  cannot create the document.
- The storage permission of Android 10 and older is asked only for Downloads.
- A new file never replaces one that is already there: if its name is taken, it gets the first free
  `name (1).ext`, `name (2).ext`, and so on (`DownloadUtils.uniqueFileName`). The names already there are the
  files of the Downloads directory (and MediaStore Downloads on Android 11+), or the children of the chosen
  folder. Before Android 11 the file is created with `createNewFile`, which fails if it appeared meanwhile.
  Downloads run on threads of their own, so new files are named and created one at a time.
- A download that is resumed or started again in its file reopens that file (`download.filepath`) and keeps
  its name.
- A document is created with the type of its extension (providers add the extension of the type to other
  names) and loses resuming when its provider gives no seekable file.
- `Download.filepath` is one of three kinds, told by the path and not by the version of Android
  (`utils/DownloadFiles`):
  - a path in Downloads (before Android 11);
  - a MediaStore uri (Android 11+);
  - a document of the chosen folder (deleted with `DocumentsContract.deleteDocument`, never pending).
- **Go through `DownloadFiles` for the file of a download.**

## Proxy

- A download keeps the proxy it was started with: the proxy goes with each start and resume command
  (`DownloadCommands.KEY_PROXY`) and stays with that download (`HttpDownloadTask`).
- See [Proxy](ui-and-settings.md#proxy).

## Screens

- What the downloads screens show and do is in `DownloadsNavigator` (no views). Its looks: the TV panel of the
  bar with the latest downloads, the TV screen and the phone page of all downloads, with filters by `Kind`.
- Its `Device` is `DeviceDownloads` (open, install, share, the Downloads folder through
  `DownloadFileActions`). Android TV sends intents no app handles to stubs that only show a toast; they count
  as none.
- The `google` flavor removes `REQUEST_INSTALL_PACKAGES` (`app/src/google/AndroidManifest.xml`) and sets
  `BuildConfig.CAN_INSTALL_APKS = false`, so downloaded APKs use `Action.OPEN` instead of `Action.INSTALL` and
  never call `ACTION_INSTALL_PACKAGE`.
- The TV shell shows `DownloadsPanelView` under the Downloads button of the bar (with a badge of the active
  downloads) and `DownloadsScreenView` over the window. The phone shell shows `PhoneDownloadsView`.
- Both screens are inflated lazily from a `ViewStub` (see [Cursor and Back](cursor-and-back.md#lazy-screens)).
- Rows are bound by `bindDownloadRow`, captions made by `DownloadRowText`.
- Downloads are lists grouped by days (`widgets/datedlist`, see [Lists](ui-and-settings.md#lists)).

## Files from a phone

- A paired phone can send files to the TV, which saves them as downloads. See [Sync](sync.md).
