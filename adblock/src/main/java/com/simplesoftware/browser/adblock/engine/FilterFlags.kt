package com.simplesoftware.browser.adblock.engine

import com.simplesoftware.browser.adblock.ResourceType

/** The bits of the flags of a compiled request filter; the low bits are its [ResourceType]s */
internal object FilterFlags {
    const val TYPES = ResourceType.ALL
    const val THIRD_PARTY = 1 shl 12
    const val FIRST_PARTY = 1 shl 13
    const val IMPORTANT = 1 shl 14
    const val MATCH_CASE = 1 shl 15
    const val ANCHOR_HOST = 1 shl 16
    const val ANCHOR_START = 1 shl 17
    const val ANCHOR_END = 1 shl 18
    const val REGEX = 1 shl 19
    const val EXCEPTION = 1 shl 20
    const val ELEMHIDE = 1 shl 21
    const val GENERICHIDE = 1 shl 22
    /** `||host^`: the pattern is the host, found through the host index */
    const val HOST_ONLY = 1 shl 23
    /** The pattern has a `*`: without one the matcher need not look for its segments */
    const val WILDCARD = 1 shl 24
    /**
     * Bits 25 to 31: where the token the filter is indexed by starts in its pattern, so that the engine
     * checks the pattern only where the url has that token; [TOKEN_OFFSET_UNKNOWN] when a `*` comes before
     * it, it is further than 126, or the filter is not indexed by a token
     */
    const val TOKEN_OFFSET_SHIFT = 25
    const val TOKEN_OFFSET_UNKNOWN = 0x7F

    fun tokenOffset(flags: Int) = (flags ushr TOKEN_OFFSET_SHIFT) and TOKEN_OFFSET_UNKNOWN
}

/** The tables of filters */
internal object Tables {
    /** Exceptions for pages: `$document`, `$elemhide`, `$generichide` */
    const val PAGE = 0
    /** Blocking filters with `$important`, asked only when an exception matched (they are in [BLOCK] too) */
    const val IMPORTANT = 1
    /** All blocking filters */
    const val BLOCK = 2
    /** Exceptions for requests */
    const val ALLOW = 3
    const val COUNT = 4
}

/** Growable arrays of primitives for the compiler */
internal class IntList(capacity: Int = 1024) {
    var array = IntArray(capacity)
        private set
    var size = 0
        private set

    fun add(value: Int) {
        if (size == array.size) array = array.copyOf(size * 2)
        array[size++] = value
    }

    operator fun get(i: Int) = array[i]
    fun toArray(): IntArray = array.copyOf(size)
}

internal class LongList(capacity: Int = 1024) {
    private var array = LongArray(capacity)
    var size = 0
        private set

    fun add(value: Long) {
        if (size == array.size) array = array.copyOf(size * 2)
        array[size++] = value
    }

    fun toArray(): LongArray = array.copyOf(size)
}

internal class ByteList(capacity: Int = 64 * 1024) {
    private var array = ByteArray(capacity)
    var size = 0
        private set

    fun add(value: Byte) {
        if (size == array.size) array = array.copyOf(size * 2)
        array[size++] = value
    }

    fun addAll(values: ByteArray) {
        if (values.isEmpty()) return
        val needed = size + values.size
        require(needed >= 0) { "ByteList overflow" }
        if (needed > array.size) {
            var newCap = maxOf(array.size, 1)
            while (newCap in 1 until needed) {
                val next = newCap shl 1
                newCap = if (next > newCap) next else needed
            }
            array = array.copyOf(newCap)
        }
        values.copyInto(array, size)
        size = needed
    }

    fun toArray(): ByteArray = array.copyOf(size)
}

/**
 * Primitive open-addressing int-to-int hash map (linear probing, no boxing) for the compiler.
 * Supports arbitrary keys and values, including 0 and negative values.
 */
internal class IntIntMap(initialCapacity: Int = 1024) {
    private var keys: IntArray
    private var values: IntArray
    private var occupied: BooleanArray
    private var threshold: Int
    var size = 0
        private set

    init {
        val capacity = tableSizeFor(initialCapacity)
        keys = IntArray(capacity)
        values = IntArray(capacity)
        occupied = BooleanArray(capacity)
        threshold = capacity - (capacity ushr 2)
    }

    fun get(key: Int, defaultValue: Int = 0): Int {
        val mask = keys.size - 1
        var i = indexFor(key, mask)
        while (occupied[i]) {
            if (keys[i] == key) return values[i]
            i = (i + 1) and mask
        }
        return defaultValue
    }

    fun put(key: Int, value: Int) {
        val mask = keys.size - 1
        var i = indexFor(key, mask)
        while (occupied[i]) {
            if (keys[i] == key) {
                values[i] = value
                return
            }
            i = (i + 1) and mask
        }
        occupied[i] = true
        keys[i] = key
        values[i] = value
        size++
        if (size >= threshold) resize()
    }

    fun increment(key: Int): Int {
        val mask = keys.size - 1
        var i = indexFor(key, mask)
        while (occupied[i]) {
            if (keys[i] == key) {
                val next = values[i] + 1
                values[i] = next
                return next
            }
            i = (i + 1) and mask
        }
        occupied[i] = true
        keys[i] = key
        values[i] = 1
        size++
        if (size >= threshold) resize()
        return 1
    }

    private fun resize() {
        val oldKeys = keys
        val oldValues = values
        val oldOccupied = occupied
        val newCapacity = oldKeys.size shl 1
        check(newCapacity > oldKeys.size) { "IntIntMap overflow" }
        val newKeys = IntArray(newCapacity)
        val newValues = IntArray(newCapacity)
        val newOccupied = BooleanArray(newCapacity)
        val mask = newCapacity - 1
        for (oldIndex in oldKeys.indices) {
            if (!oldOccupied[oldIndex]) continue
            val key = oldKeys[oldIndex]
            var i = indexFor(key, mask)
            while (newOccupied[i]) i = (i + 1) and mask
            newOccupied[i] = true
            newKeys[i] = key
            newValues[i] = oldValues[oldIndex]
        }
        keys = newKeys
        values = newValues
        occupied = newOccupied
        threshold = newCapacity - (newCapacity ushr 2)
    }

    private fun indexFor(key: Int, mask: Int): Int {
        val h = key * -1640531527
        return (h xor (h ushr 16)) and mask
    }

    private companion object {
        fun tableSizeFor(requested: Int): Int {
            var n = maxOf(requested, 16) - 1
            n = n or (n ushr 1)
            n = n or (n ushr 2)
            n = n or (n ushr 4)
            n = n or (n ushr 8)
            n = n or (n ushr 16)
            return if (n < 0) 1 shl 30 else n + 1
        }
    }
}
