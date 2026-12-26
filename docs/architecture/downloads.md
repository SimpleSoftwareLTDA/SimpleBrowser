# Downloads

See [AGENTS.md](../../AGENTS.md) for the rules.

## Process and service

- `DownloadService` runs in its own process (`:downloads`, see the manifest), so downloads go on while the
  browser switches between its normal and `:incognito` processes (which kill each other), and both can start
  them.
- `SimpleBrowser.onCreate` initializes only the database and the notification channel there, and nothing in
  processes the app does not know (`AppProcesses`: an unreadable process name is taken for the browser).
- The browser processes reach it through `AppContainer.downloadService` (`DownloadServiceClient`):
  `DownloadCommands` (start, cancel, pause, resume) in `Message`s of a `Messenger`, which wait until the
  service is bound.
- The activity keeps it bound only while it is started and a download is in progress or a downloads screen or
  panel is shown (`DownloadServiceNeed`). A row a dead process left in progress counts, so the service starts
  and marks it. Otherwise the process does not run.
- While a browser is bound, the service is started too (`onBind`/`onRebind`). It stops itself only when
  nothing is bound, running or waiting for the database (`stopIfIdle`, a second after the last `onUnbind`).
  The launcher unbinds right after it sends a command, and a service that was only bound was destroyed before
  it handled it (its successor took the new row for one a dead process left).
- Nothing comes back through the binder: the database is the only state.

## Rows and state

- `DownloadLauncher` inserts the row of a new download before it sends the start. `Download.status` is one of
  in progress, paused, done, failed, cancelled; `error` keeps a reason (see `Download.Error`).
- The service writes the progress every second and the end. On its start it makes the downloads a dead process
  left in progress paused (resumable) or failed.
- `AppDatabase` is opened with multi-instance invalidation, so the Room flows of the browser processes see
  these writes. `DownloadsModel` turns them into `DownloadItem` snapshots with speeds and `DownloadEvent`s
  (a download ended).

## Data that cannot cross processes

- Responses a web engine fetched itself and blob data cannot cross processes. The launcher copies them into a
  reliable pipe whose read end goes with the start command (its own copy is closed without a status, see
  `DownloadServiceClient`). A cut pipe fails the download.

## HTTP and resuming

- `HttpDownloads` requests files (redirects followed by hand, cookies only to the host of the site, no content
  encoding).
- A download is resumable when the server gives byte ranges and its size. Pause keeps the file (pending in
  MediaStore on Android 11+), and resume asks for the rest with Range and If-Range (`decideRange`), and only when
  the partial file has a validator of its version: its strong ETag, else its Last-Modified (`ifRangeValidator`).
  Without a validator no Range is sent, and the whole file is downloaded again. A 206 or 416 whose ETag,
  Last-Modified or size differs from the stored one (a server that ignored If-Range) also starts the file again
  (`responseIsOtherVersion`), so the rest of another version is never appended to the partial file.
- Cookies are never stored: resume and "Download again" take them from the engine of the current tab
  (`BrowserShell.Host.downloadCommands`).
- Incognito downloads keep no `referer` (the page they came from).

## Where files go

- Files go to the public Downloads directory, or to a folder the user chose (Settings, Advanced) with the
  picker of the Storage Access Framework (`utils/DownloadFolder`).
- The chosen folder is a tree uri in `Config.downloadFolderUri` with a persisted grant, which the downloads
  process shares. The option is there only where some app takes `ACTION_OPEN_DOCUMENT_TREE`; many TVs have none.
- The folder goes with each start and resume command (`DownloadCommands.KEY_FOLDER`, as the proxy does).
- `DownloadLauncher` sends it only while the grant is kept and the folder is there (a removed USB drive);
  else it tells the user and the file goes to Downloads.
- A lost grant does not come back, so the launcher also resets the setting. The service falls back too when it
  cannot create the document.
- The storage permission of Android 10 and older is asked only for Downloads.
- A document is created with the type of its extension (providers add the extension of the type to other
  names) and loses resuming when its provider gives no seekable file.
- `Download.filepath` is one of three kinds, told by the path and not by the version of Android
  (`utils/DownloadFiles`):
  - a path in Downloads (before Android 11);
  - a MediaStore uri (Android 11+);
  - a document of the chosen folder (deleted with `DocumentsContract.deleteDocument`, never pending).
- **Go through `DownloadFiles` for the file of a download.**

## Proxy

- The downloads process does not see later changes of the settings: the proxy goes with each start and resume
  command (`DownloadCommands.KEY_PROXY`) and stays with that download (`HttpDownloadTask`).
- See [Proxy](ui-and-settings.md#proxy).

## Screens

- What the downloads screens show and do is in `DownloadsNavigator` (no views). Its looks: the TV panel of the
  bar with the latest downloads, the TV screen and the phone page of all downloads, with filters by `Kind`.
- Its `Device` is `DeviceDownloads` (open, install, share, the Downloads folder through
  `DownloadFileActions`). Android TV sends intents no app handles to stubs that only show a toast; they count
  as none.
- The TV shell shows `DownloadsPanelView` under the Downloads button of the bar (with a badge of the active
  downloads) and `DownloadsScreenView` over the window. The phone shell shows `PhoneDownloadsView`.
- Both screens are inflated lazily from a `ViewStub` (see [Cursor and Back](cursor-and-back.md#lazy-screens)).
- Rows are bound by `bindDownloadRow`, captions made by `DownloadRowText`.
- Downloads are lists grouped by days (`widgets/datedlist`, see [Lists](ui-and-settings.md#lists)).

## Files from a phone

- A paired phone can send files to the TV, which saves them as downloads. See [Sync](sync.md).
