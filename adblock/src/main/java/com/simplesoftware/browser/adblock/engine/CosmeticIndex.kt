package com.simplesoftware.browser.adblock.engine

import com.simplesoftware.browser.adblock.parser.CosmeticFilter
import com.simplesoftware.browser.adblock.parser.DomainList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.LongBuffer

/**
 * The element hiding filters, compiled: each selector once in a pool, and sorted tables of 64-bit keys
 * (hashes of domains, or of the class or id a generic selector needs) to selector ids:
 * - specific: the selectors of a domain (and its subdomains), with the domains excluded from them;
 * - exceptions: the selectors not hidden on a domain (`domain#@#selector`);
 * - generic: the selectors of all sites that need an element with a class or id (`##.ad-box`, `##div#ad >
 *   a`), found by the classes and ids a page has (the page asks for them as they appear);
 * - high: the other generic selectors (`##[data-ad]`), hidden on every page.
 * Exclusions are offsets of domain lists of the engine (-1: none).
 *
 * Read-only access uses absolute buffer reads so lookups never mutate buffer positions across threads.
 */
internal class CosmeticIndex(
    val selectorPool: ByteBuffer,
    val selectorOffsets: IntBuffer,
    val specificKeys: LongBuffer,
    val specificSelectors: IntBuffer,
    val specificExclusions: IntBuffer,
    val exceptionKeys: LongBuffer,
    val exceptionSelectors: IntBuffer,
    val genericKeys: LongBuffer,
    val genericSelectors: IntBuffer,
    val genericExclusions: IntBuffer,
    val highSelectors: IntBuffer,
    val highExclusions: IntBuffer,
) {
    val selectorCount: Int get() = selectorOffsets.capacity() - 1
    val hasGeneric: Boolean get() = genericKeys.capacity() > 0

    fun selector(id: Int): String {
        val start = selectorOffsets.get(id)
        val len = selectorOffsets.get(id + 1) - start
        if (selectorPool.hasArray()) {
            return String(selectorPool.array(), selectorPool.arrayOffset() + start, len, Charsets.UTF_8)
        }
        val bytes = ByteArray(len)
        val dup = selectorPool.duplicate()
        dup.position(start)
        dup.get(bytes)
        return String(bytes, Charsets.UTF_8)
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

    fun buffers(): List<Any> = listOf(selectorPool, selectorOffsets, specificKeys, specificSelectors, specificExclusions,
        exceptionKeys, exceptionSelectors, genericKeys, genericSelectors, genericExclusions, highSelectors, highExclusions)

    val memoryBytes: Long get() = buffers().sumOf { EngineFile.byteSize(it) }

    val mappedBytes: Long get() = buffers().sumOf { if (EngineFile.isDirectBuffer(it)) EngineFile.byteSize(it) else 0L }

    val heapBufferBytes: Long get() = buffers().sumOf { if (EngineFile.isDirectBuffer(it)) 0L else EngineFile.byteSize(it) }

    companion object {
        const val ARRAYS = 12

        fun of(buffers: List<Any>) = CosmeticIndex(
            buffers[0] as ByteBuffer, buffers[1] as IntBuffer, buffers[2] as LongBuffer, buffers[3] as IntBuffer,
            buffers[4] as IntBuffer, buffers[5] as LongBuffer, buffers[6] as IntBuffer, buffers[7] as LongBuffer,
            buffers[8] as IntBuffer, buffers[9] as IntBuffer, buffers[10] as IntBuffer, buffers[11] as IntBuffer,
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
    private class Entry(val key: Long, val selector: Int, val exclusions: Int)

    private val selectorIds = HashMap<String, Int>()
    private val pool = ByteList(16 * 1024)
    private val offsets = IntList(1024).apply { add(0) }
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
                for (domain in include) exceptions += Entry(Hashing.domain(domain), selector, -1)
            } else if (exclude.isEmpty()) {
                globalExceptions += selector
            }
            return
        }
        val exclusions = if (exclude.isEmpty()) -1 else domainRef(DomainList(emptyList(), exclude))
        if (include.isNotEmpty()) {
            for (domain in include) specific += Entry(Hashing.domain(domain), selector, exclusions)
            return
        }
        val key = CosmeticIndex.genericKey(filter.selector)
        if (key != null) generic += Entry(key, selector, exclusions) else high += Entry(0, selector, exclusions)
    }

    private fun selectorId(selector: String): Int = selectorIds.getOrPut(selector) {
        pool.addAll(selector.toByteArray(Charsets.UTF_8))
        offsets.add(pool.size)
        offsets.size - 2
    }

    fun build(): CosmeticIndex {
        selectorIds.clear()
        fun buildUsable(entries: ArrayList<Entry>): Triple<LongArray, IntArray, IntArray> {
            val sorted = entries.filter { it.selector !in globalExceptions }.sortedBy { it.key }
            entries.clear()
            val keys = LongArray(sorted.size) { sorted[it].key }
            val selectors = IntArray(sorted.size) { sorted[it].selector }
            val exclusions = IntArray(sorted.size) { sorted[it].exclusions }
            return Triple(keys, selectors, exclusions)
        }
        val (specificKeys, specificSelectors, specificExclusions) = buildUsable(specific)
        val (genericKeys, genericSelectors, genericExclusions) = buildUsable(generic)
        val (_, highSelectors, highExclusions) = buildUsable(high)
        globalExceptions.clear()
        val exceptionEntries = exceptions.sortedBy { it.key }
        exceptions.clear()
        return CosmeticIndex(
            selectorPool = ByteBuffer.wrap(pool.toArray()).order(ByteOrder.LITTLE_ENDIAN),
            selectorOffsets = IntBuffer.wrap(offsets.toArray()),
            specificKeys = LongBuffer.wrap(specificKeys),
            specificSelectors = IntBuffer.wrap(specificSelectors),
            specificExclusions = IntBuffer.wrap(specificExclusions),
            exceptionKeys = LongBuffer.wrap(LongArray(exceptionEntries.size) { exceptionEntries[it].key }),
            exceptionSelectors = IntBuffer.wrap(IntArray(exceptionEntries.size) { exceptionEntries[it].selector }),
            genericKeys = LongBuffer.wrap(genericKeys),
            genericSelectors = IntBuffer.wrap(genericSelectors),
            genericExclusions = IntBuffer.wrap(genericExclusions),
            highSelectors = IntBuffer.wrap(highSelectors),
            highExclusions = IntBuffer.wrap(highExclusions),
        )
    }
}
