package com.simplesoftware.browser.adblock.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FilterFlagsTest {
    @Test
    fun intIntMapHandlesEdgeKeysValuesAndResizing() {
        val map = IntIntMap(initialCapacity = 16)
        assertEquals(0, map.size)
        assertEquals(0, map.get(0))
        assertEquals(-7, map.get(42, defaultValue = -7))

        val edgeKeys = intArrayOf(0, -1, 1, Int.MIN_VALUE, Int.MAX_VALUE, 16, 32, -16)
        for ((idx, key) in edgeKeys.withIndex()) {
            map.put(key, idx - 3)
        }
        assertEquals(edgeKeys.size, map.size)
        for ((idx, key) in edgeKeys.withIndex()) {
            assertEquals(idx - 3, map.get(key, defaultValue = 999))
        }

        map.put(0, 0)
        assertEquals(0, map.get(0, defaultValue = 999))
        assertEquals(edgeKeys.size, map.size)

        assertEquals(1, map.increment(100))
        assertEquals(2, map.increment(100))
        assertEquals(1, map.increment(0))
        assertEquals(2, map.get(100))
        assertEquals(1, map.get(0))

        // Insert enough entries to trigger multiple resizes and verify all counts stay intact.
        val count = 2000
        for (i in 0 until count) {
            val k = i * 31 - 10_000
            assertEquals(1, map.increment(k))
            assertEquals(2, map.increment(k))
        }
        for (i in 0 until count) {
            val k = i * 31 - 10_000
            assertEquals(2, map.get(k))
        }
        assertEquals(2, map.get(100))
        assertEquals(edgeKeys.size + 1 + count, map.size)
    }

    @Test
    fun byteListAddAllHandlesEmptyGrowthAndZeroInitialCapacity() {
        val list = ByteList(capacity = 0)
        list.addAll(ByteArray(0))
        assertEquals(0, list.size)

        val first = byteArrayOf(1, 2, 3)
        list.addAll(first)
        assertArrayEquals(first, list.toArray())

        val second = ByteArray(100) { (it * 3 - 50).toByte() }
        list.addAll(second)
        assertEquals(first.size + second.size, list.size)
        assertArrayEquals(first + second, list.toArray())

        list.addAll(ByteArray(0))
        assertEquals(first.size + second.size, list.size)
    }
}
