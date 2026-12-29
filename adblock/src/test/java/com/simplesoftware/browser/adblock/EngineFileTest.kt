package com.simplesoftware.browser.adblock

import com.simplesoftware.browser.adblock.TestPsl.psl
import com.simplesoftware.browser.adblock.engine.EngineFile
import com.simplesoftware.browser.adblock.engine.Hashing
import com.simplesoftware.browser.adblock.engine.IndexTable
import com.simplesoftware.browser.adblock.engine.IntList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.IntBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class EngineFileTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val lines = arrayOf(
        "||ads.example.net^", "@@||ads.example.net/ok^", "||track.example.org^\$third-party,image",
        "/banner\\d+\\.gif/", "/ads.js\$domain=example.com|~sub.example.com", "@@||news.example.com^\$document",
        "-advert-", "ad_banner", "||important.example^\$important",
    )
    private val requests = listOf(
        "https://ads.example.net/1.js" to "https://example.com/",
        "https://ads.example.net/ok/1.js" to "https://example.com/",
        "https://track.example.org/p.gif" to "https://example.com/",
        "https://x.com/banner12.gif" to "https://example.com/",
        "https://x.com/ads.js" to "https://sub.example.com/",
        "https://x.com/ads.js" to "https://www.example.com/",
        "https://ads.example.net/1.js" to "https://news.example.com/",
        "https://x.com/top-advert-1.gif" to "https://example.com/",
        "https://x.com/ad_banner.png" to "https://example.com/",
        "https://important.example/a" to "https://example.com/",
    )
    private val types = listOf(ResourceType.SCRIPT, ResourceType.IMAGE, ResourceType.SCRIPT or ResourceType.XHR)

    private fun results(engine: FilterEngine) = requests.flatMap { (url, page) ->
        types.map { engine.check(url, page, it) }
    }

    @Test
    fun loadedEngineDecidesAsTheCompiledOne() {
        val compiled = TestPsl.compile(*lines)
        val file = File(temp.root, "engine.bin")
        compiled.writeTo(file)
        val loaded = FilterEngine.load(file, psl)
        assertEquals(results(compiled), results(loaded))
        assertTrue(results(loaded).contains(MatchResult.BLOCK) && results(loaded).contains(MatchResult.ALLOW))
        assertEquals(compiled.filterCount, loaded.filterCount)
        assertEquals(compiled.createdAt, loaded.createdAt)
        assertFalse(File(temp.root, "engine.bin.tmp").exists())
    }

    @Test
    fun fingerprintIsKept() {
        val compiler = FilterCompiler()
        compiler.addList(lines.asSequence())
        val file = File(temp.root, "engine.bin")
        compiler.build(psl, fingerprint = 0x1234_5678_9abc_def0).writeTo(file)
        assertEquals(0x1234_5678_9abc_def0, FilterEngine.peekFingerprint(file))
        assertEquals(0x1234_5678_9abc_def0, FilterEngine.load(file, psl).fingerprint)
    }

    @Test
    fun writingAgainReplacesTheFile() {
        val file = File(temp.root, "engine.bin")
        TestPsl.compile("||a.example.net^").writeTo(file)
        TestPsl.compile("||b.example.net^").writeTo(file)
        val loaded = FilterEngine.load(file, psl)
        assertEquals(MatchResult.NONE, loaded.check("https://a.example.net/"))
        assertEquals(MatchResult.BLOCK, loaded.check("https://b.example.net/"))
    }

    @Test
    fun damagedFilesAreRejected() {
        val file = File(temp.root, "engine.bin")
        TestPsl.compile(*lines).writeTo(file)
        val good = file.readBytes()

        assertRejected(ByteArray(0))
        assertRejected(good.copyOf(20))
        assertRejected(good.copyOf(good.size - 8))
        assertRejected(good + ByteArray(8))
        //a byte of the body
        assertRejected(good.copyOf().also { it[good.size / 2] = (it[good.size / 2] + 1).toByte() })
        //another magic
        assertRejected(good.copyOf().also { it[0] = 'X'.code.toByte() })
        //another format version
        assertRejected(good.copyOf().also { it[4] = (it[4] + 1).toByte() })
        assertRejected(ByteArray(4096) { it.toByte() })
    }

    @Test
    fun badContentWithAGoodChecksumBlocksNothingAndDoesNotCrash() {
        val file = File(temp.root, "engine.bin")
        TestPsl.compile(*lines).writeTo(file)
        //as a buggy version could write it: offsets out of the pool, then a correct CRC
        val content = EngineFile.read(file.readBytes())
        val sections = HashMap(content.sections)
        val flagsCount = (sections[EngineFile.FLAGS] as IntBuffer).capacity()
        sections[EngineFile.PATTERN_META] = IntBuffer.wrap(
            IntArray(flagsCount) { FilterEngine.packPatternMeta(0x7F_FFFF, 100, hasDomains = false) }
        )
        EngineFile.write(file, content.fingerprint, content.createdAt, sections)
        val engine = FilterEngine.load(file, psl)
        assertEquals(MatchResult.NONE, engine.check("https://x.com/top-advert-1.gif"))
        assertTrue(engine.errors > 0)
    }

    @Test
    fun loadedEngineUsesMappedBuffersAndCanBeWrittenAgain() {
        val compiled = TestPsl.compile(*lines, "example.com##.banner", "##.ad-box")
        assertEquals(0L, compiled.mappedBytes)
        assertEquals(compiled.memoryBytes, compiled.heapBufferBytes)

        val file = File(temp.root, "engine.bin")
        compiled.writeTo(file)
        val loaded = FilterEngine.load(file, psl)
        assertTrue(loaded.mappedBytes > 0L)
        assertEquals(loaded.memoryBytes, loaded.mappedBytes + loaded.heapBufferBytes)
        assertEquals(32L, loaded.heapBufferBytes) // 4 IndexTable (noTokenBucket, filterCount) pairs

        val fromBytes = FilterEngine.read(file.readBytes(), psl)
        assertEquals(0L, fromBytes.mappedBytes)
        assertEquals(fromBytes.memoryBytes, fromBytes.heapBufferBytes)
        assertEquals(results(loaded), results(fromBytes))

        val rewritten = File(temp.root, "rewritten.bin")
        loaded.writeTo(rewritten)
        val reloaded = FilterEngine.load(rewritten, psl)
        assertEquals(results(loaded), results(reloaded))
        assertEquals(
            loaded.hidingStyles("https://example.com/", "example.com").css,
            reloaded.hidingStyles("https://example.com/", "example.com").css,
        )
    }

    @Test
    fun concurrentReadsOnMappedEngineShareNoPosition() {
        val file = File(temp.root, "engine.bin")
        TestPsl.compile(*lines, "example.com##.banner", "##.ad-box", "##[data-ad]").writeTo(file)
        val engine = FilterEngine.load(file, psl)
        val expected = results(engine)
        val expectedHiding = engine.hidingStyles("https://example.com/", "example.com").css
        val expectedGeneric = engine.genericHidingStyles("https://site.com/", "site.com", listOf("ad-box"), emptyList())
        val start = CountDownLatch(1)
        val failures = AtomicReference<Throwable?>(null)
        val threads = (1..8).map {
            thread {
                start.await()
                try {
                    repeat(200) {
                        assertEquals(expected, results(engine))
                        assertEquals(expectedHiding, engine.hidingStyles("https://example.com/", "example.com").css)
                        assertEquals(
                            expectedGeneric,
                            engine.genericHidingStyles("https://site.com/", "site.com", listOf("ad-box"), emptyList()),
                        )
                    }
                } catch (e: Throwable) {
                    failures.compareAndSet(null, e)
                }
            }
        }
        start.countDown()
        threads.forEach { it.join() }
        failures.get()?.let { throw it }
    }

    private fun assertRejected(bytes: ByteArray) {
        try {
            FilterEngine.read(bytes, psl)
            fail("loaded a bad file of ${bytes.size} bytes")
        } catch (e: AdblockFormatException) {
            //expected
        }
        val file = temp.newFile()
        file.writeBytes(bytes)
        try {
            FilterEngine.load(file, psl)
            fail("streaming load accepted a bad file of ${bytes.size} bytes")
        } catch (e: AdblockFormatException) {
            //expected
        }
    }

    @Test
    fun indexTableHandlesSixteenBitTagCollisionsAndZeroTags() {
        val h1 = 0x0001_0001 // tag 0, bucket 1 mod 4
        val h2 = 0x0005_0005 // tag 0, bucket 1 mod 4
        val h3 = 0x0009_0009 // tag 0, bucket 1 mod 4
        val missingSameTag = 0x000D_000D // tag 0, bucket 1 mod 4
        assertEquals(0.toShort(), IndexTable.tagOf(h1))
        assertEquals(IndexTable.tagOf(h1), IndexTable.tagOf(h2))
        assertEquals(IndexTable.tagOf(h1), IndexTable.tagOf(h3))

        val keyed = mapOf(
            h1 to IntList(2).apply { add(10) },
            h2 to IntList(2).apply { add(20) },
            h3 to IntList(2).apply { add(30) },
        )
        val table = IndexTable.build(keyed, keyed, IntArray(0))
        // 3 + 3/5 + 1 = 4 slots (1 empty guaranteed)
        assertEquals(4, table.hostSlots.capacity())
        assertEquals(4, table.tokenSlots.capacity())

        val seen = ArrayList<Int>()
        val found = table.forEachTokenSlot(h3) { slot ->
            val id = -slot - 1
            seen += id
            id == 30
        }
        assertTrue(found)
        assertEquals(listOf(10, 20, 30), seen)

        val seenAll = ArrayList<Int>()
        assertFalse(table.forEachHostSlot(missingSameTag) { slot ->
            seenAll += -slot - 1
            false
        })
        assertEquals(listOf(10, 20, 30), seenAll)

        // End-to-end FilterEngine check with two real tokens sharing the same 16-bit tag and bucket (size 3)
        val byTagAndBucket = HashMap<Int, String>()
        var first = ""
        var second = ""
        var n = 0
        while (first.isEmpty()) {
            val tok = "tk$n"
            val h = Hashing.token(tok, 0, tok.length)
            val key = ((IndexTable.tagOf(h).toInt() and 0xFFFF) shl 2) or ((h and Int.MAX_VALUE) % 3)
            val prev = byTagAndBucket.putIfAbsent(key, tok)
            if (prev != null && h != Hashing.token(prev, 0, prev.length)) {
                first = prev
                second = tok
            }
            n++
        }
        val file = File(temp.root, "tag-collision.bin")
        TestPsl.compile("-$first-", "-$second-\$image").writeTo(file)
        val loaded = FilterEngine.load(file, psl)
        assertEquals(0, loaded.regexCount)
        assertEquals(0, loaded.unkeyedFilterCounts.sum())
        assertEquals(MatchResult.BLOCK, loaded.check("https://x.com/-$first-/", types = ResourceType.SCRIPT))
        assertEquals(MatchResult.NONE, loaded.check("https://x.com/-$second-/", types = ResourceType.SCRIPT))
        assertEquals(MatchResult.BLOCK, loaded.check("https://x.com/-$second-/", types = ResourceType.IMAGE))
    }

    @Test
    fun patternMetaAndLongPatternOverflowRoundTripThroughFile() {
        assertFalse(FilterEngine.isLongPattern(0x7F_FFFF, 254))
        assertTrue(FilterEngine.isLongPattern(0x80_0000, 1))
        assertTrue(FilterEngine.isLongPattern(0, 255))

        val inlineMeta = FilterEngine.packPatternMeta(0x7F_FFFF, 254, hasDomains = true)
        assertTrue((inlineMeta and FilterEngine.PATTERN_HAS_DOMAINS) != 0)
        assertEquals(254, (inlineMeta ushr FilterEngine.PATTERN_LENGTH_SHIFT) and FilterEngine.PATTERN_LENGTH_MASK)
        assertEquals(0x7F_FFFF, inlineMeta and FilterEngine.PATTERN_OFFSET_MASK)

        val overflowMeta = FilterEngine.packPatternMeta(123, 255, hasDomains = true)
        assertTrue((overflowMeta and FilterEngine.PATTERN_HAS_DOMAINS) != 0)
        assertEquals(FilterEngine.LONG_PATTERN_LENGTH,
            (overflowMeta ushr FilterEngine.PATTERN_LENGTH_SHIFT) and FilterEngine.PATTERN_LENGTH_MASK)
        assertEquals(0, overflowMeta and FilterEngine.PATTERN_OFFSET_MASK)

        val exact254 = "/" + "a".repeat(253)
        val long255 = "/" + "b".repeat(254)
        val longWithDomain = "/" + "c".repeat(300) + "\$domain=example.com|~sub.example.com"
        val longRegex = "/" + "d".repeat(260) + "\\d+/"
        val compiled = TestPsl.compile(exact254, long255, longWithDomain, longRegex)
        val file = File(temp.root, "long-patterns.bin")
        compiled.writeTo(file)
        val loaded = FilterEngine.load(file, psl)
        val content = EngineFile.read(file.readBytes())
        assertEquals(3, (content.sections[EngineFile.LONG_PATTERN_IDS] as IntBuffer).capacity())
        assertEquals(1, (content.sections[EngineFile.DOMAIN_REF_IDS] as IntBuffer).capacity())
        assertEquals(1, (content.sections[EngineFile.DOMAIN_REF_VALUES] as IntBuffer).capacity())

        for (engine in listOf(compiled, loaded)) {
            assertEquals(MatchResult.BLOCK, engine.check("https://x.com$exact254"))
            assertEquals(MatchResult.BLOCK, engine.check("https://x.com$long255"))
            assertEquals(MatchResult.NONE, engine.check("https://x.com/" + "b".repeat(253)))
            assertEquals(MatchResult.BLOCK,
                engine.check("https://x.com/" + "c".repeat(300), page = "https://www.example.com/"))
            assertEquals(MatchResult.NONE,
                engine.check("https://x.com/" + "c".repeat(300), page = "https://sub.example.com/"))
            assertEquals(MatchResult.BLOCK, engine.check("https://x.com/" + "d".repeat(260) + "42"))
            assertEquals(MatchResult.NONE, engine.check("https://x.com/" + "d".repeat(260) + "zz"))
        }
    }

    @Test
    fun validationRejectsMismatchedSparseTables() {
        val file = File(temp.root, "engine.bin")
        TestPsl.compile(*lines, "~example.com##[data-ad]").writeTo(file)
        val content = EngineFile.read(file.readBytes())

        fun assertInvalid(mutator: (MutableMap<Int, Any>) -> Unit) {
            val sections = HashMap(content.sections)
            mutator(sections)
            val bad = File(temp.root, "bad-${System.nanoTime()}.bin")
            EngineFile.write(bad, content.fingerprint, content.createdAt, sections)
            try {
                FilterEngine.load(bad, psl)
                fail("accepted mismatched sparse table")
            } catch (e: AdblockFormatException) {
                //expected
            }
        }

        assertInvalid { it[EngineFile.DOMAIN_REF_VALUES] = IntBuffer.wrap(IntArray(0)) }
        assertInvalid { it[EngineFile.LONG_PATTERN_OFFSETS] = IntBuffer.wrap(IntArray(1)) }
        assertInvalid { it[EngineFile.cosmeticSection(14)] = IntBuffer.wrap(IntArray(0)) } // highExclusionRefs
    }

    @Test
    fun checksFromManyThreadsWhileTheEngineIsReplaced() {
        val engines = listOf(TestPsl.compile(*lines), TestPsl.compile(*lines, "||x.com^"))
        val expected = engines.map { results(it) }
        val current = AtomicReference(engines[0])
        val start = CountDownLatch(1)
        val failures = AtomicReference<Throwable?>(null)
        val running = AtomicBoolean(true)
        val threads = (1..8).map {
            thread {
                start.await()
                try {
                    while (running.get()) {
                        val engine = current.get()
                        val got = results(engine)
                        if (got != expected[engines.indexOf(engine)]) throw AssertionError("results of another engine")
                    }
                } catch (e: Throwable) {
                    failures.compareAndSet(null, e)
                }
            }
        }
        start.countDown()
        repeat(200) {
            current.set(engines[it % 2])
            Thread.sleep(1)
        }
        running.set(false)
        threads.forEach { it.join() }
        failures.get()?.let { throw it }
    }

    @Test
    fun streamedWriteHandlesMultiChunkSectionsForAllKinds() {
        val bytes = ByteArray(100_003) { (it * 31).toByte() }
        val shorts = ShortArray(40_001) { (it * 7).toShort() }
        val ints = IntArray(20_001) { it * 13 - 5000 }
        val longs = LongArray(10_001) { it.toLong() * 0x1_0001_0001L }
        val sections = mapOf(
            1 to java.nio.ByteBuffer.wrap(bytes),
            2 to java.nio.ShortBuffer.wrap(shorts),
            3 to java.nio.IntBuffer.wrap(ints),
            4 to java.nio.LongBuffer.wrap(longs),
        )
        val file = File(temp.root, "multichunk.bin")
        EngineFile.write(file, fingerprint = 42L, createdAt = 99L, sections = sections)
        val loaded = EngineFile.read(file)
        assertEquals(42L, loaded.fingerprint)
        assertEquals(99L, loaded.createdAt)
        val b = loaded.sections[1] as java.nio.ByteBuffer
        val s = loaded.sections[2] as java.nio.ShortBuffer
        val i = loaded.sections[3] as java.nio.IntBuffer
        val l = loaded.sections[4] as java.nio.LongBuffer
        assertEquals(bytes.size, b.capacity())
        assertEquals(shorts.size, s.capacity())
        assertEquals(ints.size, i.capacity())
        assertEquals(longs.size, l.capacity())
        assertEquals(bytes.last(), b.get(bytes.lastIndex))
        assertEquals(shorts.last(), s.get(shorts.lastIndex))
        assertEquals(ints.last(), i.get(ints.lastIndex))
        assertEquals(longs.last(), l.get(longs.lastIndex))

        // Writing back directly from mapped (non-array) buffers must preserve every element
        val rewritten = File(temp.root, "multichunk-rewritten.bin")
        EngineFile.write(rewritten, 42L, 99L, loaded.sections)
        assertTrue(file.readBytes().contentEquals(rewritten.readBytes()))
    }
}
