package com.simplesoftware.browser.adblock

import com.simplesoftware.browser.adblock.engine.CosmeticIndex
import com.simplesoftware.browser.adblock.engine.EngineFile
import com.simplesoftware.browser.adblock.engine.FilterFlags
import com.simplesoftware.browser.adblock.engine.Hashing
import com.simplesoftware.browser.adblock.engine.IndexTable
import com.simplesoftware.browser.adblock.engine.PatternMatcher
import com.simplesoftware.browser.adblock.engine.Tables
import com.simplesoftware.browser.adblock.psl.PublicSuffixList
import java.io.File
import java.nio.ByteBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.regex.Pattern

/** What [FilterEngine.match] decided */
object MatchResult {
    /** No filter matched */
    const val NONE = 0
    const val BLOCK = 1
    /** A blocking filter matched, and an exception too (or the page is an exception) */
    const val ALLOW = 2
}

/**
 * The compiled filters of the lists ([FilterCompiler]): request filters in flat buffers and a string pool,
 * found through indexes by host and by the rarest token of each filter.
 *
 * Immutable and thread-safe: the engines of WebView ask from several threads at once, and a new engine
 * replaces this one by a plain write of a reference. All buffer reads use absolute indices so positions are
 * never mutated. Checks allocate nothing but the lowercase url (and what a regular expression needs).
 */
class FilterEngine internal constructor(
    private val flags: IntBuffer,
    /**
     * Packed per filter: bits 0..22 pool offset (up to 8 MiB), bits 23..30 length (0..254, 255 sentinel for
     * [longPatternIds]), bit 31 = [PATTERN_HAS_DOMAINS].
     */
    private val patternMeta: IntBuffer,
    /** Sorted filter ids whose pool offset >= 8 MiB or pattern length >= 255 */
    private val longPatternIds: IntBuffer,
    private val longPatternOffsets: IntBuffer,
    private val longPatternLengths: IntBuffer,
    /** Sorted filter ids that have a domain list in [domainLists] (matching [PATTERN_HAS_DOMAINS]) */
    private val domainRefIds: IntBuffer,
    /** Offset in [domainLists] for each id in [domainRefIds] */
    private val domainRefValues: IntBuffer,
    private val pool: ByteBuffer,
    /** Per list: the start and size of its included domains, the start and size of its excluded ones in [domainHashes] */
    private val domainLists: IntBuffer,
    /** Sorted within each part of each list */
    private val domainHashes: LongBuffer,
    /** The ids of the regex filters, sorted: the index of a filter here is its slot in [regexes] */
    private val regexIds: IntBuffer,
    /**
     * For each regex filter: the offset and the length in [pool] of a literal every match contains (length 0:
     * none), checked first: regular expressions are slow on Android (ICU through JNI)
     */
    private val regexLiterals: IntBuffer,
    private val tables: Array<IndexTable>,
    private val psl: PublicSuffixList,
    /** Blocking filters for pages themselves (`$document`) */
    private val pageBlockingFilters: Int,
    private val cosmetics: CosmeticIndex,
    /** Of the lists it was compiled from, given by the app (see [FilterCompiler.build]) */
    val fingerprint: Long,
    val createdAt: Long,
    private val texts: Array<String>?,
) {
    private val regexes = AtomicReferenceArray<Pattern>(regexIds.capacity())
    private val scratch = object : ThreadLocal<Scratch>() {
        override fun initialValue() = Scratch()
    }

    val filterCount: Int get() = flags.capacity()

    /** Whether some filters block pages themselves: engines that can skip the check of main frames must not */
    val blocksPages: Boolean get() = pageBlockingFilters > 0
    val regexCount: Int get() = regexIds.capacity()

    /**
     * Total size of the engine's backing buffers in bytes. For engines loaded via [load], these bytes reside
     * in a read-only [java.nio.MappedByteBuffer] (clean OS page cache) rather than on the Java heap; see
     * [mappedBytes] and [heapBufferBytes] to distinguish them.
     */
    val memoryBytes: Long
        get() = bufferBytes(directFilter = null)

    /** Bytes of [memoryBytes] backed by direct / memory-mapped buffers (off the Java heap). */
    val mappedBytes: Long
        get() = bufferBytes(directFilter = true)

    /** Bytes of [memoryBytes] backed by Java heap arrays (compiled engines or [read]). */
    val heapBufferBytes: Long
        get() = bufferBytes(directFilter = false)

    private fun bufferBytes(directFilter: Boolean?): Long {
        fun add(buffer: Any): Long =
            if (directFilter == null || EngineFile.isDirectBuffer(buffer) == directFilter) EngineFile.byteSize(buffer) else 0L
        var bytes = add(flags) + add(patternMeta) + add(longPatternIds) + add(longPatternOffsets) +
                add(longPatternLengths) + add(domainRefIds) + add(domainRefValues) +
                add(pool) + add(domainLists) + add(domainHashes) + add(regexIds) + add(regexLiterals)
        for (t in tables) for (buffer in t.buffers()) bytes += add(buffer)
        return bytes + when (directFilter) {
            null -> cosmetics.memoryBytes
            true -> cosmetics.mappedBytes
            false -> cosmetics.heapBufferBytes
        }
    }

    /** The selectors of the element hiding filters */
    val hidingSelectorCount: Int get() = cosmetics.selectorCount

    /** The CSS of the generic element hiding selectors hidden on every page (no exclusions), made once */
    @Volatile
    private var highCss: String? = null

    /** Small bounded LRU cache of [HidingStyles] for hosts that except one or more high-generic selectors */
    private val highExceptionCache = object : LinkedHashMap<String, HidingStyles>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HidingStyles>?): Boolean =
            size > HIGH_EXCEPTION_CACHE_SIZE
    }

    /**
     * The element hiding of a page or frame of [pageHost]: the CSS of its specific selectors and of the generic
     * ones every page gets, and whether the selectors of its classes and ids ([genericHidingStyles]) apply.
     * Nothing for a page excepted with `$document` or `$elemhide`; no generic selectors with `$generichide`.
     */
    fun hidingStyles(pageUrl: String, pageHost: String): HidingStyles = try {
        hiding(pageUrl, pageHost)
    } catch (e: RuntimeException) {
        errorCount.incrementAndGet()
        HidingStyles.NONE
    }

    /** The CSS of the generic selectors that need these [classes] or [ids] on the page (see [hidingStyles]) */
    fun genericHidingStyles(pageUrl: String, pageHost: String, classes: Collection<String>, ids: Collection<String>): String =
        try {
            genericHiding(pageUrl, pageHost, classes, ids)
        } catch (e: RuntimeException) {
            errorCount.incrementAndGet()
            ""
        }

    private fun hiding(pageUrl: String, pageHost: String): HidingStyles {
        val s = scratch.get()!!.page
        val exceptions = if (tables[Tables.PAGE].filterCount == 0) {
            s.preparePageHost(pageHost)
            0
        } else {
            pageExceptions(s, pageUrl, pageHost)
        }
        if (exceptions and (ResourceType.DOCUMENT or ELEMHIDE) != 0) return HidingStyles.NONE
        val generic = exceptions and GENERICHIDE == 0
        val c = cosmetics
        val suffixes = s.pageSuffixCount()
        val excepted = exceptedSelectors(s, suffixes)
        var selectors: OrderedIntSet? = null
        fun addSelector(id: Int) {
            val set = selectors ?: OrderedIntSet().also { selectors = it }
            set.add(id)
        }
        val specificCount = c.specificKeys.capacity()
        for (i in 0 until suffixes) {
            val key = s.pageSuffixHashes[i]
            var k = c.firstIndex(c.specificKeys, key)
            while (k < specificCount && c.specificKeys.get(k) == key) {
                val selector = c.specificSelectors.get(k)
                val exclusions = c.exclusionOf(c.specificExclusionIndices, c.specificExclusionRefs, k)
                if ((exclusions < 0 || domainsMatch(s, exclusions)) && (excepted == null || !excepted.contains(selector))) {
                    addSelector(selector)
                }
                k++
            }
        }
        if (!generic) return HidingStyles(css(selectors), false)
        val highCount = c.highSelectors.capacity()
        val highExclCount = c.highExclusionIndices.capacity()
        var highExcepted = false
        if (excepted != null) {
            for (k in 0 until highCount) {
                if (excepted.contains(c.highSelectors.get(k))) {
                    highExcepted = true
                    break
                }
            }
        }
        if (!highExcepted) {
            //the selectors without exclusions are the same on every page
            for (e in 0 until highExclCount) {
                if (domainsMatch(s, c.highExclusionRefs.get(e))) {
                    addSelector(c.highSelectors.get(c.highExclusionIndices.get(e)))
                }
            }
            val common = highCss ?: commonHighCss(c, highCount, highExclCount).also { highCss = it }
            val resultCss = when {
                selectors.let { it == null || it.isEmpty() } -> common
                common.isEmpty() -> css(selectors)
                else -> common + css(selectors)
            }
            return HidingStyles(resultCss, c.hasGeneric)
        }
        val cacheKey = s.pageHost ?: pageHost
        synchronized(highExceptionCache) { highExceptionCache[cacheKey] }?.let { return it }
        var e = 0
        for (k in 0 until highCount) {
            val selector = c.highSelectors.get(k)
            val exclusions = if (e < highExclCount && c.highExclusionIndices.get(e) == k) {
                c.highExclusionRefs.get(e++)
            } else {
                -1
            }
            if ((exclusions < 0 || domainsMatch(s, exclusions)) && !excepted!!.contains(selector)) addSelector(selector)
        }
        val result = HidingStyles(css(selectors), c.hasGeneric)
        synchronized(highExceptionCache) { highExceptionCache[cacheKey] = result }
        return result
    }

    private fun commonHighCss(c: CosmeticIndex, highCount: Int, highExclCount: Int): String {
        val count = highCount - highExclCount
        if (count <= 0) return ""
        val ids = IntArray(count)
        var size = 0
        var e = 0
        for (k in 0 until highCount) {
            if (e < highExclCount && c.highExclusionIndices.get(e) == k) {
                e++
            } else {
                ids[size++] = c.highSelectors.get(k)
            }
        }
        return css(ids, size)
    }

    private fun genericHiding(pageUrl: String, pageHost: String, classes: Collection<String>, ids: Collection<String>): String {
        val c = cosmetics
        if (!c.hasGeneric || (classes.isEmpty() && ids.isEmpty())) return ""
        val s = scratch.get()!!.page
        val exceptions = if (tables[Tables.PAGE].filterCount == 0) {
            s.preparePageHost(pageHost)
            0
        } else {
            pageExceptions(s, pageUrl, pageHost)
        }
        if (exceptions and (ResourceType.DOCUMENT or ELEMHIDE or GENERICHIDE) != 0) return ""
        val excepted = exceptedSelectors(s, s.pageSuffixCount())
        var selectors: OrderedIntSet? = null
        val genericCount = c.genericKeys.capacity()
        fun addFor(key: Long) {
            var k = c.firstIndex(c.genericKeys, key)
            while (k < genericCount && c.genericKeys.get(k) == key) {
                val selector = c.genericSelectors.get(k)
                val exclusions = c.exclusionOf(c.genericExclusionIndices, c.genericExclusionRefs, k)
                if ((exclusions < 0 || domainsMatch(s, exclusions)) && (excepted == null || !excepted.contains(selector))) {
                    val set = selectors ?: OrderedIntSet().also { selectors = it }
                    set.add(selector)
                }
                k++
            }
        }
        for (name in classes) addFor(Hashing.nameKey('.', name))
        for (name in ids) addFor(Hashing.nameKey('#', name))
        return css(selectors)
    }

    /** The selectors not hidden on the page (`domain#@#selector`); null if none */
    private fun exceptedSelectors(s: Scratch, suffixes: Int): OrderedIntSet? {
        val c = cosmetics
        val exceptionCount = c.exceptionKeys.capacity()
        if (exceptionCount == 0) return null
        var excepted: OrderedIntSet? = null
        for (i in 0 until suffixes) {
            val key = s.pageSuffixHashes[i]
            var k = c.firstIndex(c.exceptionKeys, key)
            while (k < exceptionCount && c.exceptionKeys.get(k) == key) {
                if (excepted == null) excepted = OrderedIntSet()
                excepted.add(c.exceptionSelectors.get(k))
                k++
            }
        }
        return excepted
    }

    /**
     * Rules hiding the [selectors], a few selectors each: a selector an old engine does not understand makes it
     * drop its whole rule
     */
    private fun css(selectors: OrderedIntSet?): String =
        if (selectors == null || selectors.isEmpty()) "" else css(selectors.items, selectors.size)

    private fun css(selectors: IntArray, count: Int): String {
        if (count == 0) return ""
        val estimated = count * ESTIMATED_SELECTOR_CHARS + (count / SELECTORS_PER_RULE + 1) * HIDE_DECLARATION.length
        val sb = StringBuilder(estimated)
        val poolDuplicate = cosmetics.selectorPoolDuplicateOrNull()
        var inRule = 0
        for (i in 0 until count) {
            if (inRule > 0) sb.append(',')
            cosmetics.appendSelector(selectors[i], sb, poolDuplicate)
            if (++inRule == SELECTORS_PER_RULE) {
                sb.append(HIDE_DECLARATION)
                inRule = 0
            }
        }
        if (inRule > 0) sb.append(HIDE_DECLARATION)
        return sb.toString()
    }

    /** Primitive insertion-ordered Int set to avoid boxing Ints during cosmetic selector lookups */
    private class OrderedIntSet(initialCapacity: Int = 16) {
        var items = IntArray(initialCapacity)
            private set
        var size = 0
            private set
        private var table = IntArray(tableSize(initialCapacity)) { -1 }
        private var threshold = table.size * 3 / 4

        fun isEmpty(): Boolean = size == 0

        fun contains(value: Int): Boolean {
            val mask = table.size - 1
            var idx = mix(value) and mask
            while (true) {
                val entry = table[idx]
                if (entry == -1) return false
                if (items[entry] == value) return true
                idx = (idx + 1) and mask
            }
        }

        fun add(value: Int): Boolean {
            val mask = table.size - 1
            var idx = mix(value) and mask
            while (true) {
                val entry = table[idx]
                if (entry == -1) break
                if (items[entry] == value) return false
                idx = (idx + 1) and mask
            }
            if (size == items.size) {
                items = items.copyOf(items.size shl 1)
            }
            if (size >= threshold) {
                rehash(table.size shl 1)
                return add(value)
            }
            val pos = size++
            items[pos] = value
            table[idx] = pos
            return true
        }

        private fun rehash(newTableSize: Int) {
            val newTable = IntArray(newTableSize) { -1 }
            val mask = newTableSize - 1
            for (i in 0 until size) {
                var idx = mix(items[i]) and mask
                while (newTable[idx] != -1) idx = (idx + 1) and mask
                newTable[idx] = i
            }
            table = newTable
            threshold = newTableSize * 3 / 4
        }

        private companion object {
            fun tableSize(expected: Int): Int {
                var n = 16
                val target = expected * 2
                while (n < target) n = n shl 1
                return n
            }

            fun mix(x: Int): Int {
                var h = x
                h = h xor (h ushr 16)
                h *= -0x7a143595
                h = h xor (h ushr 15)
                return h
            }
        }
    }

    /** The sizes of the bucket of filters without a token in each table (the filters every request checks) */
    val unkeyedFilterCounts: IntArray get() = IntArray(Tables.COUNT) { tables[it].noTokenSize }

    /**
     * Whether a request is an ad.
     *
     * @param url the url of the request
     * @param host its host (lowercase, punycode)
     * @param pageUrl the url of the page (or frame) that made it; null if not known
     * @param pageHost the host of [pageUrl]
     * @param types its [ResourceType], or the types it may be when the engine does not tell
     * @return a [MatchResult]
     */
    fun match(url: String, host: String, pageUrl: String?, pageHost: String?, types: Int): Int = try {
        matchFilter(url, host, pageUrl, pageHost, types).let { if (it == NO_FILTER) MatchResult.NONE else resultOf(it) }
    } catch (e: RuntimeException) {
        //never crash the thread of the web engine: a damaged engine blocks nothing
        errorCount.incrementAndGet()
        MatchResult.NONE
    }

    /** How many checks failed with an exception (an engine file of a buggy version) */
    val errors: Int get() = errorCount.get()
    private val errorCount = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The id of the filter that decides about the request (as [match]), [NO_FILTER] if none does; a page
     * exception gives [PAGE_EXCEPTION]. For debugging: [filterText].
     */
    fun matchFilter(url: String, host: String, pageUrl: String?, pageHost: String?, types: Int): Int {
        val blockTable = tables[Tables.BLOCK]
        if (blockTable.filterCount == 0) return NO_FILTER
        val s = scratch.get()!!
        s.prepare(url, host, pageHost)
        //most requests match nothing: the page and the exceptions are asked only for a block
        val block = find(s, blockTable, types)
        if (block < 0) return NO_FILTER
        if (pageUrl != null && pageHost != null && tables[Tables.PAGE].filterCount > 0 &&
            pageExceptions(s.page, pageUrl, pageHost, s.pageHost) and ResourceType.DOCUMENT != 0) {
            return PAGE_EXCEPTION
        }
        if (flags.get(block) and FilterFlags.IMPORTANT != 0) return block
        val allow = find(s, tables[Tables.ALLOW], types)
        if (allow < 0) return block
        //an important filter overrides the exception
        val important = find(s, tables[Tables.IMPORTANT], types)
        return if (important >= 0) important else allow
    }

    /** The line of a filter, when the compiler kept them ([FilterCompiler] keepTexts) */
    fun filterText(id: Int): String? = when {
        id == PAGE_EXCEPTION -> "(page exception)"
        id < 0 -> null
        else -> texts?.get(id)
    }

    /**
     * The exceptions of a page: [ResourceType.DOCUMENT] (nothing is blocked on it), [ELEMHIDE] (no element
     * hiding), [GENERICHIDE] (no generic element hiding), as bits
     */
    fun pageExceptions(pageUrl: String, pageHost: String): Int = try {
        pageExceptions(scratch.get()!!.page, pageUrl, pageHost)
    } catch (e: RuntimeException) {
        errorCount.incrementAndGet()
        0
    }

    private fun pageExceptions(s: Scratch, pageUrl: String, pageHost: String, pageHostLower: String? = null): Int {
        val pageTable = tables[Tables.PAGE]
        if (pageTable.filterCount == 0) return 0
        if (pageUrl == s.lastPageUrl && pageHost == s.lastPageHost) return s.lastPageExceptions
        val lowerHost = pageHostLower ?: Hashing.asciiLowercase(pageHost)
        s.prepare(pageUrl, lowerHost, lowerHost, hostAlreadyLowercase = true, pageAlreadyLowercase = true)
        var result = 0
        forEachCandidate(s, pageTable) { id, position, meta ->
            val f = flags.get(id)
            val resolvedMeta = if (meta == META_UNLOADED) patternMeta.get(id) else meta
            if (checkOptions(s, id, f, resolvedMeta) && matchesPattern(s, id, f, resolvedMeta, position)) {
                if (f and ResourceType.DOCUMENT != 0) result = result or ResourceType.DOCUMENT
                if (f and FilterFlags.ELEMHIDE != 0) result = result or ELEMHIDE
                if (f and FilterFlags.GENERICHIDE != 0) result = result or GENERICHIDE
            }
            false
        }
        s.lastPageUrl = pageUrl
        s.lastPageHost = pageHost
        s.lastPageExceptions = result
        return result
    }

    private fun resultOf(id: Int): Int = when {
        id == PAGE_EXCEPTION -> MatchResult.ALLOW
        flags.get(id) and FilterFlags.EXCEPTION != 0 -> MatchResult.ALLOW
        else -> MatchResult.BLOCK
    }

    /** The first filter of the [table] matching the prepared request, -1 if none */
    private fun find(s: Scratch, table: IndexTable, types: Int): Int {
        if (table.filterCount == 0) return -1
        var found = -1
        forEachCandidate(s, table) { id, position, meta ->
            val f = flags.get(id)
            if (f and types and FilterFlags.TYPES != 0) {
                val resolvedMeta = if (meta == META_UNLOADED) patternMeta.get(id) else meta
                if (checkOptions(s, id, f, resolvedMeta) && matchesPattern(s, id, f, resolvedMeta, position)) {
                    found = id
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
        return found
    }

    /**
     * Gives [check] the filters of the [table] the prepared request may match, with where the url has the token
     * they were found by (-1 for filters found otherwise, [HOST_MATCHED] when host equality already passed),
     * and the already-read `patternMeta` (or [META_UNLOADED]), until it returns true
     */
    private inline fun forEachCandidate(s: Scratch, table: IndexTable, check: (Int, Int, Int) -> Boolean) {
        val starts = table.bucketStarts
        val filters = table.bucketFilters
        if (table.hostSlots.capacity() > 0) {
            s.ensureHostSuffixes()
            for (i in 0 until s.hostSuffixCount) {
                //the host of a host filter must be the suffix, not just have its hash
                val from = s.hostSuffixStarts[i]
                val matched = table.forEachHostSlot(s.hostSuffixHashes[i]) { slot ->
                    if (slot < 0) {
                        val id = -slot - 1
                        val meta = patternMeta.get(id)
                        hostEquals(id, meta, s.host, from) && check(id, HOST_MATCHED, meta)
                    } else {
                        var hit = false
                        for (k in starts.get(slot - 1) until starts.get(slot)) {
                            val id = filters.get(k)
                            val meta = patternMeta.get(id)
                            if (hostEquals(id, meta, s.host, from) && check(id, HOST_MATCHED, meta)) {
                                hit = true
                                break
                            }
                        }
                        hit
                    }
                }
                if (matched) return
            }
        }
        if (table.tokenSlots.capacity() > 0) {
            s.ensureTokens()
            for (i in 0 until s.tokenCount) {
                val position = s.tokenPositions[i]
                val matched = table.forEachTokenSlot(s.tokens[i]) { slot ->
                    if (slot < 0) {
                        check(-slot - 1, position, META_UNLOADED)
                    } else {
                        var hit = false
                        for (k in starts.get(slot - 1) until starts.get(slot)) {
                            if (check(filters.get(k), position, META_UNLOADED)) {
                                hit = true
                                break
                            }
                        }
                        hit
                    }
                }
                if (matched) return
            }
        }
        val noToken = table.noTokenBucket
        if (noToken >= 0) {
            for (k in starts.get(noToken) until starts.get(noToken + 1)) {
                if (check(filters.get(k), -1, META_UNLOADED)) return
            }
        }
    }

    private inline fun <R> withPattern(id: Int, meta: Int, missing: R, block: (offset: Int, length: Int) -> R): R {
        val inlineLen = (meta ushr PATTERN_LENGTH_SHIFT) and PATTERN_LENGTH_MASK
        return if (inlineLen != LONG_PATTERN_LENGTH) {
            block(meta and PATTERN_OFFSET_MASK, inlineLen)
        } else {
            val slot = binarySearch(longPatternIds, id)
            if (slot < 0) missing else block(longPatternOffsets.get(slot), longPatternLengths.get(slot))
        }
    }

    private fun hostEquals(id: Int, meta: Int, host: String, from: Int): Boolean = withPattern(id, meta, false) { off, len ->
        if (host.length - from != len) return@withPattern false
        for (i in 0 until len) if (pool.get(off + i).toInt() != host[from + i].code) return@withPattern false
        true
    }

    /** The party and the domains of the filter */
    private fun checkOptions(s: Scratch, id: Int, f: Int, meta: Int): Boolean {
        if (f and (FilterFlags.THIRD_PARTY or FilterFlags.FIRST_PARTY) != 0) {
            //without a page the party of the request is not known
            val thirdParty = s.thirdParty(psl) ?: return false
            if (f and FilterFlags.THIRD_PARTY != 0 && !thirdParty) return false
            if (f and FilterFlags.FIRST_PARTY != 0 && thirdParty) return false
        }
        if (meta and PATTERN_HAS_DOMAINS == 0) return true
        val slot = binarySearch(domainRefIds, id)
        if (slot < 0) return false
        return domainsMatch(s, domainRefValues.get(slot))
    }

    /**
     * Whether the domain list applies on the page: the longest suffix of the page host in the list decides
     * (`domain=example.com|~sub.example.com`), and a list of only excluded domains applies elsewhere
     */
    private fun domainsMatch(s: Scratch, list: Int): Boolean {
        val includeStart = domainLists.get(list)
        val includeCount = domainLists.get(list + 1)
        val excludeStart = domainLists.get(list + 2)
        val excludeCount = domainLists.get(list + 3)
        val count = s.pageSuffixCount()
        for (i in 0 until count) {
            val hash = s.pageSuffixHashes[i]
            if (excludeCount > 0 && contains(excludeStart, excludeCount, hash)) return false
            if (includeCount > 0 && contains(includeStart, includeCount, hash)) return true
        }
        return includeCount == 0
    }

    private fun contains(start: Int, count: Int, hash: Long): Boolean {
        var low = start
        var high = start + count - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midVal = domainHashes.get(mid)
            when {
                midVal < hash -> low = mid + 1
                midVal > hash -> high = mid - 1
                else -> return true
            }
        }
        return false
    }

    private fun binarySearch(buffer: IntBuffer, key: Int): Int {
        var low = 0
        var high = buffer.capacity() - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midVal = buffer.get(mid)
            when {
                midVal < key -> low = mid + 1
                midVal > key -> high = mid - 1
                else -> return mid
            }
        }
        return -(low + 1)
    }

    /** [position]: where the url has the token the filter was found by, -1 if not found by a token, [HOST_MATCHED] if host equality matched */
    private fun matchesPattern(s: Scratch, id: Int, f: Int, meta: Int, position: Int): Boolean {
        if (position == HOST_MATCHED && f and FilterFlags.MATCH_CASE == 0) return true
        if (f and FilterFlags.REGEX != 0) return matchesRegex(s, id, f, meta)
        val url = if (f and FilterFlags.MATCH_CASE != 0 && s.originalUrl.length == s.url.length) s.originalUrl else s.url
        val offset = FilterFlags.tokenOffset(f)
        val anchorHost = f and FilterFlags.ANCHOR_HOST != 0
        val hStart = if (anchorHost) s.hostStart() else -1
        val hEnd = if (anchorHost) s.hostEnd() else -1
        if (position >= 0 && offset != FilterFlags.TOKEN_OFFSET_UNKNOWN) {
            //the pattern can only start that far before the token
            return withPattern(id, meta, false) { off, len ->
                PatternMatcher.matchesAt(url, position - offset, pool, off, len,
                    f and FilterFlags.ANCHOR_START != 0, anchorHost, f and FilterFlags.ANCHOR_END != 0,
                    f and FilterFlags.WILDCARD != 0, hStart, hEnd)
            }
        }
        return withPattern(id, meta, false) { off, len ->
            PatternMatcher.matches(url, pool, off, len,
                f and FilterFlags.ANCHOR_START != 0, anchorHost, f and FilterFlags.ANCHOR_END != 0,
                f and FilterFlags.WILDCARD != 0, hStart, hEnd)
        }
    }

    private fun matchesRegex(s: Scratch, id: Int, f: Int, meta: Int): Boolean {
        if (s.originalUrl.length > MAX_REGEX_URL_LENGTH) return false
        val slot = binarySearch(regexIds, id)
        val literalLength = regexLiterals.get(slot * 2 + 1)
        if (literalLength > 0) {
            val url = if (f and FilterFlags.MATCH_CASE != 0) s.originalUrl else s.url
            if (!containsPoolBytes(url, regexLiterals.get(slot * 2), literalLength)) return false
        }
        var regex = regexes.get(slot)
        if (regex == null) {
            val source = withPattern(id, meta, null) { off, len ->
                val bytes = ByteArray(len)
                val dup = pool.duplicate()
                dup.position(off)
                dup.get(bytes)
                String(bytes, Charsets.UTF_8)
            }
            val options = if (f and FilterFlags.MATCH_CASE != 0) 0 else Pattern.CASE_INSENSITIVE
            regex = if (source == null) {
                NEVER
            } else {
                try {
                    Pattern.compile(source, options)
                } catch (e: Exception) {
                    NEVER
                }
            }
            //two threads may compile it both: either result is the same
            regexes.set(slot, regex)
        }
        return regex !== NEVER && regex!!.matcher(s.originalUrl).find()
    }

    private fun containsPoolBytes(url: String, off: Int, len: Int): Boolean {
        val first = pool.get(off).toInt().toChar()
        var i = url.indexOf(first)
        while (i >= 0 && i + len <= url.length) {
            var k = 1
            while (k < len && url[i + k].code == pool.get(off + k).toInt()) k++
            if (k == len) return true
            i = url.indexOf(first, i + 1)
        }
        return false
    }

    /** Writes the engine to the [file] atomically (a temporary file, then a rename) */
    fun writeTo(file: File) {
        EngineFile.write(file, fingerprint, createdAt, sections())
    }

    private fun sections(): Map<Int, Any> {
        val sections = HashMap<Int, Any>()
        sections[EngineFile.FLAGS] = flags
        sections[EngineFile.PATTERN_META] = patternMeta
        sections[EngineFile.LONG_PATTERN_IDS] = longPatternIds
        sections[EngineFile.LONG_PATTERN_OFFSETS] = longPatternOffsets
        sections[EngineFile.LONG_PATTERN_LENGTHS] = longPatternLengths
        sections[EngineFile.DOMAIN_REF_IDS] = domainRefIds
        sections[EngineFile.DOMAIN_REF_VALUES] = domainRefValues
        sections[EngineFile.POOL] = pool
        sections[EngineFile.DOMAIN_LISTS] = domainLists
        sections[EngineFile.DOMAIN_HASHES] = domainHashes
        sections[EngineFile.REGEX_IDS] = regexIds
        sections[EngineFile.REGEX_LITERALS] = regexLiterals
        sections[EngineFile.INFO] = IntBuffer.wrap(intArrayOf(pageBlockingFilters))
        cosmetics.buffers().forEachIndexed { i, buffer -> sections[EngineFile.cosmeticSection(i)] = buffer }
        for (t in tables.indices) {
            tables[t].buffers().forEachIndexed { i, buffer -> sections[EngineFile.tableSection(t, i)] = buffer }
        }
        return sections
    }

    companion object {
        const val NO_FILTER = -1
        const val PAGE_EXCEPTION = -2
        /** Bits of [pageExceptions] (besides [ResourceType.DOCUMENT]) */
        const val ELEMHIDE = 1 shl 12
        const val GENERICHIDE = 1 shl 13
        internal const val PATTERN_OFFSET_MASK = 0x7F_FFFF
        internal const val PATTERN_LENGTH_SHIFT = 23
        internal const val PATTERN_LENGTH_MASK = 0xFF
        internal const val LONG_PATTERN_LENGTH = 0xFF
        internal const val PATTERN_HAS_DOMAINS = Int.MIN_VALUE
        private const val MAX_REGEX_URL_LENGTH = 4096
        private const val SELECTORS_PER_RULE = 50
        private const val ESTIMATED_SELECTOR_CHARS = 24
        private const val HIGH_EXCEPTION_CACHE_SIZE = 16
        private const val HIDE_DECLARATION = "{display:none!important}\n"
        private const val HOST_MATCHED = -2
        // Valid packed patternMeta never equals -1 (long patterns always keep low 23 bits clear)
        private const val META_UNLOADED = -1
        private val NEVER: Pattern = Pattern.compile("a^")

        internal fun isLongPattern(offset: Int, length: Int): Boolean =
            offset < 0 || offset > PATTERN_OFFSET_MASK || length < 0 || length >= LONG_PATTERN_LENGTH

        internal fun packPatternMeta(offset: Int, length: Int, hasDomains: Boolean): Int {
            val domainsBit = if (hasDomains) PATTERN_HAS_DOMAINS else 0
            return if (isLongPattern(offset, length)) {
                domainsBit or (LONG_PATTERN_LENGTH shl PATTERN_LENGTH_SHIFT)
            } else {
                domainsBit or (length shl PATTERN_LENGTH_SHIFT) or offset
            }
        }

        /** Reads only the 32-byte header and returns the stored fingerprint after validating magic and version. */
        fun peekFingerprint(file: File): Long = EngineFile.readHeader(file).fingerprint

        /**
         * Loads an engine [writeTo] wrote via a read-only [java.nio.MappedByteBuffer] with streaming CRC32
         * validation (no section copies onto the Java heap). Throws [AdblockFormatException] for a file of
         * another format version, a damaged or a truncated one.
         */
        fun load(file: File, psl: PublicSuffixList): FilterEngine = readContent(EngineFile.read(file), psl)

        fun read(bytes: ByteArray, psl: PublicSuffixList): FilterEngine = readContent(EngineFile.read(bytes), psl)

        private fun readContent(content: EngineFile.Content, psl: PublicSuffixList): FilterEngine {
            val s = content.sections
            try {
                val tables = Array(Tables.COUNT) { t ->
                    IndexTable.of((0 until EngineFile.TABLE_ARRAYS).map { s.getValue(EngineFile.tableSection(t, it)) })
                }
                val engine = FilterEngine(
                    flags = s.getValue(EngineFile.FLAGS) as IntBuffer,
                    patternMeta = s.getValue(EngineFile.PATTERN_META) as IntBuffer,
                    longPatternIds = s.getValue(EngineFile.LONG_PATTERN_IDS) as IntBuffer,
                    longPatternOffsets = s.getValue(EngineFile.LONG_PATTERN_OFFSETS) as IntBuffer,
                    longPatternLengths = s.getValue(EngineFile.LONG_PATTERN_LENGTHS) as IntBuffer,
                    domainRefIds = s.getValue(EngineFile.DOMAIN_REF_IDS) as IntBuffer,
                    domainRefValues = s.getValue(EngineFile.DOMAIN_REF_VALUES) as IntBuffer,
                    pool = s.getValue(EngineFile.POOL) as ByteBuffer,
                    domainLists = s.getValue(EngineFile.DOMAIN_LISTS) as IntBuffer,
                    domainHashes = s.getValue(EngineFile.DOMAIN_HASHES) as LongBuffer,
                    regexIds = s.getValue(EngineFile.REGEX_IDS) as IntBuffer,
                    regexLiterals = s.getValue(EngineFile.REGEX_LITERALS) as IntBuffer,
                    tables = tables, psl = psl, pageBlockingFilters = (s.getValue(EngineFile.INFO) as IntBuffer).get(0),
                    cosmetics = CosmeticIndex.of((0 until CosmeticIndex.ARRAYS).map { s.getValue(EngineFile.cosmeticSection(it)) }),
                    fingerprint = content.fingerprint, createdAt = content.createdAt,
                    texts = null,
                )
                engine.validate()
                return engine
            } catch (e: AdblockFormatException) {
                throw e
            } catch (e: Exception) {
                //a missing section or a buffer of another type
                throw AdblockFormatException("bad engine file: $e")
            }
        }
    }

    /**
     * Checks that the buffers fit together. Only their sizes: element by element it would take most of the
     * load on a TV (a load runs once, in the interpreter of ART). The CRC of the file already guards against
     * damage; against a file of a buggy version the checks catch their exceptions ([match]).
     */
    private fun validate() {
        val n = flags.capacity()
        fun check(ok: Boolean, what: String) {
            if (!ok) throw AdblockFormatException("bad engine file: $what")
        }
        check(patternMeta.capacity() == n, "filter arrays")
        check(
            longPatternIds.capacity() == longPatternOffsets.capacity() &&
                longPatternIds.capacity() == longPatternLengths.capacity() &&
                longPatternIds.capacity() <= n,
            "long patterns",
        )
        check(domainRefIds.capacity() == domainRefValues.capacity() && domainRefIds.capacity() <= n, "domain refs")
        check(domainLists.capacity() % 4 == 0, "domain lists")
        check(regexLiterals.capacity() == regexIds.capacity() * 2 && regexIds.capacity() <= n, "regex")
        for (t in tables) {
            check(t.bucketStarts.capacity() > 0 && t.bucketStarts.get(t.bucketStarts.capacity() - 1) == t.bucketFilters.capacity(), "buckets")
            check(t.hostTags.capacity() == t.hostSlots.capacity() && t.tokenTags.capacity() == t.tokenSlots.capacity(), "slots")
            check(t.noTokenBucket in -1 until t.bucketStarts.capacity() - 1, "no-token bucket")
        }
        check(cosmetics.specificKeys.capacity() == cosmetics.specificSelectors.capacity(), "cosmetic specific")
        check(cosmetics.exceptionKeys.capacity() == cosmetics.exceptionSelectors.capacity(), "cosmetic exceptions")
        check(cosmetics.genericKeys.capacity() == cosmetics.genericSelectors.capacity(), "cosmetic generic")
        check(
            cosmetics.specificExclusionIndices.capacity() == cosmetics.specificExclusionRefs.capacity() &&
                cosmetics.specificExclusionIndices.capacity() <= cosmetics.specificSelectors.capacity(),
            "cosmetic specific exclusions",
        )
        check(
            cosmetics.genericExclusionIndices.capacity() == cosmetics.genericExclusionRefs.capacity() &&
                cosmetics.genericExclusionIndices.capacity() <= cosmetics.genericSelectors.capacity(),
            "cosmetic generic exclusions",
        )
        check(
            cosmetics.highExclusionIndices.capacity() == cosmetics.highExclusionRefs.capacity() &&
                cosmetics.highExclusionIndices.capacity() <= cosmetics.highSelectors.capacity(),
            "cosmetic high exclusions",
        )
    }

    /** What a thread knows about the request it checks, reused from request to request */
    private class Scratch {
        var originalUrl = ""
        var url = ""
        var host = ""
        var pageHost: String? = null
        var hostStart = -1
        var hostEnd = -1
        private var hostBoundsReady = false
        private var hostSuffixesReady = false
        private var tokensReady = false
        var tokens = IntArray(64)
        var tokenPositions = IntArray(64)
        var tokenCount = 0
        val hostSuffixStarts = IntArray(MAX_LABELS)
        val hostSuffixHashes = IntArray(MAX_LABELS)
        var hostSuffixCount = 0
        val pageSuffixHashes = LongArray(MAX_LABELS)
        private var pageSuffixes = -1
        private var thirdParty = UNKNOWN

        var lastPageUrl: String? = null
        var lastPageHost: String? = null
        var lastPageExceptions = 0

        /** For the page exceptions: they are checked between the checks of the request */
        val page: Scratch by lazy(LazyThreadSafetyMode.NONE) { Scratch() }

        /** The page host of [pageSuffixHashes] and of [pageSiteStart]: requests of one page share them */
        private var pageSuffixesHost: String? = null
        private var pageSiteHost: String? = null
        private var pageSiteStart = 0

        fun prepare(
            requestUrl: String,
            requestHost: String,
            page: String?,
            hostAlreadyLowercase: Boolean = false,
            pageAlreadyLowercase: Boolean = false,
        ) {
            originalUrl = requestUrl
            //patterns are lowercase ASCII (other characters percent-encoded), as urls are
            url = Hashing.asciiLowercase(requestUrl)
            host = if (hostAlreadyLowercase) requestHost else Hashing.asciiLowercase(requestHost)
            pageHost = if (page == null) null else if (pageAlreadyLowercase) page else Hashing.asciiLowercase(page)
            if (pageHost != pageSuffixesHost) pageSuffixes = -1
            thirdParty = UNKNOWN
            hostBoundsReady = false
            hostSuffixesReady = false
            tokensReady = false
        }

        fun preparePageHost(page: String) {
            val lower = Hashing.asciiLowercase(page)
            pageHost = lower
            if (lower != pageSuffixesHost) pageSuffixes = -1
        }

        fun hostStart(): Int {
            if (!hostBoundsReady) findHost()
            return hostStart
        }

        fun hostEnd(): Int {
            if (!hostBoundsReady) findHost()
            return hostEnd
        }

        fun ensureHostSuffixes() {
            if (!hostSuffixesReady) {
                hostSuffixes()
                hostSuffixesReady = true
            }
        }

        fun ensureTokens() {
            if (!tokensReady) {
                tokenize()
                tokensReady = true
            }
        }

        private fun findHost() {
            val scheme = url.indexOf("://")
            val from = if (scheme < 0) 0 else scheme + 3
            hostStart = if (url.startsWith(host, from)) from else if (host.isEmpty()) -1 else url.indexOf(host, from)
            hostEnd = if (hostStart < 0) -1 else hostStart + host.length
            hostBoundsReady = true
        }

        /** The hashes of the tokens of the url (as [Hashing.token], in the same pass) */
        private fun tokenize() {
            tokenCount = 0
            val u = url
            //as uBlock Origin: the tokens of a longer url (its query) find no more filters worth their time
            val length = minOf(u.length, MAX_TOKENIZED_LENGTH)
            var i = 0
            while (i < length) {
                var c = u[i]
                if (!Hashing.isTokenChar(c)) {
                    i++
                    continue
                }
                var h = Hashing.TOKEN_START
                var n = 0
                var j = i
                while (true) {
                    if (n < Hashing.TOKEN_HASH_CHARS) {
                        h = Hashing.tokenStep(h, c)
                        n++
                    }
                    j++
                    if (j == length) break
                    c = u[j]
                    if (!Hashing.isTokenChar(c)) break
                }
                if (j - i >= 2) {
                    if (tokenCount == tokens.size) {
                        tokens = tokens.copyOf(tokens.size * 2)
                        tokenPositions = tokenPositions.copyOf(tokens.size)
                    }
                    tokenPositions[tokenCount] = i
                    tokens[tokenCount++] = Hashing.finishToken(h)
                }
                i = j
            }
        }

        /**
         * The host and its suffixes with a dot, for host filters, longest first: one pass from the end of the
         * host ([Hashing.host] hashes from the last character)
         */
        private fun hostSuffixes() {
            hostSuffixCount = 0
            val h = host
            var hash = Hashing.TOKEN_START
            var dots = 0
            //the suffixes, shortest first, then turned around
            var count = 0
            for (i in h.length - 1 downTo 0) {
                val c = h[i]
                if (c == '.') {
                    dots++
                } else if (i == 0 || h[i - 1] == '.') {
                    //a suffix starts here; the top-level domain alone is no host filter
                    hash = Hashing.tokenStep(hash, c)
                    if (dots > 0 && count < MAX_LABELS) {
                        hostSuffixStarts[count] = i
                        hostSuffixHashes[count] = Hashing.finishToken(hash)
                        count++
                    }
                    continue
                }
                hash = Hashing.tokenStep(hash, c)
            }
            for (k in 0 until count / 2) {
                val start = hostSuffixStarts[k]
                hostSuffixStarts[k] = hostSuffixStarts[count - 1 - k]
                hostSuffixStarts[count - 1 - k] = start
                val hashK = hostSuffixHashes[k]
                hostSuffixHashes[k] = hostSuffixHashes[count - 1 - k]
                hostSuffixHashes[count - 1 - k] = hashK
            }
            hostSuffixCount = count
        }

        /** The page host and all its suffixes, longest first, for domain options; 0 without a page */
        fun pageSuffixCount(): Int {
            if (pageSuffixes >= 0) return pageSuffixes
            val p = pageHost
            pageSuffixesHost = p
            var count = 0
            if (p != null && p.isNotEmpty()) {
                var start = 0
                while (count < MAX_LABELS) {
                    pageSuffixHashes[count++] = Hashing.domain(p, start, p.length)
                    val dot = p.indexOf('.', start)
                    if (dot < 0) break
                    start = dot + 1
                }
            }
            pageSuffixes = count
            return count
        }

        /** Whether the request goes to another site than its page; null without a page */
        fun thirdParty(psl: PublicSuffixList): Boolean? {
            if (thirdParty == UNKNOWN) {
                val p = pageHost
                thirdParty = if (p == null || p.isEmpty()) NO_PAGE else if (sameSite(psl, host, p)) 0 else 1
            }
            return if (thirdParty == NO_PAGE) null else thirdParty == 1
        }

        /** [PublicSuffixList.isSameSite], with the site of the page kept for its next requests */
        private fun sameSite(psl: PublicSuffixList, requestHost: String, page: String): Boolean {
            if (requestHost == page) return true
            if (page != pageSiteHost) {
                pageSiteStart = psl.registrableDomainStart(page)
                pageSiteHost = page
            }
            val start = psl.registrableDomainStart(requestHost)
            val length = requestHost.length - start
            return length == page.length - pageSiteStart && requestHost.regionMatches(start, page, pageSiteStart, length)
        }

        private companion object {
            const val MAX_TOKENIZED_LENGTH = 2048
            const val MAX_LABELS = 16
            const val UNKNOWN = -1
            const val NO_PAGE = -2
        }
    }
}

/**
 * The element hiding of a page: the [css] to put into it at once, and whether the page should also ask for the
 * generic selectors of its classes and ids ([FilterEngine.genericHidingStyles]) as they appear
 */
class HidingStyles(val css: String, val generic: Boolean) {
    companion object {
        val NONE = HidingStyles("", false)
    }
}

/** An engine file of another format version, damaged or truncated */
class AdblockFormatException(message: String) : Exception(message)
