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
import java.io.InputStreamReader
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
    /** Everything that reads or writes the store, files, and engine transitions */
    private val lock = Mutex()
    /** Serializes list download batches without holding [lock] across blocking network I/O */
    private val updateLock = Mutex()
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
        fetcher.cancel()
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
        updateWithLock(force, only = null)
    }

    fun setListEnabled(id: String, enabled: Boolean): Job = launchConfigChange {
        val changed = if (enabled) store.enabled.add(id) else store.enabled.remove(id)
        if (!changed) return@launchConfigChange null
        store.save()
        if (enabled && !listFile(id).exists()) {
            PendingUpdate(force = false, only = id)
        } else {
            val sources = availableSources()
            rebuild(sources, if (sources.isEmpty()) 0L else fingerprint(sources), publish = true)
            null
        }
    }

    /** Turns on the regional list [id] (null: none) and off the other regional ones */
    fun setRegionalList(id: String?): Job = launchConfigChange {
        val regional = FilterListCatalog.regional.map { it.id }.toSet()
        val before = store.enabled.toSet()
        store.enabled.removeAll(regional)
        if (id != null && id in regional) store.enabled += id
        if (store.enabled == before) return@launchConfigChange null
        val removed = before.filter { it in regional && it != id }
        removed.forEach(store::forget)
        store.save()
        removed.forEach { listFile(it).delete() }
        if (id != null && !listFile(id).exists()) {
            PendingUpdate(force = false, only = id)
        } else {
            val sources = availableSources()
            rebuild(sources, if (sources.isEmpty()) 0L else fingerprint(sources), publish = true)
            null
        }
    }

    /** The address of the user's own list; "" for none */
    fun setCustomUrl(url: String): Job = launchConfigChange {
        val trimmed = url.trim()
        if (trimmed == store.customUrl) return@launchConfigChange null
        store.customUrl = trimmed
        store.forget(FilterListCatalog.CUSTOM)
        listFile(FilterListCatalog.CUSTOM).delete()
        store.save()
        if (trimmed.isNotEmpty()) {
            PendingUpdate(force = true, only = FilterListCatalog.CUSTOM)
        } else {
            val sources = availableSources()
            rebuild(sources, if (sources.isEmpty()) 0L else fingerprint(sources), publish = true)
            null
        }
    }

    private class PendingUpdate(val force: Boolean, val only: String?)

    private fun launchConfigChange(block: suspend () -> PendingUpdate?): Job = scope.launch(Dispatchers.IO) {
        val deferred = synchronized(stateLock) { if (started) loaded else null }
        deferred?.await()
        val pending = lock.withLock {
            if (!storeLoaded) {
                store.load()
                storeLoaded = true
            }
            block()
        }
        if (pending != null) {
            updateWithLock(pending.force, pending.only)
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

    private class DueList(
        val source: FilterListInfo,
        val etag: String?,
        val lastModified: String?,
    )

    private sealed class FetchOutcome(val source: FilterListInfo) {
        class Downloaded(
            source: FilterListInfo,
            val gzTemp: File,
            val etag: String?,
            val lastModified: String?,
            val parsedStats: ParseStats?,
            val timestamp: Long,
        ) : FetchOutcome(source)

        class NotModified(source: FilterListInfo, val timestamp: Long) : FetchOutcome(source)
        class Failed(source: FilterListInfo, val timestamp: Long) : FetchOutcome(source)
    }

    /**
     * Serializes downloads via [updateLock] and releases the global [lock] during blocking HTTP I/O so
     * cancelling, disabling ad blocking, or toggling lists never waits on a 30s download timeout.
     * Commits all metadata changes in one [FilterListsStore.save] per batch.
     */
    private suspend fun updateWithLock(force: Boolean, only: String?): Boolean = updateLock.withLock {
        val due = lock.withLock {
            if (!storeLoaded) {
                store.load()
                storeLoaded = true
            }
            val enabled = store.enabledSources()
            val list = ArrayList<DueList>()
            for (source in enabled) {
                if (only != null && source.id != only) continue
                val meta = store.meta(source.id)
                val file = listFile(source.id)
                if (!force && !isDue(meta, file.exists())) continue
                list += DueList(
                    source = source,
                    etag = meta.etag.takeIf { file.exists() },
                    lastModified = meta.lastModified.takeIf { file.exists() },
                )
            }
            if (list.isNotEmpty()) {
                cleanStaleTempFiles()
                setUpdating(true)
            }
            list
        }

        val startedUpdating = due.isNotEmpty()
        var ok = true
        var compiler: FilterCompiler? = null
        var compilerDirty = false
        val outcomes = ArrayList<FetchOutcome>(due.size)
        val tid = Process.myTid()
        var savedPriority: Int? = null
        var publishedSources: List<FilterListInfo>? = null
        val ctx = currentCoroutineContext()

        try {
            // Perform blocking HTTP downloads and streaming gzip/parse OFF the global lock
            for (item in due) {
                if (!ctx.isActive) {
                    ok = false
                    break
                }
                val source = item.source
                val temp = File(listsDir, source.id + ".txt.tmp")
                val gzTemp = File(listsDir, source.id + ".txt.gz.tmp")
                var parsedStats: ParseStats? = null
                try {
                    if (!listsDir.exists()) listsDir.mkdirs()
                    val result = fetcher.fetch(
                        source.url,
                        item.etag,
                        item.lastModified,
                        temp,
                    ) { rawInput ->
                        val input = LimitedInputStream(rawInput, ListFetcher.MAX_LIST_BYTES, LIST_TOO_LARGE_MSG)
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
                                            readLinesBounded(TeeInputStream(combined, gzip)) { lines ->
                                                parsedStats = activeCompiler.addList(lines)
                                            }
                                        } catch (e: Throwable) {
                                            compilerDirty = true
                                            compiler = null
                                            throw e
                                        }
                                    } else {
                                        readLinesBounded(TeeInputStream(combined, gzip), consume = null)
                                    }
                                    gzip.finish()
                                    buffered.flush()
                                    fos.fd.sync()
                                }
                            }
                        }
                    }
                    if (result is ListFetcher.Result.Downloaded) {
                        outcomes += FetchOutcome.Downloaded(
                            source = source,
                            gzTemp = gzTemp,
                            etag = result.etag,
                            lastModified = result.lastModified,
                            parsedStats = parsedStats,
                            timestamp = now(),
                        )
                    } else {
                        if (gzTemp.exists()) gzTemp.delete()
                        outcomes += FetchOutcome.NotModified(source, now())
                    }
                } catch (e: IOException) {
                    if (gzTemp.exists()) gzTemp.delete()
                    if (!ctx.isActive) {
                        ok = false
                        break
                    }
                    Log.w(TAG, "Can not update ${source.id}: $e")
                    outcomes += FetchOutcome.Failed(source, now())
                    ok = false
                } catch (e: OutOfMemoryError) {
                    compilerDirty = true
                    compiler = null
                    if (gzTemp.exists()) gzTemp.delete()
                    Log.e(TAG, "Out of memory updating ${source.id}", e)
                    outcomes += FetchOutcome.Failed(source, now())
                    ok = false
                } finally {
                    if (temp.exists()) temp.delete()
                }
            }

            // Build engine from pending gzTemp files + existing list files BEFORE replacing any list file
            lock.withLock {
                var storeDirty = false
                val pendingDownloads = LinkedHashMap<String, FetchOutcome.Downloaded>()
                val parsedIds = HashSet<String>()
                val currentEnabledById = store.enabledSources().associateBy { it.id }

                for (outcome in outcomes) {
                    val currentUrl = currentEnabledById[outcome.source.id]?.url
                    if (currentUrl != outcome.source.url) {
                        if (outcome is FetchOutcome.Downloaded && outcome.gzTemp.exists()) {
                            outcome.gzTemp.delete()
                        }
                        compilerDirty = true
                        continue
                    }
                    val meta = store.meta(outcome.source.id)
                    when (outcome) {
                        is FetchOutcome.Downloaded -> {
                            pendingDownloads[outcome.source.id] = outcome
                            if (outcome.parsedStats != null) parsedIds += outcome.source.id
                        }
                        is FetchOutcome.NotModified -> {
                            meta.lastSuccess = outcome.timestamp
                            meta.failures = 0
                            storeDirty = true
                        }
                        is FetchOutcome.Failed -> {
                            meta.failures++
                            meta.lastAttempt = outcome.timestamp
                            storeDirty = true
                        }
                    }
                }

                val enabled = store.enabledSources()
                val sources = enabled.filter { it.id in pendingDownloads || listFile(it.id).exists() }
                val fp = if (sources.isEmpty()) 0L else fingerprint(sources) { id ->
                    pendingDownloads[id]?.gzTemp ?: listFile(id)
                }
                val currentEngine = engine

                if (!ctx.isActive) {
                    if (storeDirty) store.save()
                    return@withLock false
                }

                val savedInBuild: Boolean
                if (pendingDownloads.isNotEmpty()) {
                    if (savedPriority == null) {
                        savedPriority = Process.getThreadPriority(tid)
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    }
                    val usePrepared = !compilerDirty && compiler != null && parsedIds.isNotEmpty()
                    val buildCompiler = if (usePrepared) compiler!! else FilterCompiler()
                    val alreadyParsed = if (usePrepared) parsedIds else emptySet()
                    val buildResult = finishBuild(
                        compiler = buildCompiler,
                        sources = sources,
                        alreadyParsed = alreadyParsed,
                        pendingDownloads = pendingDownloads,
                        fp = fp,
                        publish = !startedUpdating,
                        pendingStoreDirty = storeDirty,
                    ) { ctx.isActive }
                    savedInBuild = buildResult.saved
                    if (!buildResult.succeeded && !buildResult.cancelled) {
                        ok = false
                    }
                    compiler = null
                } else if ((sources.isNotEmpty() && currentEngine?.fingerprint != fp) || (sources.isEmpty() && currentEngine != null)) {
                    savedInBuild = rebuild(sources, fp, publish = !startedUpdating, pendingStoreDirty = storeDirty) { ctx.isActive }
                } else {
                    savedInBuild = false
                }
                publishedSources = availableSources()
                if (storeDirty && !savedInBuild) {
                    store.save()
                }
            }
        } finally {
            for (outcome in outcomes) {
                if (outcome is FetchOutcome.Downloaded && outcome.gzTemp.exists()) {
                    outcome.gzTemp.delete()
                }
            }
            savedPriority?.let { Process.setThreadPriority(tid, it) }
            if (startedUpdating) {
                lock.withLock {
                    updating = false
                    publish(publishedSources)
                }
            }
        }
        return@withLock ok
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

    private class BuildResult(
        val succeeded: Boolean,
        val saved: Boolean,
        val cancelled: Boolean = false,
    )

    private fun finishBuild(
        compiler: FilterCompiler,
        sources: List<FilterListInfo>,
        alreadyParsed: Set<String>,
        pendingDownloads: Map<String, FetchOutcome.Downloaded>,
        fp: Long,
        publish: Boolean,
        pendingStoreDirty: Boolean = false,
        isActive: () -> Boolean = { true },
    ): BuildResult = traceSection("AdBlock.rebuild") {
        val result = finishBuildLocked(compiler, sources, alreadyParsed, pendingDownloads, fp, pendingStoreDirty, isActive)
        if (publish) publish(availableSources())
        result
    }

    private fun finishBuildLocked(
        compiler: FilterCompiler,
        sources: List<FilterListInfo>,
        alreadyParsed: Set<String>,
        pendingDownloads: Map<String, FetchOutcome.Downloaded>,
        fp: Long,
        pendingStoreDirty: Boolean = false,
        isActive: () -> Boolean,
    ): BuildResult {
        val rebuiltStats = HashMap<String, ParseStats>()
        try {
            for (source in sources) {
                if (source.id in alreadyParsed) continue
                if (!isActive()) return BuildResult(succeeded = false, saved = false, cancelled = true)
                val pending = pendingDownloads[source.id]
                val file = pending?.gzTemp ?: listFile(source.id)
                var stats: ParseStats? = null
                file.inputStream().use { raw ->
                    GZIPInputStream(raw, IO_BUFFER_BYTES).use { gzip ->
                        readLinesBounded(gzip, skipOversizedLines = pending == null) { lines ->
                            stats = compiler.addList(lines)
                        }
                    }
                }
                stats?.let { rebuiltStats[source.id] = it }
            }
            if (!isActive()) return BuildResult(succeeded = false, saved = false, cancelled = true)
            val built = compiler.build(psl, fp)
            if (!isActive()) return BuildResult(succeeded = false, saved = false, cancelled = true)
            built.writeTo(engineFile)

            var storeDirty = pendingStoreDirty
            var anyReplaceFailed = false
            val committedIds = HashSet<String>(pendingDownloads.size)
            for ((id, outcome) in pendingDownloads) {
                val meta = store.meta(id)
                try {
                    replace(outcome.gzTemp, listFile(id))
                    committedIds += id
                    meta.etag = outcome.etag
                    meta.lastModified = outcome.lastModified
                    val stats = rebuiltStats[id] ?: outcome.parsedStats
                    if (stats != null) {
                        meta.filters = stats.network
                        meta.skipped = stats.skippedTotal
                        meta.expiresHours = stats.expiresHours
                    }
                    meta.lastSuccess = outcome.timestamp
                    meta.failures = 0
                    storeDirty = true
                } catch (e: IOException) {
                    Log.w(TAG, "Can not save $id: $e")
                    if (outcome.gzTemp.exists()) outcome.gzTemp.delete()
                    meta.failures++
                    meta.lastAttempt = outcome.timestamp
                    storeDirty = true
                    anyReplaceFailed = true
                }
            }
            if (anyReplaceFailed) {
                engineFile.delete()
                if (storeDirty) store.save()
                return BuildResult(succeeded = false, saved = storeDirty)
            }
            for ((id, stats) in rebuiltStats) {
                if (id in committedIds) continue
                val meta = store.meta(id)
                if (meta.filters != stats.network || meta.skipped != stats.skippedTotal || meta.expiresHours != stats.expiresHours) {
                    meta.filters = stats.network
                    meta.skipped = stats.skippedTotal
                    meta.expiresHours = stats.expiresHours
                    storeDirty = true
                }
            }
            engine = built
            if (storeDirty) store.save()
            Log.i(TAG, "Engine built: ${built.filterCount} filters of ${sources.map { it.id }}")
            return BuildResult(succeeded = true, saved = storeDirty)
        } catch (e: Exception) {
            return handleBuildFailure(pendingDownloads, pendingStoreDirty, "Can not build the engine", e)
        } catch (e: OutOfMemoryError) {
            return handleBuildFailure(pendingDownloads, pendingStoreDirty, "Out of memory building the engine", e)
        }
    }

    private fun handleBuildFailure(
        pendingDownloads: Map<String, FetchOutcome.Downloaded>,
        pendingStoreDirty: Boolean,
        message: String,
        error: Throwable,
    ): BuildResult {
        Log.e(TAG, message, error)
        var storeDirty = pendingStoreDirty
        for ((id, outcome) in pendingDownloads) {
            if (outcome.gzTemp.exists()) outcome.gzTemp.delete()
            val meta = store.meta(id)
            meta.failures++
            meta.lastAttempt = outcome.timestamp
            storeDirty = true
        }
        if (storeDirty) store.save()
        return BuildResult(succeeded = false, saved = storeDirty)
    }

    private fun rebuild(
        sources: List<FilterListInfo>,
        fp: Long,
        publish: Boolean,
        pendingStoreDirty: Boolean = false,
        isActive: () -> Boolean = { true },
    ): Boolean = traceSection("AdBlock.rebuild") {
        if (sources.isEmpty()) {
            engine = null
            engineFile.delete()
            if (publish) publish(sources)
            return@traceSection false
        }
        val tid = Process.myTid()
        val priority = Process.getThreadPriority(tid)
        val result = try {
            //the pages being loaded come first on weak TVs
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            finishBuildLocked(FilterCompiler(), sources, emptySet(), emptyMap(), fp, pendingStoreDirty, isActive)
        } finally {
            Process.setThreadPriority(tid, priority)
        }
        if (publish) publish(sources)
        result.saved
    }

    /** The enabled lists that were downloaded */
    private fun availableSources() = store.enabledSources().filter { listFile(it.id).exists() }

    /** Of the compiler and of the files of the lists the engine is built of */
    private fun fingerprint(sources: List<FilterListInfo>, fileFor: (String) -> File = ::listFile): Long {
        val key = StringBuilder("compiler ").append(FilterCompiler.VERSION)
        for (source in sources) {
            val file = fileFor(source.id)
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
        const val MAX_LINE_CHARS = 16 * 1024

        private const val HEADER_CHECK_BYTES = 512
        private const val IO_BUFFER_BYTES = ListFetcher.IO_BUFFER_BYTES
        private const val LIST_TOO_LARGE_MSG = "filter list exceeds ${ListFetcher.MAX_LIST_BYTES} bytes"
        private const val HOUR_MS = 60 * 60 * 1000L
        private const val START_DELAY_MS = 30_000L
        private const val CHECK_INTERVAL_MS = 6 * HOUR_MS
        private const val DEFAULT_INTERVAL_HOURS = 4 * 24
        private const val MIN_INTERVAL_HOURS = 24
        private const val MAX_INTERVAL_HOURS = 7 * 24
        /** After the first, second and further failures in a row */
        private val RETRY_DELAYS_MS = longArrayOf(HOUR_MS, 6 * HOUR_MS, 24 * HOUR_MS)

        /**
         * Reads UTF-8 lines from [input] while enforcing both a byte limit ([maxBytes]) and a single-line
         * character limit ([maxLineChars]) without buffering unbounded lines in memory.
         */
        internal fun readLinesBounded(
            input: InputStream,
            maxBytes: Long = ListFetcher.MAX_LIST_BYTES,
            maxLineChars: Int = MAX_LINE_CHARS,
            skipOversizedLines: Boolean = false,
            consume: ((Sequence<String>) -> Unit)?,
        ) {
            val limited = LimitedInputStream(input, maxBytes, "filter list exceeds $maxBytes bytes")
            InputStreamReader(limited, Charsets.UTF_8).use { reader ->
                val buf = CharArray(8 * 1024)
                var pos = 0
                var limit = 0
                var pendingCr = false
                var droppingLine = false
                var skippedLines = 0
                val sb = if (consume != null) StringBuilder(256) else null
                var lineLen = 0
                fun nextLine(): String? {
                    outer@ while (true) {
                        if (pos >= limit) {
                            limit = reader.read(buf)
                            pos = 0
                            if (limit < 0) {
                                if (droppingLine) {
                                    droppingLine = false
                                    lineLen = 0
                                    return null
                                }
                                if (lineLen == 0) return null
                                val line = sb?.toString() ?: ""
                                sb?.setLength(0)
                                lineLen = 0
                                return line
                            }
                        }
                        if (pendingCr) {
                            pendingCr = false
                            if (buf[pos] == '\n') {
                                pos++
                                continue
                            }
                        }
                        for (i in pos until limit) {
                            val c = buf[i]
                            if (c == '\n' || c == '\r') {
                                if (droppingLine) {
                                    droppingLine = false
                                    lineLen = 0
                                    pos = i + 1
                                    if (c == '\r') pendingCr = true
                                    continue@outer
                                }
                                val chunkLen = i - pos
                                val totalLen = lineLen + chunkLen
                                if (totalLen > maxLineChars) {
                                    if (!skipOversizedLines) {
                                        throw IOException("filter list line exceeds $maxLineChars chars")
                                    }
                                    skippedLines++
                                    sb?.setLength(0)
                                    lineLen = 0
                                    pos = i + 1
                                    if (c == '\r') pendingCr = true
                                    continue@outer
                                }
                                val line = if (sb == null) {
                                    ""
                                } else if (lineLen == 0) {
                                    String(buf, pos, chunkLen)
                                } else {
                                    sb.append(buf, pos, chunkLen)
                                    val result = sb.toString()
                                    sb.setLength(0)
                                    result
                                }
                                lineLen = 0
                                pos = i + 1
                                if (c == '\r') pendingCr = true
                                return line
                            }
                        }
                        if (!droppingLine) {
                            val chunkLen = limit - pos
                            lineLen += chunkLen
                            if (lineLen > maxLineChars) {
                                if (!skipOversizedLines) {
                                    throw IOException("filter list line exceeds $maxLineChars chars")
                                }
                                skippedLines++
                                sb?.setLength(0)
                                droppingLine = true
                            } else {
                                sb?.append(buf, pos, chunkLen)
                            }
                        }
                        pos = limit
                    }
                }
                if (consume != null) {
                    consume(generateSequence { nextLine() })
                } else {
                    while (nextLine() != null) {
                        // Validate only.
                    }
                }
                if (skippedLines > 0) {
                    Log.w(TAG, "Skipped $skippedLines oversized line(s) from local filter list")
                }
            }
        }
    }
}
