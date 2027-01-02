package com.simplesoftware.browser.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.Reader

class FaviconExtractorSecurityTest {

    @Test
    fun boundedReaderAllowsExactLimitAndAbortsOnOverflow() {
        val exact = "x".repeat(FaviconExtractor.MAX_MANIFEST_CHARS)
        FaviconExtractor.BoundedReader(exact.reader(), FaviconExtractor.MAX_MANIFEST_CHARS).use { reader ->
            val text = reader.readText()
            assertEquals(FaviconExtractor.MAX_MANIFEST_CHARS, text.length)
        }

        // Simulate an endless JSON string stream (e.g. gzipped manifest bomb)
        val endlessJson = object : Reader() {
            private val prefix = "{\"name\":\""
            private var pos = 0L

            override fun read(cbuf: CharArray, off: Int, len: Int): Int {
                for (i in 0 until len) {
                    cbuf[off + i] = if (pos < prefix.length) prefix[pos.toInt()] else 'a'
                    pos++
                }
                return len
            }

            override fun close() {}
        }

        var overflowed = false
        try {
            FaviconExtractor.BoundedReader(endlessJson, FaviconExtractor.MAX_MANIFEST_CHARS).use { reader ->
                val buf = CharArray(8 * 1024)
                while (reader.read(buf) >= 0) {
                    // Drain until limit throws.
                }
            }
        } catch (_: IOException) {
            overflowed = true
        }
        assertTrue("Expected BoundedReader to throw IOException on manifest overflow", overflowed)
    }

    @Test
    fun scanHeadLinksHandlesCommentsClosingTagsAndAttributes() {
        val html = """
            <html><head>
            <!-- <link rel="icon" href="/commented.png"> -->
            <!-- </head> <body> -->
            <bodyclass>
            <link rel="icon" href="/double.png" sizes="32x32" type="image/png" title="a>b">
            <link rel='shortcut icon' href='/single.ico' sizes='16x16'/>
            <LINK REL=apple-touch-icon HREF=/unquoted.png?a=1&amp;b=2>
            </head>
            <body>
            <link rel="icon" href="/in-body.png">
            </body></html>
        """.trimIndent()

        val found = ArrayList<List<String?>>()
        FaviconExtractor.scanHeadLinks(html) { rel, href, sizes, type ->
            found += listOf(rel, href, sizes, type)
        }

        assertEquals(
            listOf(
                listOf("icon", "/double.png", "32x32", "image/png"),
                listOf("shortcut icon", "/single.ico", "16x16", null),
                listOf("apple-touch-icon", "/unquoted.png?a=1&b=2", null, null),
            ),
            found,
        )
    }

    @Test
    fun scanHeadLinksCapsTagLengthAndAvoidsRegexReDoS() {
        val longAttrName = "a".repeat(64 * 1024)
        val maliciousClosed = "<link $longAttrName><link rel=\"icon\" href=\"/after.png\">"
        val startClosed = System.nanoTime()
        val foundClosed = ArrayList<String?>()
        FaviconExtractor.scanHeadLinks(maliciousClosed) { _, href, _, _ -> foundClosed += href }
        val elapsedClosedMs = (System.nanoTime() - startClosed) / 1_000_000L

        assertTrue("Expected linear scan (< 1000 ms), took ${elapsedClosedMs} ms", elapsedClosedMs < 1_000L)
        assertEquals(listOf("/after.png"), foundClosed)

        val maliciousUnclosed = "<link $longAttrName"
        val startUnclosed = System.nanoTime()
        val foundUnclosed = ArrayList<String?>()
        FaviconExtractor.scanHeadLinks(maliciousUnclosed) { _, href, _, _ -> foundUnclosed += href }
        val elapsedUnclosedMs = (System.nanoTime() - startUnclosed) / 1_000_000L

        assertTrue("Expected linear scan (< 1000 ms), took ${elapsedUnclosedMs} ms", elapsedUnclosedMs < 1_000L)
        assertTrue(foundUnclosed.isEmpty())

        // Oversized tag just above MAX_TAG_CHARS is discarded, while a following valid link is preserved
        val overCap = "<link rel=\"icon\" href=\"/ok.png\" data-pad=\"" + "p".repeat(FaviconExtractor.MAX_TAG_CHARS) + "\">" +
            "<link rel=\"icon\" href=\"/next.png\">"
        val foundOverCap = ArrayList<String?>()
        FaviconExtractor.scanHeadLinks(overCap) { _, href, _, _ -> foundOverCap += href }
        assertEquals(listOf("/next.png"), foundOverCap)
    }
}
