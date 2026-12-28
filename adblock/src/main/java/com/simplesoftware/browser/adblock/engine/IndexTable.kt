package com.simplesoftware.browser.adblock.engine

import java.nio.IntBuffer
import java.nio.ShortBuffer

/**
 * An index of filters: the filters found by the folded 16-bit tag of a host ([hostTags]) or of a token
 * ([tokenTags]), plus the bucket of filters without either ([noTokenBucket]), which every request checks.
 *
 * The tags are open addressing tables (linear probing, about 1.20 slots per key). A slot holds 0 when empty,
 * `-(id + 1)` for a key of a single filter (most keys), or `bucket + 1` for a key of several: bucket b is
 * `bucketFilters[bucketStarts[b] until bucketStarts[b + 1]]`.
 * Tags are lossy fingerprints (16 bits of the 32-bit hash), so callers must verify every candidate with a
 * matching tag and continue probing until an empty slot is reached (or a match stops the search).
 *
 * Read-only access uses absolute [IntBuffer.get] and [ShortBuffer.get] so lookups never mutate buffer
 * positions across threads.
 */
internal class IndexTable(
    val hostTags: ShortBuffer,
    val hostSlots: IntBuffer,
    val tokenTags: ShortBuffer,
    val tokenSlots: IntBuffer,
    val bucketStarts: IntBuffer,
    val bucketFilters: IntBuffer,
    val noTokenBucket: Int,
    /** The number of filters in the table */
    val filterCount: Int,
) {
    /** Calls [action] with each slot whose host tag matches [hash] until it returns true or probing ends */
    inline fun forEachHostSlot(hash: Int, action: (Int) -> Boolean): Boolean =
        forEachSlot(hostTags, hostSlots, hash, action)

    /** Calls [action] with each slot whose token tag matches [hash] until it returns true or probing ends */
    inline fun forEachTokenSlot(hash: Int, action: (Int) -> Boolean): Boolean =
        forEachSlot(tokenTags, tokenSlots, hash, action)

    inline fun forEachSlot(tags: ShortBuffer, slots: IntBuffer, hash: Int, action: (Int) -> Boolean): Boolean {
        val size = slots.capacity()
        if (size == 0) return false
        val tag = tagOf(hash)
        var i = (hash and Int.MAX_VALUE) % size
        while (true) {
            val value = slots.get(i)
            if (value == 0) return false
            if (tags.get(i) == tag && action(value)) return true
            i++
            if (i == size) i = 0
        }
    }

    val noTokenSize: Int
        get() = if (noTokenBucket < 0) 0 else bucketStarts.get(noTokenBucket + 1) - bucketStarts.get(noTokenBucket)

    fun buffers(): List<Any> = listOf(hostTags, hostSlots, tokenTags, tokenSlots, bucketStarts, bucketFilters,
        IntBuffer.wrap(intArrayOf(noTokenBucket, filterCount)))

    companion object {
        fun tagOf(hash: Int): Short = ((hash ushr 16) xor hash).toShort()

        /** From the buffers of [buffers], in their order */
        fun of(buffers: List<Any>): IndexTable {
            val info = buffers[6] as IntBuffer
            return IndexTable(buffers[0] as ShortBuffer, buffers[1] as IntBuffer, buffers[2] as ShortBuffer,
                buffers[3] as IntBuffer, buffers[4] as IntBuffer, buffers[5] as IntBuffer, info.get(0), info.get(1))
        }

        /**
         * Builds the table of the filters [hostKeyed] (filter ids by the hash of their host), [tokenKeyed] (by the hash
         * of their token) and [unkeyed]
         */
        fun build(hostKeyed: Map<Int, IntList>, tokenKeyed: Map<Int, IntList>, unkeyed: IntArray): IndexTable {
            val starts = IntList(64)
            val filters = IntList(256)
            fun addBucket(ids: IntList): Int {
                starts.add(filters.size)
                val arr = ids.array
                for (i in 0 until ids.size) filters.add(arr[i])
                return starts.size - 1
            }
            fun addBucket(ids: IntArray): Int {
                starts.add(filters.size)
                for (id in ids) filters.add(id)
                return starts.size - 1
            }
            fun slotValue(ids: IntList) = if (ids.size == 1) -(ids[0] + 1) else addBucket(ids) + 1

            val (hostTags, hostSlots) = fill(hostKeyed, ::slotValue)
            val (tokenTags, tokenSlots) = fill(tokenKeyed, ::slotValue)
            val noTokenBucket = if (unkeyed.isEmpty()) -1 else addBucket(unkeyed)
            starts.add(filters.size)
            val count = hostKeyed.values.sumOf { it.size } + tokenKeyed.values.sumOf { it.size } + unkeyed.size
            return IndexTable(ShortBuffer.wrap(hostTags), IntBuffer.wrap(hostSlots), ShortBuffer.wrap(tokenTags),
                IntBuffer.wrap(tokenSlots), IntBuffer.wrap(starts.toArray()), IntBuffer.wrap(filters.toArray()),
                noTokenBucket, count)
        }

        private fun fill(keyed: Map<Int, IntList>, slotValue: (IntList) -> Int): Pair<ShortArray, IntArray> {
            if (keyed.isEmpty()) return ShortArray(0) to IntArray(0)
            // ~83.3% load factor; + 1 guarantees at least one empty slot so linear probing always terminates
            val size = maxOf(1, keyed.size + keyed.size / 5 + 1)
            val tags = ShortArray(size)
            val slots = IntArray(size)
            //sorted, so that the same filters give the same file
            for (hash in keyed.keys.sorted()) {
                var i = (hash and Int.MAX_VALUE) % size
                while (slots[i] != 0) {
                    i++
                    if (i == size) i = 0
                }
                slots[i] = slotValue(keyed.getValue(hash))
                tags[i] = tagOf(hash)
            }
            return tags to slots
        }
    }
}
