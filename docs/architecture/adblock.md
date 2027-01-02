# Ad blocking

The ad blocker lives in the `:adblock` module. The app-side glue lives in
`browser/adblock` in `:app`. See [AGENTS.md](../../AGENTS.md) for the rules.

## Module `:adblock`

- A dependency of `:app` only. It is plain Kotlin without `android.*`, so its tests run on the JVM:
  `./gradlew :adblock:testDebugUnitTest`.
- `-PadblockLists=<dir>` also parses the real `*.txt` lists of a directory, which are not in the repository.
- `AdblockBenchActivity` (`app/src/debug`, package `com.simplesoftware.browser.debug`), started with adb,
  measures the blocker on the lists and requests put into its external files dir. Build it with
  `-PdebugNotDebuggable`, because ART runs debuggable apps slower.

### Parsing

- `parser/FilterParser` reads lists in the Adblock Plus syntax line by line into `NetworkFilter`s and
  `CosmeticFilter`s.
- A filter with anything the parser does not support (an unknown option, scriptlets, procedural selectors,
  `:has()`, entities as the only domains) is skipped whole and counted in `ParseStats` by reason.
- Cosmetic selectors pass a linear state-machine validator (`isSafeCssSelector`) that tracks `'`, `"`,
  backslash escapes, `[]`, and `()`. Outside quoted strings it rejects `<!--`, `-->`, `/*`, `{`, `}`, `;`,
  and `@`; unbalanced delimiters and trailing `\` are always rejected, while those characters remain valid
  inside quotes.
- `ResourceType` holds the request types as bits of a mask.

### Public suffix list

- `psl/PublicSuffixList` gives the site (registrable domain) of a host, used for `third-party`.
- It loads the asset `adblock/psl.txt`, which `PublicSuffixListCompiler` makes from
  `adblock/psl/public_suffix_list.dat` (MPL-2.0).
- A new list is compiled with `-PupdatePsl`. The tests fail while the asset is older than the source.
- `.gitattributes` keeps the LF line ends of that file.
- Lookups use hash tables of offsets over the bytes, with no allocation per lookup.

### Compiled engine

- `FilterCompiler` turns the request filters into a `FilterEngine`: flat buffers (flags with the type bits,
  packed `patternMeta` encoding pool offset, pattern length, and `HAS_DOMAINS` with a sparse overflow table
  for patterns longer than 254 bytes or at offsets ≥ 8 MiB, sparse `(id, domainListOffset)` domain refs,
  domain lists as sorted 64-bit hashes) and four `engine/IndexTable`s (page exceptions, `important`, blocking
  with the important ones too, exceptions).
- Each `IndexTable` stores folded 16-bit hash tags (`ShortBuffer`) alongside 32-bit slots (`IntBuffer`) at
  ~1.20 slots per key (6 bytes per slot); lookups probe until an empty slot and verify every candidate whose
  tag matches so decisions stay identical despite 16-bit tag collisions.
- A filter is found by the hash of its host (`||host^`) or of its rarest whole token (hashed from its first
  16 characters; urls are tokenized in their first 2048 only when a token lookup is reached), or sits in the
  small bucket every request checks.
- `Scratch` defers `findHost()` until an `ANCHOR_HOST` filter is evaluated, defers `tokenize()` until a
  table with token slots is searched, short-circuits `sameSite` on equal hosts before PSL lookup, and skips
  `PatternMatcher` after `hostEquals` already matched a non-`match-case` `HOST_ONLY` filter.
- A filter found by a token keeps where the token is in its pattern (bits of its flags), so the pattern is
  checked only where the url has the token.
- The page exceptions, the exceptions and the important filters are asked only after a blocking filter matched.
- Empty `BLOCK` and `PAGE` tables return before `Scratch.prepare`.
- `PatternMatcher` matches patterns without regular expressions. A regex filter first needs its required
  literal (`RegexLiterals`) in the url, because `java.util.regex` goes through ICU and JNI on Android.
- The engine is immutable and thread-safe (a `ThreadLocal` scratch per thread, regexes compiled lazily into an
  `AtomicReferenceArray`). Its checks catch their own exceptions and block nothing.

### Element hiding

- Element hiding filters (`##`, `#@#`) go into `engine/CosmeticIndex`, built by `CosmeticCompiler`:
  - the selectors of sites, by the hash of each domain;
  - the generic selectors that start with a class or an id, by the hash of that name;
  - the rest (high generic), as one list.
- Excluded domains (`~site.com##`) are stored sparsely as sorted `(entryIndex, domainListOffset)` pairs;
  exceptions of a site (`site.com#@#`) apply to all of them. An exception without domains drops its selector
  everywhere. Dead selector bytes, dead exclusion domain lists, and unmatched `domain#@#selector` exceptions
  are omitted from the compiled engine.
- `FilterEngine.hidingStyles` gives the CSS of a page (its site's selectors and the high generic ones, the
  latter cached and preserved whenever site exceptions do not intersect `highSelectors`, plus a small bounded
  LRU cache for hosts that except high-generic selectors) in rules of 50 selectors, so one bad selector loses
  only its rule. It uses primitive ordered `Int` sets and thread-local scratch buffers for decoding selectors
  from mapped pools. It also says whether to ask for the generic ones.
- `$document`/`$elemhide` exceptions of the page give nothing; `$generichide` gives only the site's selectors.
- `genericHidingStyles` gives the CSS of the generic selectors of the classes and ids a page has (returning
  early before checking page exceptions when `hasGeneric` is false or both collections are empty).

### Engine file

- `engine/EngineFile` writes the engine atomically (temporary file streamed through a fixed 64 KB buffer with
  running CRC32, header backfilled via seek, fsync, rename) with a header: magic, `FORMAT_VERSION` (3), the
  fingerprint of the lists, and the CRC32 of the body. Sections support bytes, shorts (kind 4, 2-byte
  elements), ints, and longs, each padded to 8 bytes. `read(file)` maps the file read-only with
  `FileChannel.MapMode.READ_ONLY`, validates the header and CRC32 (via `CRC32.update(ByteBuffer)` looked up
  reflectively on API 26+/JDK 21 to keep `:adblock` free of `android.*`, with a fixed scratch-buffer streaming
  fallback for API 24-25), and slices little-endian `ByteBuffer`/`ShortBuffer`/`IntBuffer`/`LongBuffer` views
  directly over the mapping with no section copies onto the Java heap; `read(bytes)` wraps the array in a
  little-endian `ByteBuffer` and shares the same slicing path. All buffer reads use absolute indices so
  lookups never mutate positions across threads. `readHeader(file)` validates magic and version from only the
  32-byte header.
- A file of another version, damaged or truncated raises `AdblockFormatException`.
- **Raise `FORMAT_VERSION` whenever what is written changes.**
- **Raise `FilterCompiler.VERSION` (8) whenever the parser or the compiler give other arrays for the same lists.**
  The app mixes it into the fingerprint of its lists, so older engine files are built again.

### Benchmarks and oracle

- `-PadblockLists=<dir>` with a `requests.tsv` (see `tools/adblock-corpus`) also runs `EngineBenchmarkTest`.
- With `-PadblockOracle=<file>` it runs `OracleComparisonTest`. The oracle file holds the decisions of
  @ghostery/adblocker for the same lists and requests, written by `tools/adblock-corpus/oracle.mjs`, which runs
  it under node outside the repository.

## App side: `browser/adblock/AdBlockService`

- One per process of the app (`AppContainer.adBlock`), started by `SimpleBrowser.initAdBlocking`.
- `filesDir/adblock` holds:
  - `lists.json` (`FilterListsStore`): the lists turned on, the address of the user's own list, and the
    updates of each list;
  - `lists/<id>.txt.gz`: the downloaded lists, streamed straight through gzip on write and parsed in the
    same pass to build the engine without an uncompressed temp file or immediate decompression;
  - `engine.bin`.
- `start()` checks `Config.adBlockEnabled` first: when disabled, it does not load/rebuild `engine.bin` or
  spin the update loop. A `SharedPreferences.OnSharedPreferenceChangeListener` starts loading on re-enable
  and cancels active work on disable.
- At start it checks the 32-byte header fingerprint of `engine.bin` before loading the Public Suffix List
  or reading the body; when its fingerprint (the compiler version and the files of the enabled lists) fits,
  it maps `engine.bin`, else it builds the engine from the lists in the background.
- `BrowserController` waits for the load (not a build) up to a second before restoring tabs.
- Switching the regional list deletes the file and the metadata of the previous one.
- The engine is replaced by a write of a volatile reference.
- The service also deletes the file and the prefs of the old native library.

### Lists and updates

- `FilterListCatalog`: EasyList, EasyPrivacy, one regional list (the system language's by default), and the
  user's own list.
- `ListFetcher` downloads them with conditional requests when their `! Expires:` comes (1 to 7 days): right
  away on the first start, otherwise 30 s after start and then every 6 h while the process lives.
  Downloads run outside the global service lock so disabling ad blocking or cancelling aborts active
  `HttpURLConnection`s promptly, and `lists.json` is saved once per update batch.
- `HttpListFetcher` and `AdBlockService` enforce `ListFetcher.MAX_LIST_BYTES` (64 MB) via `LimitedInputStream`,
  and `AdBlockService` reads list lines with a `MAX_LINE_CHARS` (16 KB) cap instead of unbounded `useLines`
  (for both downloads and gzipped list reads).
- Downloaded `*.txt.gz.tmp` files stay pending until `compiler.build` and `engine.writeTo(engine.bin)`
  succeed (including on the `compilerDirty` fallback path, which builds with a fresh `FilterCompiler`
  reading pending temp files for new lists and existing `lists/<id>.txt.gz` for unchanged ones). On any
  failure (including `OutOfMemoryError`), pending temp files are deleted, the previous list files and engine
  stay intact, `failures` is incremented, and `lists.json` is saved.
- A failed download keeps the list, its date and the engine, and is tried again after 1 h, 6 h, then a day.
  A page of HTML counts as a failure.

### Requests

- Engines never ask the callbacks of a tab. The app sets `WebEngineFactory.adBlocker` (`EngineAdBlocker`,
  implemented by `AppEngineAdBlocker` with the `HostConfigRepository` given once).
- The decision uses the setting of the host of the tab's page, else `Config.adBlockEnabled` (cached via a
  `SharedPreferences.OnSharedPreferenceChangeListener` to avoid per-request preference locks), and is never
  on for the home page.
- Main-frame requests return early when `engine.blocksPages` is false.
- It is asked for every request of every tab, on the engine's threads.
- WebView gives it the Accept header (`ResourceType.guessFromAccept`: a mask of the types a request may be,
  never a ping) and the page of its tab. `WebViewEx` keeps the url of the main frame request before
  `onPageStarted` comes, and the page again when a navigation becomes a download.
- A blocked request gets an empty 403. WebView counts the blocks of the current tab only.
- Blocked-ad counter updates are coalesced: a leading update without IPC, then bursts are published at most
  every `BLOCKED_ADS_PUBLISH_DELAY_MS` (150 ms), without calling `canGoBack`/`canGoForward`.

### Element hiding in pages

- Element hiding has no setting of its own; it follows the ad blocking of the tab's page.
- A frame of `about:blank` or `about:srcdoc` gets the selectors of that page.
- `assets/element_hiding.js` runs in every frame: it puts the CSS of the page into one `<style>` at once, then
  collects the classes and ids of the elements (a `MutationObserver`, batches every 50 ms, each name once, at
  most 20000) and adds the CSS of their generic selectors. It keeps separate sets for classes and ids, stops
  observing class/id attributes after the name limit, and parses bridge names in a single pass.
- WebView runs it as a document start script (`WebViewElementHiding`; in `onPageStarted` and
  `onPageFinished` where `DOCUMENT_START_SCRIPT` is missing) that asks the synchronous
  `@JavascriptInterface` `TVBroHiding`, so the CSS is there before the elements.
- WebView runs no such script in frames of `about:blank` and `about:srcdoc`, so the script of their parent
  hides their elements (`api.frames`).
