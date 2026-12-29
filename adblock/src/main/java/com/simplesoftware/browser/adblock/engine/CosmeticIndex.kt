package com.simplesoftware.browser.adblock.engine

import com.simplesoftware.browser.adblock.parser.CosmeticFilter
import com.simplesoftware.browser.adblock.parser.DomainList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.CharBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.nio.charset.CodingErrorAction

/**
 * The element hiding filters, compiled: each selector once in a pool, and sorted tables of 64-bit keys
 * (hashes of domains, or of the class or id a generic selector needs) to selector ids:
 * - specific: the selectors of a domain (and its subdomains), with the domains excluded from them;
 * - exceptions: the selectors not hidden on a domain (`domain#@#selector`);
 * - generic: the selectors of all sites that need an element with a class or id (`##.ad-box`, `##div#ad >
 *   a`), found by the classes and ids a page has (the page asks for them as they appear);
 * - high: the other generic selectors (`##[data-ad]`), hidden on every page.
 * Exclusions are stored sparsely as sorted (entry index, domain list offset) pairs (-1 when absent).
 *
 * Read-only access uses absolute buffer reads so lookups never mutate buffer positions across threads.
 */
internal class CosmeticIndex(
    val selectorPool: ByteBuffer,
    val selectorOffsets: IntBuffer,
    val specificKeys: LongBuffer,
    val specificSelectors: IntBuffer,
    val specificExclusionIndices: IntBuffer,
    val specificExclusionRefs: IntBuffer,
    val exceptionKeys: LongBuffer,
    val exceptionSelectors: IntBuffer,
    val genericKeys: LongBuffer,
    val genericSelectors: IntBuffer,
    val genericExclusionIndices: IntBuffer,
    val genericExclusionRefs: IntBuffer,
    val highSelectors: IntBuffer,
    val highExclusionIndices: IntBuffer,
    val highExclusionRefs: IntBuffer,
) {
    val selectorCount: Int get() = selectorOffsets.capacity() - 1
    val hasGeneric: Boolean get() = genericKeys.capacity() > 0

    fun selectorPoolDuplicateOrNull(): ByteBuffer? = if (selectorPool.hasArray()) null else selectorPool.duplicate()

    fun selector(id: Int, poolDuplicate: ByteBuffer? = selectorPoolDuplicateOrNull()): String {
        val start = selectorOffsets.get(id)
        val len = selectorOffsets.get(id + 1) - start
        if (selectorPool.hasArray()) {
            return String(selectorPool.array(), selectorPool.arrayOffset() + start, len, Charsets.UTF_8)
        }
        val scratch = selectorScratch.get()!!
        val dup = poolDuplicate ?: selectorPool.duplicate()
        return scratch.decode(dup, start, len)
    }

    /** Appends selector [id] directly to [target] using thread-local scratch buffers (zero per-selector ByteArray alloc) */
    fun appendSelector(id: Int, target: StringBuilder, poolDuplicate: ByteBuffer? = selectorPoolDuplicateOrNull()) {
        val start = selectorOffsets.get(id)
        val len = selectorOffsets.get(id + 1) - start
        if (len == 0) return
        if (selectorPool.hasArray()) {
            target.append(String(selectorPool.array(), selectorPool.arrayOffset() + start, len, Charsets.UTF_8))
            return
        }
        val scratch = selectorScratch.get()!!
        val dup = poolDuplicate ?: selectorPool.duplicate()
        scratch.appendTo(dup, start, len, target)
    }

    private class SelectorScratch {
        var bytes = ByteArray(128)
        var chars = CharArray(128)
        private var byteBuf = ByteBuffer.wrap(bytes)
        private var charBuf = CharBuffer.wrap(chars)
        private val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)

        private fun ensureBytes(len: Int): ByteArray {
            if (bytes.size < len) {
                var newSize = bytes.size
                while (newSize < len) newSize = newSize shl 1
                bytes = ByteArray(newSize)
                byteBuf = ByteBuffer.wrap(bytes)
            }
            return bytes
        }

        private fun ensureChars(len: Int): CharArray {
            if (chars.size < len) {
                var newSize = chars.size
                while (newSize < len) newSize = newSize shl 1
                chars = CharArray(newSize)
                charBuf = CharBuffer.wrap(chars)
            }
            return chars
        }

        private fun readAndDecode(pool: ByteBuffer, start: Int, len: Int): Int {
            val b = ensureBytes(len)
            pool.position(start)
            pool.get(b, 0, len)
            val c = ensureChars(len)
            // Fast path for ASCII selectors (the vast majority)
            var i = 0
            while (i < len) {
                val v = b[i].toInt()
                if (v < 0) break
                c[i] = v.toChar()
                i++
            }
            if (i == len) return len
            decoder.reset()
            byteBuf.position(0).limit(len)
            charBuf.position(0).limit(c.size)
            decoder.decode(byteBuf, charBuf, true)
            decoder.flush(charBuf)
            return charBuf.position()
        }

        fun decode(pool: ByteBuffer, start: Int, len: Int): String {
            if (len == 0) return ""
            val decoded = readAndDecode(pool, start, len)
            return String(chars, 0, decoded)
        }

        fun appendTo(pool: ByteBuffer, start: Int, len: Int, target: StringBuilder) {
            val decoded = readAndDecode(pool, start, len)
            target.append(chars, 0, decoded)
        }
    }

    /** The first index of [key] in the sorted [keys]; the entries of the key follow it */
    fun firstIndex(keys: LongBuffer, key: Long): Int {
        var low = 0
        var high = keys.capacity()
        while (low < high) {
            val mid = (low + high) ushr 1
            if (keys.get(mid) < key) low = mid + 1 else high = mid
        }
        return low
    }

    /** The domain list offset for [entryIndex] from sparse sorted [indices]/[refs], or -1 if none */
    fun exclusionOf(indices: IntBuffer, refs: IntBuffer, entryIndex: Int): Int {
        var high = indices.capacity() - 1
        if (high < 0) return -1
        var low = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midVal = indices.get(mid)
            when {
                midVal < entryIndex -> low = mid + 1
                midVal > entryIndex -> high = mid - 1
                else -> return refs.get(mid)
            }
        }
        return -1
    }

    fun buffers(): List<Any> = listOf(
        selectorPool, selectorOffsets,
        specificKeys, specificSelectors, specificExclusionIndices, specificExclusionRefs,
        exceptionKeys, exceptionSelectors,
        genericKeys, genericSelectors, genericExclusionIndices, genericExclusionRefs,
        highSelectors, highExclusionIndices, highExclusionRefs,
    )

    val memoryBytes: Long get() = buffers().sumOf { EngineFile.byteSize(it) }

    val mappedBytes: Long get() = buffers().sumOf { if (EngineFile.isDirectBuffer(it)) EngineFile.byteSize(it) else 0L }

    val heapBufferBytes: Long get() = buffers().sumOf { if (EngineFile.isDirectBuffer(it)) 0L else EngineFile.byteSize(it) }

    companion object {
        const val ARRAYS = 15

        private val selectorScratch = object : ThreadLocal<SelectorScratch>() {
            override fun initialValue() = SelectorScratch()
        }

        fun of(buffers: List<Any>) = CosmeticIndex(
            selectorPool = buffers[0] as ByteBuffer,
            selectorOffsets = buffers[1] as IntBuffer,
            specificKeys = buffers[2] as LongBuffer,
            specificSelectors = buffers[3] as IntBuffer,
            specificExclusionIndices = buffers[4] as IntBuffer,
            specificExclusionRefs = buffers[5] as IntBuffer,
            exceptionKeys = buffers[6] as LongBuffer,
            exceptionSelectors = buffers[7] as IntBuffer,
            genericKeys = buffers[8] as LongBuffer,
            genericSelectors = buffers[9] as IntBuffer,
            genericExclusionIndices = buffers[10] as IntBuffer,
            genericExclusionRefs = buffers[11] as IntBuffer,
            highSelectors = buffers[12] as IntBuffer,
            highExclusionIndices = buffers[13] as IntBuffer,
            highExclusionRefs = buffers[14] as IntBuffer,
        )

        /**
         * The key of the class or id every element the generic [selector] matches has: the first one of its
         * first compound selector (`div.ad > a` needs class `ad`); null when it starts otherwise (an
         * attribute, a tag alone, an escaped name)
         */
        fun genericKey(selector: String): Long? {
            var i = 0
            //a tag name before it
            while (i < selector.length && (selector[i].isLetterOrDigit() || selector[i] == '-')) i++
            if (i >= selector.length) return null
            val prefix = selector[i]
            if (prefix != '.' && prefix != '#') return null
            val start = i + 1
            var end = start
            while (end < selector.length && isNameChar(selector[end])) end++
            if (end == start) return null
            if (end < selector.length && selector[end] !in NAME_ENDS) return null
            return Hashing.nameKey(prefix, selector, start, end)
        }

        private const val NAME_ENDS = " >+~.#[:"

        private fun isNameChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_' ||
                c.code >= 0x80
    }
}

/** Collects the element hiding filters of the lists for a [CosmeticIndex] */
internal class CosmeticCompiler(private val domainRef: (DomainList) -> Int) {
    private class Entry(val key: Long, val selector: Int, val exclude: List<String>?)

    private val selectorIds = HashMap<String, Int>()
    private val tempSelectors = ArrayList<String>(1024)
    private val specific = ArrayList<Entry>()
    private val exceptions = ArrayList<Entry>()
    private val generic = ArrayList<Entry>()
    private val high = ArrayList<Entry>()
    /** `#@#selector` without domains: the selector is hidden nowhere */
    private val globalExceptions = HashSet<Int>()

    fun add(filter: CosmeticFilter) {
        val selector = selectorId(filter.selector)
        val include = filter.domains?.include.orEmpty()
        val exclude = filter.domains?.exclude.orEmpty()
        if (filter.isException) {
            if (include.isNotEmpty()) {
                for (domain in include) exceptions += Entry(Hashing.domain(domain), selector, null)
            } else if (exclude.isEmpty()) {
                globalExceptions += selector
            }
            return
        }
        val excl = if (exclude.isEmpty()) null else exclude
        if (include.isNotEmpty()) {
            for (domain in include) specific += Entry(Hashing.domain(domain), selector, excl)
            return
        }
        val key = CosmeticIndex.genericKey(filter.selector)
        if (key != null) generic += Entry(key, selector, excl) else high += Entry(0, selector, excl)
    }

    private fun selectorId(selector: String): Int = selectorIds.getOrPut(selector) {
        val id = tempSelectors.size
        tempSelectors += selector
        id
    }

    fun build(): CosmeticIndex {
        selectorIds.clear()
        val pool = ByteList(16 * 1024)
        val offsets = IntList(1024).apply { add(0) }
        val remap = IntArray(tempSelectors.size) { -1 }
        var nextSelectorId = 0

        fun liveSelectorId(tempId: Int): Int {
            var mapped = remap[tempId]
            if (mapped < 0) {
                mapped = nextSelectorId++
                remap[tempId] = mapped
                pool.addAll(tempSelectors[tempId].toByteArray(Charsets.UTF_8))
                offsets.add(pool.size)
            }
            return mapped
        }

        class SparseGroup(
            val keys: LongArray,
            val selectors: IntArray,
            val exclusionIndices: IntArray,
            val exclusionRefs: IntArray,
        )

        fun buildUsable(entries: ArrayList<Entry>): SparseGroup {
            var w = 0
            for (i in 0 until entries.size) {
                val entry = entries[i]
                if (entry.selector !in globalExceptions) entries[w++] = entry
            }
            if (w < entries.size) entries.subList(w, entries.size).clear()
            if (w > 1) entries.sortBy { it.key }
            val keys = LongArray(w)
            val selectors = IntArray(w)
            var exclIndices: IntList? = null
            var exclRefs: IntList? = null
            for (i in 0 until w) {
                val entry = entries[i]
                keys[i] = entry.key
                selectors[i] = liveSelectorId(entry.selector)
                val excl = entry.exclude
                if (excl != null) {
                    if (exclIndices == null) {
                        exclIndices = IntList(16)
                        exclRefs = IntList(16)
                    }
                    exclIndices.add(i)
                    exclRefs!!.add(domainRef(DomainList(emptyList(), excl)))
                }
            }
            entries.clear()
            return SparseGroup(
                keys = keys,
                selectors = selectors,
                exclusionIndices = exclIndices?.toArray() ?: IntArray(0),
                exclusionRefs = exclRefs?.toArray() ?: IntArray(0),
            )
        }

        val specificGroup = buildUsable(specific)
        val genericGroup = buildUsable(generic)
        val highGroup = buildUsable(high)
        globalExceptions.clear()

        // Drop unmatched domain#@#selector exceptions whose selector has no live hiding rule
        var ew = 0
        for (i in 0 until exceptions.size) {
            val entry = exceptions[i]
            if (remap[entry.selector] >= 0) exceptions[ew++] = entry
        }
        if (ew < exceptions.size) exceptions.subList(ew, exceptions.size).clear()
        if (ew > 1) exceptions.sortBy { it.key }
        val exceptionKeys = LongArray(ew)
        val exceptionSelectors = IntArray(ew)
        for (i in 0 until ew) {
            val entry = exceptions[i]
            exceptionKeys[i] = entry.key
            exceptionSelectors[i] = remap[entry.selector]
        }
        exceptions.clear()
        tempSelectors.clear()

        return CosmeticIndex(
            selectorPool = ByteBuffer.wrap(pool.toArray()).order(ByteOrder.LITTLE_ENDIAN),
            selectorOffsets = IntBuffer.wrap(offsets.toArray()),
            specificKeys = LongBuffer.wrap(specificGroup.keys),
            specificSelectors = IntBuffer.wrap(specificGroup.selectors),
            specificExclusionIndices = IntBuffer.wrap(specificGroup.exclusionIndices),
            specificExclusionRefs = IntBuffer.wrap(specificGroup.exclusionRefs),
            exceptionKeys = LongBuffer.wrap(exceptionKeys),
            exceptionSelectors = IntBuffer.wrap(exceptionSelectors),
            genericKeys = LongBuffer.wrap(genericGroup.keys),
            genericSelectors = IntBuffer.wrap(genericGroup.selectors),
            genericExclusionIndices = IntBuffer.wrap(genericGroup.exclusionIndices),
            genericExclusionRefs = IntBuffer.wrap(genericGroup.exclusionRefs),
            highSelectors = IntBuffer.wrap(highGroup.selectors),
            highExclusionIndices = IntBuffer.wrap(highGroup.exclusionIndices),
            highExclusionRefs = IntBuffer.wrap(highGroup.exclusionRefs),
        )
    }
}
