package com.simplesoftware.browser.browser.adblock

import android.content.SharedPreferences
import android.os.Process
import android.util.Log
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.adblock.AdblockFormatException
import com.simplesoftware.browser.adblock.FilterCompiler
import com.simplesoftware.browser.adblock.FilterEngine
import com.simplesoftware.browser.adblock.parser.ParseStats
import com.simplesoftware.browser.adblock.psl.PublicSuffixList
import com.simplesoftware.browser.utils.traceSection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The ad blocker of the app: the [engine] compiled
 * from the enabled filter lists, its file, and the updates of the lists.
 *
 * Files in [dir]: `lists.json` ([FilterListsStore]), `lists/<id>.txt.gz` (the downloaded lists, kept gzipped
 * to save flash space and build the engine again without the network) and `engine.bin` (the compiled engine,
 * written atomically). The engine is replaced by a write of a volatile reference: checks running on the
 * threads of the web engines finish with the old one.
 *
 * A failed download keeps the list and its date and is tried again later (1 h, 6 h, then a day after); the
 * engine of the lists already there stays.
 */
class AdBlockService(
    private val dir: File,
    private val scope: CoroutineScope,
    private val config: Config,
    loadPsl: () -> PublicSuffixList,
    private val fetcher: ListFetcher = HttpListFetcher(),
    private val now: () -> Long = System::currentTimeMillis,
    language: String = Locale.getDefault().language,
) {
    data class ListState(
        val id: String, val title: String, val enabled: Boolean,
        /** The request filters the engine has of it */
        val filters: Int, val skipped: Int,
        /** 0: never downloaded */
        val lastUpdate: Long, val failed: Boolean,
    )

    data class Status(
        val loaded: Boolean = false,
        val updating: Boolean = false,
        /** The lists of the catalog, then the user's own list if it has an address */
        val lists: List<ListState> = emptyList(),
        val customUrl: String = "",
        /** The filters of the engine; 0 without one */
        val filters: Int = 0,
        /** The filters of the enabled lists that are not supported */
        val skipped: Int = 0,
        /** The latest successful update of an enabled list; 0: none */
        val lastUpdate: Long = 0,
    )

    @Volatile
    var engine: FilterEngine? = null
        private set

    private val statusFlow = MutableStateFlow(Status())
    val status: StateFlow<Status> = statusFlow.asStateFlow()

    private val store = FilterListsStore(File(dir, LISTS_FILE), language)
    private val engineFile = File(dir, ENGINE_FILE)
    private val listsDir = File(dir, LISTS_DIR)
    private val psl by lazy(loadPsl)
    /** Everything that reads or writes the store and the files */
    private val lock = Mutex()
    /** Guards lifecycle fields without blocking on [lock] */
    private val stateLock = Any()
    @Volatile
    private var loaded = CompletableDeferred<Unit>()
    @Volatile
    private var started = false
    private var scheduleUpdatesEnabled = false
    private var listeningToPrefs = false
    private var runJob: Job? = null
    private var storeLoaded = false
    private var updating = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == Config.ADBLOCK_ENABLED_PREF_KEY) {
            if (config.adBlockEnabled) {
                synchronized(stateLock) { startLocked() }
            } else {
                stopActive()
            }
        }
    }

    /**
     * Loads the engine (or builds it from the lists if its file is missing or older), then, if
     * [scheduleUpdates], updates the lists now and then while the process lives. When ad blocking is
     * disabled in [config], nothing is loaded or scheduled until it is turned back on.
     */
    fun start(scheduleUpdates: Boolean) {
        synchronized(stateLock) {
            scheduleUpdatesEnabled = scheduleUpdatesEnabled || scheduleUpdates
            if (!listeningToPrefs) {
                listeningToPrefs = true
                config.prefs.registerOnSharedPreferenceChangeListener(prefListener)
            }
            if (!config.adBlockEnabled) return
            startLocked()
        }
    }

    private fun startLocked() {
        if (started) return
        started = true
        val currentLoaded = CompletableDeferred<Unit>()
        loaded = currentLoaded
        val shouldSchedule = scheduleUpdatesEnabled
        runJob = scope.launch(Dispatchers.IO) {
            initialize(currentLoaded)
            if (!shouldSchedule || !isActive || !config.adBlockEnabled) return@launch
            //the first start downloads at once; later ones let the app and its pages start first
            val missing = lock.withLock { store.enabledSources().any { !listFile(it.id).exists() } }
            if (!missing) delay(START_DELAY_MS)
            while (isActive && config.adBlockEnabled) {
                update(force = false)
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    private fun stopActive() {
        val jobToCancel: Job?
        val deferredToComplete: CompletableDeferred<Unit>
        val shouldPublish: Boolean
        synchronized(stateLock) {
            if (!started && engine == null && !updating) return
            started = false
            jobToCancel = runJob
            runJob = null
            deferredToComplete = loaded
            shouldPublish = storeLoaded
        }
        jobToCancel?.cancel()
        deferredToComplete.complete(Unit)
        engine = null
        updating = false
        if (shouldPublish) {
            scope.launch(Dispatchers.IO) {
                lock.withLock {
                    if (!started && !config.adBlockEnabled) publish()
                }
            }
        }
    }

    /** Loads the engine from its file, or builds it again from the lists when the file does not fit them */
    suspend fun initialize() = initialize(loaded)

    private suspend fun initialize(targetLoaded: CompletableDeferred<Unit>) {
        var rebuildSources: List<FilterListInfo>? = null
        var rebuildFingerprint = 0L
        try {
            lock.withLock {
                if (!currentCoroutineContext().isActive) return
                migrateFromNativeLibrary()
                store.load()
                storeLoaded = true
                cleanStaleTempFiles()
                val sources = availableSources()
                val fp = if (sources.isEmpty()) 0L else fingerprint(sources)
                if (!loadEngine(sources, fp)) {
                    rebuildSources = sources
                    rebuildFingerprint = fp
                }
                publish(sources, isLoaded = true)
            }
        } finally {
            targetLoaded.complete(Unit)
        }
        val sources = rebuildSources
        val ctx = currentCoroutineContext()
        if (sources != null && ctx.isActive) {
            lock.withLock {
                if (ctx.isActive) {
                    rebuild(sources, rebuildFingerprint, publish = true) { ctx.isActive }
                }
            }
        }
    }

    /**
     * Waits for the engine file to be loaded (not for a build), at most [timeoutMs]: tabs should not start
     * loading before. Returns at once when the service was not started.
     */
    suspend fun awaitLoaded(timeoutMs: Long) {
        val deferred = synchronized(stateLock) { if (started) loaded else null } ?: return
        withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    /** Downloads the lists that are due (all enabled ones if [force]); false if a download failed */
    suspend fun update(force: Boolean): Boolean = withContext(Dispatchers.IO) {
        lock.withLock { updateLocked(force, only = null) }
    }

    fun setListEnabled(id: String, enabled: Boolean): Job = launchLocked {
        val changed = if (enabled) store.enabled.add(id) else store.enabled.remove(id)
        if (!changed) return@launchLocked
        store.save()
        if (enabled && !listFile(id).exists()) {
            updateLocked(force = false, only = id)
        } else {
            val sources = availableSources()
            rebuild(sources, if (sources.isEmpty()) 0L else fingerprint(sources), publish = true)
        }
    }

    /** Turns on the regional list [id] (null: none) and off the other regional ones */
    fun setRegionalList(id: String?): Job = launchLocked {
        val regional = FilterListCatalog.regional.map { it.id }.toSet()
        val before = store.enabled.toSet()
        store.enabled.removeAll(regional)
        if (id != null && id in regional) store.enabled += id
        if (store.enabled == before) return@launchLocked
        store.save()
        if (id != null && !listFile(id).exists()) {
            updateLocked(force = false, only = id)
        } else {
            val sources = availableSources()
            rebuild(sources, if (sources.isEmpty()) 0L else fingerprint(sources), publish = true)
        }
    }

    /** The address of the user's own list; "" for none */
    fun setCustomUrl(url: String): Job = launchLocked {
        val trimmed = url.trim()
        if (trimmed == store.customUrl) return@launchLocked
        store.customUrl = trimmed
        store.forget(FilterListCatalog.CUSTOM)
        listFile(FilterListCatalog.CUSTOM).delete()
        store.save()
        if (trimmed.isNotEmpty()) {
            updateLocked(force = true, only = FilterListCatalog.CUSTOM)
        } else {
            val sources = availableSources()
            rebuild(sources, if (sources.isEmpty()) 0L else fingerprint(sources), publish = true)
        }
    }

    private fun launchLocked(block: suspend () -> Unit): Job = scope.launch(Dispatchers.IO) {
        val deferred = synchronized(stateLock) { if (started) loaded else null }
        deferred?.await()
        lock.withLock {
            if (!storeLoaded) {
                store.load()
                storeLoaded = true
            }
            block()
        }
    }

    // --- Under the lock ---

    /** @return true when the engine of the file fits the lists, or there are no lists to build one of */
    private fun loadEngine(sources: List<FilterListInfo>, expectedFingerprint: Long): Boolean = traceSection("AdBlock.loadEngine") {
        if (sources.isEmpty()) {
            engine = null
            return@traceSection true
        }
        if (!engineFile.exists()) return@traceSection false
        return@traceSection try {
            if (FilterEngine.peekFingerprint(engineFile) != expectedFingerprint) return@traceSection false
            val loaded = FilterEngine.load(engineFile, psl)
            if (loaded.fingerprint != expectedFingerprint) return@traceSection false
            engine = loaded
            true
        } catch (e: AdblockFormatException) {
            Log.w(TAG, "The engine file can not be used: ${e.message}")
            engineFile.delete()
            false
        } catch (e: IOException) {
            Log.e(TAG, "Can not read the engine file", e)
            false
        }
    }

    private suspend fun updateLocked(force: Boolean, only: String?): Boolean {
        var ok = true
        var downloaded = false
        var startedUpdating = false
        var compiler: FilterCompiler? = null
        var compilerDirty = false
        val parsedIds = HashSet<String>()
        val tid = Process.myTid()
        var savedPriority: Int? = null
        var publishedSources: List<FilterListInfo>? = null
        try {
            val enabled = store.enabledSources()
            for (source in enabled) {
                if (!currentCoroutineContext().isActive) return false
                if (only != null && source.id != only) continue
                val meta = store.meta(source.id)
                val file = listFile(source.id)
                if (!force && !isDue(meta, file.exists())) continue
                if (!startedUpdating) {
                    cleanStaleTempFiles()
                    setUpdating(true)
                    startedUpdating = true
                }
                val temp = File(listsDir, source.id + ".txt.tmp")
                val gzTemp = File(listsDir, source.id + ".txt.gz.tmp")
                var parsedStats: ParseStats? = null
                try {
                    if (!listsDir.exists()) listsDir.mkdirs()
                    val result = fetcher.fetch(
                        source.url,
                        meta.etag.takeIf { file.exists() },
                        meta.lastModified.takeIf { file.exists() },
                        temp,
                    ) { input ->
                        // Validate header before creating gzTemp or feeding FilterCompiler
                        val prefix = ByteArray(HEADER_CHECK_BYTES)
                        val prefixLen = readPrefix(input, prefix)
                        checkPrefix(prefix, prefixLen)
                        if (savedPriority == null) {
                            savedPriority = Process.getThreadPriority(tid)
                            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                        }
                        val activeCompiler = if (!compilerDirty) {
                            compiler ?: FilterCompiler().also { compiler = it }
                        } else {
                            null
                        }
                        val combined = PrefixAndRemainderInputStream(prefix, prefixLen, input)
                        FileOutputStream(gzTemp).use { fos ->
                            BufferedOutputStream(fos, IO_BUFFER_BYTES).use { buffered ->
                                GZIPOutputStream(buffered, IO_BUFFER_BYTES).use { gzip ->
                                    if (activeCompiler != null) {
                                        try {
                                            TeeInputStream(combined, gzip).bufferedReader(Charsets.UTF_8).useLines { lines ->
                                                parsedStats = activeCompiler.addList(lines)
                                            }
                                        } catch (e: Throwable) {
                                            compilerDirty = true
                                            throw e
                                        }
                                    } else {
                                        combined.copyTo(gzip, IO_BUFFER_BYTES)
                                    }
                                    gzip.finish()
                                    buffered.flush()
                                    fos.fd.sync()
                                }
                            }
                        }
                    }
                    if (result is ListFetcher.Result.Downloaded) {
                        replace(gzTemp, file)
                        meta.etag = result.etag
                        meta.lastModified = result.lastModified
                        parsedStats?.let { stats ->
                            meta.filters = stats.network
                            meta.skipped = stats.skippedTotal
                            meta.expiresHours = stats.expiresHours
                            parsedIds += source.id
                        }
                        downloaded = true
                    }
                    meta.lastSuccess = now()
                    meta.failures = 0
                } catch (e: IOException) {
                    Log.w(TAG, "Can not update ${source.id}: $e")
                    meta.failures++
                    meta.lastAttempt = now()
                    ok = false
                } finally {
                    if (temp.exists()) temp.delete()
                    if (gzTemp.exists()) gzTemp.delete()
                }
                store.save()
            }
            val sources = enabled.filter { listFile(it.id).exists() }
            publishedSources = sources
            val fp = if (sources.isEmpty()) 0L else fingerprint(sources)
            val currentEngine = engine
            val ctx = currentCoroutineContext()
            if (!ctx.isActive) return false
            if (downloaded && !compilerDirty && compiler != null && sources.isNotEmpty() && parsedIds.isNotEmpty()) {
                if (savedPriority == null) {
                    savedPriority = Process.getThreadPriority(tid)
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                }
                finishBuild(compiler!!, sources, parsedIds, fp, publish = !startedUpdating) { ctx.isActive }
            } else if (downloaded || (sources.isNotEmpty() && currentEngine?.fingerprint != fp) || (sources.isEmpty() && currentEngine != null)) {
                rebuild(sources, fp, publish = !startedUpdating) { ctx.isActive }
            }
        } finally {
            savedPriority?.let { Process.setThreadPriority(tid, it) }
            if (startedUpdating) {
                updating = false
                publish(publishedSources)
            }
        }
        return ok
    }

    private fun cleanStaleTempFiles() {
        if (!listsDir.exists()) return
        listsDir.listFiles { f -> f.isFile && (f.name.endsWith(".txt.tmp") || f.name.endsWith(".gz.tmp")) }
            ?.forEach { it.delete() }
    }

    /** Whether the list should be downloaded now: its time came (or it is missing), and not too soon after a failure */
    private fun isDue(meta: ListMeta, exists: Boolean): Boolean {
        val time = now()
        if (meta.failures > 0 && time - meta.lastAttempt < RETRY_DELAYS_MS[minOf(meta.failures, RETRY_DELAYS_MS.size) - 1]) {
            return false
        }
        if (!exists) return true
        val hours = (meta.expiresHours ?: DEFAULT_INTERVAL_HOURS).coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)
        return time - meta.lastSuccess >= hours * HOUR_MS
    }

    private fun readPrefix(input: InputStream, dest: ByteArray): Int {
        var total = 0
        while (total < dest.size) {
            val read = input.read(dest, total, dest.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    /** A downloaded file must look like a list, not like the error page of a portal or a server */
    private fun checkPrefix(prefix: ByteArray, length: Int) {
        if (length == 0) throw IOException("empty list")
        if (String(prefix, 0, length).trimStart().startsWith("<")) throw IOException("not a filter list (HTML)")
    }

    private fun replace(temp: File, file: File) {
        if (temp.renameTo(file)) return
        file.delete()
        if (!temp.renameTo(file)) throw IOException("can not rename $temp")
    }

    private fun finishBuild(
        compiler: FilterCompiler,
        sources: List<FilterListInfo>,
        alreadyParsed: Set<String>,
        fp: Long,
        publish: Boolean,
        isActive: () -> Boolean = { true },
    ) = traceSection("AdBlock.rebuild") {
        finishBuildLocked(compiler, sources, alreadyParsed, fp, isActive)
        if (publish) publish(sources)
    }

    private fun finishBuildLocked(
        compiler: FilterCompiler,
        sources: List<FilterListInfo>,
        alreadyParsed: Set<String>,
        fp: Long,
        isActive: () -> Boolean,
    ) {
        try {
            var statsChanged = false
            for (source in sources) {
                if (source.id in alreadyParsed) continue
                if (!isActive()) return
                val stats = listFile(source.id).inputStream().use { raw ->
                    GZIPInputStream(raw, IO_BUFFER_BYTES).bufferedReader().useLines { compiler.addList(it) }
                }
                val meta = store.meta(source.id)
                if (meta.filters != stats.network || meta.skipped != stats.skippedTotal || meta.expiresHours != stats.expiresHours) {
                    meta.filters = stats.network
                    meta.skipped = stats.skippedTotal
                    meta.expiresHours = stats.expiresHours
                    statsChanged = true
                }
            }
            if (!isActive()) return
            val built = compiler.build(psl, fp)
            try {
                built.writeTo(engineFile)
            } catch (e: IOException) {
                //the engine still works until the process ends
                Log.e(TAG, "Can not write the engine file", e)
            }
            if (!isActive()) return
            engine = built
            if (statsChanged) store.save()
            Log.i(TAG, "Engine built: ${built.filterCount} filters of ${sources.map { it.id }}")
        } catch (e: Exception) {
            Log.e(TAG, "Can not build the engine", e)
        }
    }

    private fun rebuild(
        sources: List<FilterListInfo>,
        fp: Long,
        publish: Boolean,
        isActive: () -> Boolean = { true },
    ) = traceSection("AdBlock.rebuild") {
        if (sources.isEmpty()) {
            engine = null
            engineFile.delete()
            if (publish) publish(sources)
            return@traceSection
        }
        val tid = Process.myTid()
        val priority = Process.getThreadPriority(tid)
        try {
            //the pages being loaded come first on weak TVs
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            finishBuildLocked(FilterCompiler(), sources, emptySet(), fp, isActive)
        } finally {
            Process.setThreadPriority(tid, priority)
        }
        if (publish) publish(sources)
    }

    /** The enabled lists that were downloaded */
    private fun availableSources() = store.enabledSources().filter { listFile(it.id).exists() }

    /** Of the compiler and of the files of the lists the engine is built of */
    private fun fingerprint(sources: List<FilterListInfo>): Long {
        val key = StringBuilder("compiler ").append(FilterCompiler.VERSION)
        for (source in sources) {
            val file = listFile(source.id)
            key.append('|').append(source.id).append(' ').append(source.url).append(' ').append(file.length())
                .append(' ').append(file.lastModified())
        }
        val text = key.toString()
        val crc = CRC32()
        crc.update(text.toByteArray())
        return (text.hashCode().toLong() shl 32) xor crc.value
    }

    private fun listFile(id: String) = File(listsDir, "$id.txt.gz")

    private fun setUpdating(value: Boolean) {
        updating = value
        publish()
    }

    private fun publish(availableSources: List<FilterListInfo>? = null, isLoaded: Boolean = loaded.isCompleted) {
        val enabled = store.enabledSources()
        val lists = FilterListCatalog.lists.map { info ->
            val meta = store.meta(info.id)
            ListState(info.id, info.title, info.id in store.enabled, meta.filters, meta.skipped, meta.lastSuccess,
                meta.failures > 0)
        }.toMutableList()
        if (store.customUrl.isNotEmpty()) {
            val meta = store.meta(FilterListCatalog.CUSTOM)
            lists += ListState(FilterListCatalog.CUSTOM, store.customUrl, true, meta.filters, meta.skipped,
                meta.lastSuccess, meta.failures > 0)
        }
        val available = (availableSources ?: enabled.filter { listFile(it.id).exists() }).map { store.meta(it.id) }
        statusFlow.value = Status(
            loaded = isLoaded, updating = updating, lists = lists, customUrl = store.customUrl,
            filters = engine?.filterCount ?: 0, skipped = available.sumOf { it.skipped },
            lastUpdate = enabled.maxOfOrNull { store.meta(it.id).lastSuccess } ?: 0,
        )
    }

    /** The files and settings of the native library this replaced */
    private fun migrateFromNativeLibrary() {
        dir.parentFile?.let { File(it, OLD_ENGINE_FILE).delete() }
        val prefs = config.prefs
        if (prefs.contains(OLD_LIST_URL_KEY) || prefs.contains(OLD_LAST_UPDATE_KEY)) {
            prefs.edit().remove(OLD_LIST_URL_KEY).remove(OLD_LAST_UPDATE_KEY).apply()
        }
    }

    private class PrefixAndRemainderInputStream(
        private val prefix: ByteArray,
        private val prefixLength: Int,
        private val remainder: InputStream,
    ) : InputStream() {
        private var pos = 0

        override fun read(): Int {
            if (pos < prefixLength) return prefix[pos++].toInt() and 0xFF
            return remainder.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos < prefixLength) {
                val count = minOf(len, prefixLength - pos)
                prefix.copyInto(b, off, pos, pos + count)
                pos += count
                return count
            }
            return remainder.read(b, off, len)
        }
    }

    private class TeeInputStream(
        private val source: InputStream,
        private val sink: OutputStream,
    ) : InputStream() {
        override fun read(): Int {
            val value = source.read()
            if (value >= 0) sink.write(value)
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = source.read(b, off, len)
            if (read > 0) sink.write(b, off, read)
            return read
        }
    }

    companion object {
        private const val TAG = "AdBlockService"
        const val LISTS_FILE = "lists.json"
        const val ENGINE_FILE = "engine.bin"
        const val LISTS_DIR = "lists"
        const val OLD_ENGINE_FILE = "adblock_ser.dat"
        const val OLD_LIST_URL_KEY = "adblock_list_url"
        const val OLD_LAST_UPDATE_KEY = "adblock_last_update"

        private const val HEADER_CHECK_BYTES = 512
        private const val IO_BUFFER_BYTES = ListFetcher.IO_BUFFER_BYTES
        private const val HOUR_MS = 60 * 60 * 1000L
        private const val START_DELAY_MS = 30_000L
        private const val CHECK_INTERVAL_MS = 6 * HOUR_MS
        private const val DEFAULT_INTERVAL_HOURS = 4 * 24
        private const val MIN_INTERVAL_HOURS = 24
        private const val MAX_INTERVAL_HOURS = 7 * 24
        /** After the first, second and further failures in a row */
        private val RETRY_DELAYS_MS = longArrayOf(HOUR_MS, 6 * HOUR_MS, 24 * HOUR_MS)
    }
}
