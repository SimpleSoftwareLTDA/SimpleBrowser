package com.simplesoftware.browser.adblock

import com.simplesoftware.browser.adblock.ResourceType.DOCUMENT
import com.simplesoftware.browser.adblock.ResourceType.FONT
import com.simplesoftware.browser.adblock.ResourceType.IMAGE
import com.simplesoftware.browser.adblock.ResourceType.MEDIA
import com.simplesoftware.browser.adblock.ResourceType.OTHER
import com.simplesoftware.browser.adblock.ResourceType.PING
import com.simplesoftware.browser.adblock.ResourceType.SCRIPT
import com.simplesoftware.browser.adblock.ResourceType.STYLESHEET
import com.simplesoftware.browser.adblock.ResourceType.SUBDOCUMENT
import com.simplesoftware.browser.adblock.ResourceType.XHR
import com.simplesoftware.browser.adblock.ResourceType.guessFromAccept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceTypeTest {
    @Test
    fun acceptHeadersOfChromium() {
        assertEquals(IMAGE, guessFromAccept("image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8", "https://x/a", false))
        assertEquals(STYLESHEET, guessFromAccept("text/css,*/*;q=0.1", "https://x/a", false))
        assertEquals(SUBDOCUMENT, guessFromAccept("text/html,application/xhtml+xml,application/xml;q=0.9", "https://x/a", false))
        assertEquals(DOCUMENT, guessFromAccept("text/html", "https://x/", true))
    }

    @Test
    fun anyTypeIsNarrowedByTheExtension() {
        assertEquals(SCRIPT, guessFromAccept("*/*", "https://x/a/b.js?v=1", false))
        assertEquals(FONT, guessFromAccept("*/*", "https://x/f.woff2", false))
        assertEquals(MEDIA, guessFromAccept(null, "https://x/v/master.m3u8#t", false))
        assertEquals(IMAGE, guessFromAccept("*/*", "https://x/p.PNG", false))
    }

    @Test
    fun anyTypeWithoutExtensionIsNeverAPing() {
        val types = guessFromAccept("*/*", "https://x/collect?id=1", false)
        assertEquals(SCRIPT or XHR or OTHER, types)
        assertFalse(types and PING != 0)
        //a dot in the host is not an extension
        assertEquals(SCRIPT or XHR or OTHER, guessFromAccept("*/*", "https://cdn.example.com", false))
    }

    @Test
    fun webExtensionTypes() {
        assertEquals(DOCUMENT, ResourceType.fromWebExtension("main_frame"))
        assertEquals(SUBDOCUMENT, ResourceType.fromWebExtension("sub_frame"))
        assertEquals(PING, ResourceType.fromWebExtension("beacon"))
        assertEquals(OTHER, ResourceType.fromWebExtension("speculative"))
    }

    @Test
    fun enginesKnowWhetherFiltersBlockPages() {
        assertTrue(TestPsl.compile("||bad.example^\$document").blocksPages)
        assertFalse(TestPsl.compile("||ads.example.net^", "@@||site.com^\$document").blocksPages)
    }

    @Test
    fun acceptHeadersAreCaseInsensitiveAndFragmentAfterQueryIsIgnored() {
        assertEquals(IMAGE, guessFromAccept("IMAGE/WEBP,*/*;q=0.8", "https://x/a", false))
        assertEquals(SUBDOCUMENT, guessFromAccept("Text/HTML,Application/XHTML+XML", "https://x/a", false))
        assertEquals(FONT, guessFromAccept("*/*", "https://x/f.WOFF2", false))
        assertEquals(MEDIA, guessFromAccept("*/*", "https://x/s.TS", false))
        assertEquals(SCRIPT, guessFromAccept("*/*", "https://x/m.MJS", false))
        // A '#' inside or after the query must not truncate the path extension lookup
        assertEquals(IMAGE, guessFromAccept("*/*", "https://x/img.png?q=1#foo.js", false))
        assertEquals(SCRIPT or XHR or OTHER, guessFromAccept("*/*", "https://x/page?ref=a.js#frag.css", false))
    }
}
