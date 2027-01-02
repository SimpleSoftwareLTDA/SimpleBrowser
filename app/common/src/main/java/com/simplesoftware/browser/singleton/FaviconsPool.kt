package com.simplesoftware.browser.singleton

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import android.util.LruCache
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.utils.FaviconExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The favicons of hosts: in memory, in files of [favIconsDir] (named in the host configs) and found on the
 * network in the HTML of a page (its `<link>`s and web manifest). Loads of one host are shared by all callers.
 */
object FaviconsPool {
    const val FAVICONS_DIR = "favicons"
    /**
     * The side icons are chosen for: the tiles of the home page (about 150 px on a 4K TV) and of the
     * home screen channels (about 134 px)
     */
    const val TARGET_SIZE = 128
    /** Bigger icons are scaled down to it before they are kept */
    const val MAX_STORED_SIZE = 192
    /** Smaller icons look blurry: more candidates are tried, and saved ones are looked up again later */
    const val MIN_SHARP_SIZE = 64
    private const val MAX_DOWNLOAD_ATTEMPTS = 4
    private const val MAX_ICON_BYTES = 1024 * 1024
    /** Max file size for skipping the bounds pre-pass when decoding an already-saved favicon. */
    private const val SINGLE_PASS_DECODE_MAX_BYTES = 64 * 1024L
    private const val MAX_PARALLEL_FETCHES = 4
    /** A host whose page gave no icon is not asked again for this long (lists bind its rows often) */
    private const val FAILURE_MEMORY_MS = 10 * 60 * 1000L
    private const val FAILURE_EVICT_THRESHOLD = 64
    /** A saved icon smaller than [MIN_SHARP_SIZE] is looked up again when its file is older */
    private const val UPGRADE_INTERVAL_MS = 7 * 24 * 60 * 60 * 1000L
    private val TAG: String = FaviconsPool::class.java.simpleName

    val faviconExtractor = FaviconExtractor()
    var databaseDelegate: DatabaseDelegate = object : DatabaseDelegate {}

    interface DatabaseDelegate {
        /** The favicon file of the host, null if it has none */
        suspend fun findFavicon(host: String): String? = null
        suspend fun setFavicon(host: String, fileName: String) {}
    }

    /** Finds the best icon of a page on the network (blocking); tests replace it */
    fun interface Fetcher {
        fun fetch(pageUrl: URL): Bitmap?
    }

    var fetcher: Fetcher = Fetcher { fetchFromNetwork(it) }

    /** [provisional]: reported by a web engine, the page was not looked at yet */
    private class Entry(val bitmap: Bitmap, val provisional: Boolean)

    const val DEFAULT_CACHE_SIZE_BYTES = 10 * 1024 * 1024
    const val LOW_RAM_CACHE_SIZE_BYTES = 3 * 1024 * 1024
    const val DEFAULT_DISK_CACHE_BYTES = 20L * 1024 * 1024
    const val LOW_RAM_DISK_CACHE_BYTES = 8L * 1024 * 1024
    const val DEFAULT_DISK_CACHE_FILES = 500
    const val LOW_RAM_DISK_CACHE_FILES = 250
    private const val DISK_TRIM_EVERY_WRITES = 20
    private const val STALE_TEMP_FILE_MS = 60 * 60 * 1000L
    private const val TOUCH_INTERVAL_MS = 24 * 60 * 60 * 1000L
    /** Devices with <= 2 GiB total RAM (common on Android TVs without ro.config.low_ram) use the smaller cache. */
    const val LOW_RAM_TOTAL_MEM_BYTES = 2L * 1024 * 1024 * 1024

    fun maxCacheSizeBytes(isLowRam: Boolean): Int =
        if (isLowRam) LOW_RAM_CACHE_SIZE_BYTES else DEFAULT_CACHE_SIZE_BYTES

    fun maxDiskCacheBytes(isLowRam: Boolean): Long =
        if (isLowRam) LOW_RAM_DISK_CACHE_BYTES else DEFAULT_DISK_CACHE_BYTES

    fun maxDiskCacheFiles(isLowRam: Boolean): Int =
        if (isLowRam) LOW_RAM_DISK_CACHE_FILES else DEFAULT_DISK_CACHE_FILES

    fun isLowRamMemory(isLowRamFlag: Boolean, totalMemBytes: Long): Boolean =
        isLowRamFlag || (totalMemBytes in 1..LOW_RAM_TOTAL_MEM_BYTES)

    private fun resolveIsLowRam(): Boolean {
        val am = AppContext.get().getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        return isLowRamMemory(am.isLowRamDevice, memInfo.totalMem)
    }

    private fun resolveMaxCacheSize(): Int = maxCacheSizeBytes(resolveIsLowRam())

    private val writesSinceTrim = AtomicInteger(0)

    private val cache: LruCache<String, Entry> by lazy {
        object : LruCache<String, Entry>(resolveMaxCacheSize()) {
            override fun sizeOf(key: String, value: Entry): Int {
                return value.bitmap.byteCount
            }
        }
    }

    /** Loads outlive their callers: a row that is recycled must not cancel the load of the other ones */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loads = HashMap<String, Deferred<Bitmap?>>()
    private val failures = ConcurrentHashMap<String, Long>()
    private val fetches = Semaphore(MAX_PARALLEL_FETCHES)
    private val sha1Digest = object : ThreadLocal<MessageDigest>() {
        override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-1")
    }

    private val Bitmap.side: Int get() = max(width, height)

    /** The icon of a host ("example.com") or of a page (an http or https url), null if none is found */
    suspend fun get(urlOrHost: String): Bitmap? {
        val isHttpUrl = isHttp(urlOrHost)
        val host: String
        if (isHttpUrl) {
            host = extractHost(urlOrHost) ?: return null
        } else {
            //not http or https
            if (urlOrHost.contains("://")) return null
            host = urlOrHost
        }
        if (host.isEmpty()) return null
        //a provisional icon is shown while onEngineIcon looks at the page
        cache.get(host)?.let { return it.bitmap }
        val pageUrls = try {
            if (isHttpUrl) {
                listOf(URL(urlOrHost))
            } else {
                listOf(URL("https://$host/"), URL("http://$host/"))
            }
        } catch (e: Exception) {
            return null
        }
        return load(host, pageUrls)
    }

    private fun extractHost(httpUrl: String): String? {
        val schemeEnd = httpUrl.indexOf("://")
        if (schemeEnd < 0) return null
        val start = schemeEnd + 3
        if (start >= httpUrl.length) return null
        var end = httpUrl.length
        var inIpv6 = false
        for (i in start until httpUrl.length) {
            val c = httpUrl[i]
            if (c == '[') {
                inIpv6 = true
            } else if (c == ']') {
                inIpv6 = false
            } else if (c == '/' || c == '?' || c == '#' || (!inIpv6 && c == ':')) {
                end = i
                break
            }
        }
        val authority = httpUrl.substring(start, end)
        val at = authority.lastIndexOf('@')
        val host = if (at >= 0) authority.substring(at + 1) else authority
        return host.takeIf { it.isNotEmpty() }
    }

    /**
     * Takes the icon a web engine reported for a page. It is shown at once ([onShown] is called when [get]
     * gives it), but the page's own icons are looked up too (engines report small ones): the bigger one is kept.
     */
    suspend fun onEngineIcon(url: String, icon: Bitmap, onShown: () -> Unit = {}) {
        if (!isHttp(url)) return
        val pageUrl = try { URL(url) } catch (e: Exception) { null } ?: return
        val host = pageUrl.host
        if (host.isNullOrEmpty()) return
        val engineIcon = scaleDown(icon)
        val known = cache.get(host)
        if (known != null && known.bitmap.side >= engineIcon.side) return
        if (known == null || known.provisional) {
            cache.put(host, Entry(engineIcon, provisional = true))
            onShown()
        }
        load(host, listOf(pageUrl))
        //still provisional when the page gave none
        val found = cache.get(host)
        if (found == null || found.provisional || found.bitmap.side < engineIcon.side) {
            if (AppContext.isDebugBuild()) Log.d(TAG, "onEngineIcon: the icon of the web engine is kept for $host")
            store(host, engineIcon)
        }
    }

    /** Drops cached bitmaps while retaining negative lookup backoff entries (for TRIM_MEMORY_UI_HIDDEN). */
    fun evictBitmaps() {
        cache.evictAll()
    }

    /** Returns an already-cached in-memory bitmap for [host] without disk or network I/O. */
    fun cachedBitmap(host: String): Bitmap? =
        if (host.isEmpty() || host.contains("://")) null else cache.get(host)?.bitmap

    /** Returns the already-saved PNG file on disk for [host], or null if missing. */
    suspend fun savedFile(host: String): File? {
        if (host.isEmpty() || host.contains("://")) return null
        val fileName = databaseDelegate.findFavicon(host) ?: return null
        return File(favIconsDir(), fileName).takeIf { it.isFile }
    }

    fun clear() {
        cache.evictAll()
        failures.clear()
    }

    fun favIconsDir(): String {
        return AppContext.get().cacheDir.absolutePath + File.separator + FAVICONS_DIR
    }

    private fun isHttp(url: String) = url.startsWith("http://", true) || url.startsWith("https://", true)

    private suspend fun load(host: String, pageUrls: List<URL>): Bitmap? {
        val deferred = synchronized(loads) {
            loads[host] ?: scope.async(start = CoroutineStart.LAZY) { doLoad(host, pageUrls) }.also { load ->
                loads[host] = load
                load.invokeOnCompletion { synchronized(loads) { if (loads[host] === load) loads.remove(host) } }
            }
        }
        deferred.start()
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (AppContext.isDebugBuild()) {
                Log.w(TAG, "load: $host", e)
            } else {
                Log.w(TAG, "load failed", e)
            }
            null
        }
    }

    private suspend fun doLoad(host: String, pageUrls: List<URL>): Bitmap? {
        cache.get(host)?.takeIf { !it.provisional }?.let { return it.bitmap }
        val fileName = databaseDelegate.findFavicon(host)
        if (fileName != null) {
            val file = File(favIconsDir(), fileName)
            //older versions saved icons of up to about 1000 px
            val stored = if (file.isFile) {
                try { decodeIconFile(file) } catch (e: Exception) { null }
            } else null
            if (stored != null) {
                cache.put(host, Entry(stored, provisional = false))
                val now = System.currentTimeMillis()
                val ageMs = now - file.lastModified()
                if (stored.side < MIN_SHARP_SIZE) {
                    //its date says when to look for a sharper one: using the icon must not change it
                    if (ageMs > UPGRADE_INTERVAL_MS) scope.launch { upgrade(host, pageUrls, file, stored) }
                } else if (ageMs > TOUCH_INTERVAL_MS && !AppContext.provideConfig().incognitoMode) {
                    //trimDiskCache evicts by date
                    file.setLastModified(now)
                }
                return stored
            }
        }
        val failedAt = failures[host]
        if (failedAt != null && System.currentTimeMillis() - failedAt < FAILURE_MEMORY_MS) {
            return cache.get(host)?.bitmap
        }
        val fetched = fetch(pageUrls)
        if (fetched == null) {
            if (AppContext.isDebugBuild()) Log.d(TAG, "load: no icon found for $host")
            val now = System.currentTimeMillis()
            failures[host] = now
            if (failures.size >= FAILURE_EVICT_THRESHOLD) {
                evictExpiredFailures(now)
            }
            //the web engine might have reported an icon meanwhile
            return cache.get(host)?.bitmap
        }
        failures.remove(host)
        store(host, fetched, previousFileName = fileName, knownPrevious = true)
        return fetched
    }

    /** Looks for a bigger icon than the small [stored] one; the UI shows it when it asks for the icon again */
    private suspend fun upgrade(host: String, pageUrls: List<URL>, file: File, stored: Bitmap) {
        val fetched = fetch(pageUrls)
        val current = cache.get(host)?.bitmap ?: stored
        if (fetched != null && fetched.side > current.side) {
            if (AppContext.isDebugBuild()) Log.d(TAG, "upgrade: a bigger icon found for $host")
            store(host, fetched, previousFileName = file.name, knownPrevious = true)
        } else {
            //not again for a while
            file.setLastModified(System.currentTimeMillis())
        }
    }

    private suspend fun fetch(pageUrls: List<URL>): Bitmap? = fetches.withPermit {
        for (pageUrl in pageUrls) {
            val bitmap = try {
                withContext(Dispatchers.IO) { fetcher.fetch(pageUrl) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (AppContext.isDebugBuild()) Log.d(TAG, "fetch: $pageUrl: $e")
                null
            }
            if (bitmap != null) return@withPermit scaleDown(bitmap)
        }
        null
    }

    private suspend fun store(
        host: String,
        bitmap: Bitmap,
        previousFileName: String? = null,
        knownPrevious: Boolean = false
    ) {
        cache.put(host, Entry(bitmap, provisional = false))
        if (AppContext.provideConfig().incognitoMode) return
        try {
            saveFavicon(host, bitmap, previousFileName, knownPrevious)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (AppContext.isDebugBuild()) {
                Log.w(TAG, "store: $host", e)
            } else {
                Log.w(TAG, "store failed", e)
            }
        }
    }

    private suspend fun saveFavicon(
        host: String,
        bitmap: Bitmap,
        previousFileName: String?,
        knownPrevious: Boolean
    ) {
        val previous = if (knownPrevious) previousFileName else databaseDelegate.findFavicon(host)
        val fileName = withContext(Dispatchers.IO) { writeFavicon(host, bitmap) } ?: return
        databaseDelegate.setFavicon(host, fileName)
        if (previous != null && previous != fileName) {
            withContext(Dispatchers.IO) { File(favIconsDir(), previous).delete() }
        }
    }

    private fun writeFavicon(host: String, bitmap: Bitmap): String? {
        val favIconsDir = File(favIconsDir())
        if (!favIconsDir.exists() && !favIconsDir.mkdirs()) return null
        val faviconFileName = fileNameOf(host)
        val faviconFile = File(favIconsDir, faviconFileName)
        //readers (the channels of the home screen) never see a half written file
        val tempFile = File(favIconsDir, "$faviconFileName.tmp")
        tempFile.outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        //renameTo does not replace a file on every file system
        if (!tempFile.renameTo(faviconFile) && !(faviconFile.delete() && tempFile.renameTo(faviconFile))) {
            tempFile.delete()
            return null
        }
        if (writesSinceTrim.incrementAndGet() >= DISK_TRIM_EVERY_WRITES) {
            writesSinceTrim.set(0)
            trimDiskCache(favIconsDir)
        }
        return faviconFileName
    }

    /** Size and date are read once: sorting would read them on every comparison, and they may change meanwhile */
    private class DiskIcon(val file: File, val bytes: Long, val modifiedMs: Long)

    /** Evicts stale temp files and oldest PNG favicons when the disk cache exceeds size or file count caps. */
    fun trimDiskCache(
        dir: File = File(favIconsDir()),
        maxBytes: Long? = null,
        maxFiles: Int? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (!dir.isDirectory) return 0
        val lowRam = if (maxBytes == null || maxFiles == null) resolveIsLowRam() else false
        val byteCap = maxBytes ?: maxDiskCacheBytes(lowRam)
        val fileCap = maxFiles ?: maxDiskCacheFiles(lowRam)
        val files = dir.listFiles() ?: return 0
        var removed = 0
        val icons = ArrayList<DiskIcon>(files.size)
        var totalBytes = 0L
        for (file in files) {
            if (!file.isFile) continue
            when {
                file.name.endsWith(".tmp") -> {
                    if (nowMs - file.lastModified() >= STALE_TEMP_FILE_MS && file.delete()) {
                        removed++
                    }
                }
                file.name.endsWith(".png") -> {
                    val icon = DiskIcon(file, file.length(), file.lastModified())
                    icons += icon
                    totalBytes += icon.bytes
                }
            }
        }
        if (totalBytes <= byteCap && icons.size <= fileCap) return removed
        icons.sortBy { it.modifiedMs }
        var remaining = icons.size
        for (icon in icons) {
            if (totalBytes <= byteCap && remaining <= fileCap) break
            if (icon.file.delete()) {
                totalBytes -= icon.bytes
                remaining--
                removed++
            }
        }
        return removed
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    private fun evictExpiredFailures(now: Long) {
        val it = failures.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value >= FAILURE_MEMORY_MS) {
                it.remove()
            }
        }
    }

    /** A stable name of the host's file (hashCode() of different hosts can be the same) */
    private fun fileNameOf(host: String): String {
        val md = sha1Digest.get()!!
        md.reset()
        val digest = md.digest(host.toByteArray())
        val chars = CharArray(20)
        for (i in 0 until 8) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        chars[16] = '.'
        chars[17] = 'p'
        chars[18] = 'n'
        chars[19] = 'g'
        return String(chars)
    }

    /** Tries the icons of the page from the most fitting one and gives the biggest of those it got */
    private fun fetchFromNetwork(pageUrl: URL): Bitmap? {
        val icons = faviconExtractor.extractFavIconsFromURL(pageUrl)
        var best: Bitmap? = null
        for (icon in FaviconExtractor.rank(icons, TARGET_SIZE, MIN_SHARP_SIZE).take(MAX_DOWNLOAD_ATTEMPTS)) {
            val bitmap = try {
                downloadIcon(icon.src)
            } catch (e: Exception) {
                if (AppContext.isDebugBuild()) Log.d(TAG, "fetchFromNetwork: ${icon.src}: $e")
                null
            } ?: continue
            if (best == null || bitmap.side > best.side) best = bitmap
            if (best.side >= MIN_SHARP_SIZE) break
        }
        return best
    }

    private fun downloadIcon(src: String): Bitmap? {
        val bytes = if (src.startsWith("data:", true)) {
            val comma = src.indexOf(',')
            if (comma < 0 || !src.substring(0, comma).endsWith(";base64", true)) return null
            Base64.decode(src.substring(comma + 1), Base64.DEFAULT)
        } else {
            val connection = FaviconExtractor.open(URL(src), "image/png,image/*;q=0.9,*/*;q=0.8")
            try {
                if (connection is HttpURLConnection && connection.responseCode >= 400) {
                    connection.errorStream?.close()
                    return null
                }
                connection.getInputStream().use { readLimited(it, connection.contentLength) } ?: return null
            } finally {
                (connection as? HttpURLConnection)?.disconnect()
            }
        }
        return decodeIcon(bytes)
    }

    private fun readLimited(input: InputStream, contentLength: Int = -1): ByteArray? {
        val initialSize = if (contentLength in 1..MAX_ICON_BYTES) contentLength else 4 * 1024
        val output = ByteArrayOutputStream(initialSize)
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) return output.toByteArray()
            if (output.size() + count > MAX_ICON_BYTES) return null
            output.write(buffer, 0, count)
        }
    }

    /** Decodes the picture once, at the smallest power of two scale still bigger than [MAX_STORED_SIZE] */
    private fun decodeIcon(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val sampleSize = calculateSampleSize(options)
        if (sampleSize <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = sampleSize
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { scaleDown(it) }
    }

    /** Decodes a saved icon file directly from disk; skips the bounds pre-pass for small saved icons. */
    private fun decodeIconFile(file: File): Bitmap? {
        val path = file.absolutePath
        if (file.length() in 1..SINGLE_PASS_DECODE_MAX_BYTES) {
            return BitmapFactory.decodeFile(path)?.let { scaleDown(it) }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        val sampleSize = calculateSampleSize(options)
        if (sampleSize <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = sampleSize
        return BitmapFactory.decodeFile(path, options)?.let { scaleDown(it) }
    }

    private fun calculateSampleSize(options: BitmapFactory.Options): Int {
        val side = max(options.outWidth, options.outHeight)
        if (side <= 0) return 0
        var sampleSize = 1
        while (side / (sampleSize * 2) >= MAX_STORED_SIZE) sampleSize *= 2
        return sampleSize
    }

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        if (bitmap.side <= MAX_STORED_SIZE) return bitmap
        val scale = MAX_STORED_SIZE.toFloat() / bitmap.side
        return Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
    }
}
