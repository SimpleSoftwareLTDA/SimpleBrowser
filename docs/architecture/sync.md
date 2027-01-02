# Sync of a phone with a TV

A phone sends tabs and bookmarks to a paired TV over the local network (`sync` package, in `:app`).
See [AGENTS.md](../../AGENTS.md) for the rules.

## Roles

- The TV shell constructs sync components lazily and runs `SyncServer` (and NSD advertising via
  `SyncDiscovery`) only while the activity is started and there is at least one paired phone or pairing is
  open (starting immediately when pairing opens). `SyncSettings` writes `serverPort` only when it changes
  and generates `sync_device_id` only when advertising, pairing, or a session needs it.
- The phone is only a client (`SyncClient`).

## Pairing

- The TV screen `TvSyncScreenView` (Phone sync in the ⋮ menu of the bar) shows the QR code of a `SyncLink`:
  `https://sb.robsoncassiano.software/sync#…`, with the addresses and port of the TV and a one-time secret in
  the fragment.
- The camera opens it in the app through the App Link filter of `MainActivity`, verified by
  `public/.well-known/assetlinks.json` of the `tv-bro-web` repository, which lists the app packages and their
  signing keys.
- Else the page `public/sync/index.html` of the site opens there and hands the link to the app as
  `simplebrowser://sync#…`.
- `MainActivity` gives the link to `BrowserShell.handleSyncLink`. A link that was used already is ignored,
  because Android gives a recreated activity its first intent again.
- `SyncLink.parse` only accepts strict local IP literals (no DNS resolution, hostnames, public IPs,
  `0.0.0.0`, or loopback): RFC1918 IPv4 (`10/8`, `172.16/12`, `192.168/16`), IPv4 link-local
  (`169.254/16`), IPv6 ULA (`fc00::/7`), and IPv6 link-local (`fe80::/10`).
- Before pairing, `PhoneSyncNavigator` asks the user to confirm the TV name, addresses, and port (with a
  replacement warning when a pairing for the same `peerId` already exists). Cancelling does not call
  `SyncClient.pair` or mark the link used. `SyncClient.pair` re-validates the addresses, applies the
  5-second handshake timeout, and verifies `info.id == link.tvId` before saving the pairing.
- Debug builds log the pairing link of the TV (`SyncServer`). It can be opened on a phone with
  `adb shell am start -a android.intent.action.VIEW -d '<link>'` when no camera can scan it.
- Debug builds always get the `.dev` application id suffix (`app/build.gradle.kts`), so they install next to a
  release build.

## Encrypted channel

- `SyncChannel` uses **PROTOCOL = 2**. It starts with a handshake in the clear (nonces, Base64URL-encoded
  ephemeral ECDH P-256 X.509 public keys, and the pairing id when already paired); peer public keys are
  validated to lie on P-256 (invalid keys fail with `BAD_MESSAGE`). `SyncChannel.accept` takes a `suspend`
  key lookup to avoid blocking during handshake.
- **Upgrade note:** PROTOCOL = 2 is not wire-compatible with protocol 1 from v1.2.7; devices paired on
  v1.2.7 must be re-paired after upgrading (older clients receive `BAD_PROTOCOL`).
- Both sides combine the shared key (the secret of the QR code, then the pairing key the TV gives) with the
  ephemeral ECDH shared secret and derive per-direction AES-256-GCM keys with HKDF-SHA256 over the full
  length-prefixed transcript (protocol, pairing id or `"qr"`, both nonces, both public keys) for forward
  secrecy. Each direction reuses its `Cipher`, `SecretKeySpec`, IV array, and bounded chunk buffers, writing
  the 4-byte length prefix and ciphertext in one coalesced write.
- On the server, frames before the first validly decrypted AES-GCM frame are capped at `MAX_HANDSHAKE_FRAME`
  (4 KB). Frames larger than `REUSABLE_BUF_MAX` (256 KB) are read in 64 KB chunks rather than pre-allocating
  up to 8 MB before reading bytes. `SyncChannel.parse` enforces a linear JSON nesting depth limit
  (`MAX_JSON_DEPTH = 96`) before invoking `JSONObject`.
- `SyncServer` runs accepted sessions on a dedicated fixed-thread executor (shut down in `destroy()`),
  limiting total concurrent sessions to 4, sessions per IP address to 2, and unauthenticated sessions to 2.
  A single monotonic 15-second handshake deadline spans `accept()` through the initial `DeviceInfo`
  exchange (updating `soTimeout` with remaining time before every read).
- Open sessions are tracked with their `pairingId`. `SyncServer.stop()` closes all active sessions,
  forgetting a phone on the TV calls `closePairing(pairingId)` immediately after deleting the pairing, and
  every incoming request rechecks that the pairing still exists in the repository (else sends
  `UNKNOWN_PAIRING` and closes the socket).
- Both sides keep the pairing in `paired_devices` (`PairedDevicesRepository`). The key is wrapped by a key of
  the Android keystore (`SyncKeyStore`), so restored backups do not carry it.

## Requests

- `SyncRequests`: open tabs (http and https only), get all bookmarks, preview and replace bookmarks, send a
  file, forget.
- A TV tells the requests it handles (`DeviceInfo.capabilities`), so a new request is a capability and not a
  new `PROTOCOL` (the protocol is in the keys and the QR link).

## Files (`files.send`)

- "Send files" on the phone page, chosen with the picker of the system. The TV takes them from paired phones
  without asking.
- The TV answers ready, the phone sends sealed frames of bytes (`SyncChannel.sendBytes`, in the order of the
  messages) and an empty one at the end, and the TV answers with the name it saved.
- A TV that cannot go on sends an error and closes the connection (the phone checks `hasIncoming` between
  chunks).
- The TV makes the name safe (`safeFileName`: no folders; `freeFile` builds a `File` of it before Android 11)
  and takes the type of the extension.
- `PhoneFileReceiver` saves them as downloads: `DownloadLauncher.receive` inserts the row (url
  `tvbro-phone:<phone>`, so it is not downloaded again and its caption shows the phone; not resumable) and
  gives the write end of the reliable pipe of `StreamDownloadTask`, which the session fills
  (`closeWithError` when the file did not come whole, so the service drops it). The TV answers when the row
  ends.
- The storage permission of Android 10 and older is asked for and the phone told to send again (it does not
  wait for the dialog).

## Bookmarks

- Bookmarks go both ways as a `SyncBookmark` tree of what the user chose (`BookmarkSelection`), from the
  bookmarks of the phone, or from the tree the TV gives for the phone to take.
- `BookmarksReplacer` makes a folder chosen in full the same on the device that gets it, and only adds to a
  folder chosen in part.
- `LocalBookmarks` does it for both sides (the TV for a phone, the phone for bookmarks it takes):
  - in one transaction;
  - after a dry run that the phone showed to the user (refused if it would now change something else);
  - keeping the bookmarks of before in a `BookmarksBackup` for Undo (on the TV screen of the pairing, and on
    the screen of a TV on the phone).

## Phone page

- The phone page is `PhoneSyncView` drawing `PhoneSyncNavigator` (Send to TV in the menu sheet).
- It asks for the local network permission first.
- The TV sync screen and the phone sync page are inflated lazily from `ViewStub`s
  (see [Cursor and Back](cursor-and-back.md#lazy-screens)).

## Network

- Sync sockets connect directly; the proxy applies to web schemes only (see [Proxy](ui-and-settings.md#proxy)).
