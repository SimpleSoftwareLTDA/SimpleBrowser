package com.simplesoftware.browser.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferrerPolicyTest {
    @Test
    fun sameOriginReturnsFullUrlWithoutFragmentOrUserInfo() {
        assertEquals(
            "https://example.com/watch?v=1",
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "https://user:pass@EXAMPLE.COM:443/watch?v=1#t=42",
                "https://example.com/video.mp4",
            ),
        )
        assertEquals(
            "http://example.com/page",
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "http://example.com:80/page#section",
                "http://example.com/file.bin",
            ),
        )
        assertEquals(
            "http://[::1]:8080/watch?a=1",
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "http://secret@[::1]:8080/watch?a=1#frag",
                "http://[::1]:8080/v.mp4",
            ),
        )
        assertEquals(
            "https://example.com/",
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "https://example.com",
                "https://example.com/v.mp4",
            ),
        )
    }

    @Test
    fun crossOriginWithoutDowngradeReturnsOriginOnly() {
        assertEquals(
            "https://example.com/",
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "https://user:pass@EXAMPLE.COM/private/path?token=secret#frag",
                "https://cdn.other.com/video.mp4",
            ),
        )
        assertEquals(
            "http://example.com/",
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "http://example.com/page?token=secret",
                "https://example.com/video.mp4",
            ),
        )
        assertEquals(
            "https://example.com:8443/",
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "https://example.com:8443/private",
                "https://example.com/video.mp4",
            ),
        )
    }

    @Test
    fun httpsToHttpDowngradeReturnsNull() {
        assertNull(
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "https://example.com/watch",
                "http://example.com/video.mp4",
            ),
        )
        assertNull(
            ReferrerPolicy.strictOriginWhenCrossOrigin(
                "https://example.com/watch",
                "http://other.com/video.mp4",
            ),
        )
    }

    @Test
    fun nonHttpAndInvalidUrlsReturnNull() {
        assertNull(ReferrerPolicy.strictOriginWhenCrossOrigin(null, "https://example.com/a"))
        assertNull(ReferrerPolicy.strictOriginWhenCrossOrigin(" ", "https://example.com/a"))
        assertNull(ReferrerPolicy.strictOriginWhenCrossOrigin("about:blank", "https://example.com/a"))
        assertNull(ReferrerPolicy.strictOriginWhenCrossOrigin("file:///tmp/a.html", "https://example.com/a"))
        assertNull(ReferrerPolicy.strictOriginWhenCrossOrigin("javascript:alert(1)", "https://example.com/a"))
        assertNull(ReferrerPolicy.strictOriginWhenCrossOrigin("https://example.com/a", "file:///tmp/b"))
        assertNull(ReferrerPolicy.strictOriginWhenCrossOrigin("https://example.com/a", "blob:https://example.com/1"))
        assertNull(ReferrerPolicy.originOf("blob:https://example.com/1"))
        assertNull(ReferrerPolicy.originOf("data:text/plain,hi"))
        assertNull(ReferrerPolicy.originOf("https://example.com:0/a"))
        assertNull(ReferrerPolicy.stripFragmentAndUserInfo("ftp://example.com/file"))
    }

    @Test
    fun originAndStripHelpersNormalizeAndRemoveSecrets() {
        assertEquals("https://example.com/", ReferrerPolicy.originOf("HTTPS://user:pw@Example.COM:443/p?q=1#f"))
        assertEquals("http://example.com:8080/", ReferrerPolicy.originOf("http://example.com:8080/p"))
        assertEquals(
            "https://example.com/path/file.zip?x=1",
            ReferrerPolicy.stripFragmentAndUserInfo("HTTPS://user:pass@Example.COM:443/path/file.zip?x=1#secret"),
        )
        assertEquals(
            "http://example.com",
            ReferrerPolicy.stripFragmentAndUserInfo("http://example.com#frag"),
        )
    }

    @Test
    fun isSameHostComparesLowercasedHttpHostsStrictly() {
        assertTrue(ReferrerPolicy.isSameHost("https://Example.COM/a", "http://example.com:8080/b"))
        assertTrue(ReferrerPolicy.isSameHost("http://[::1]:8080/a", "http://[::1]/b"))
        assertFalse(ReferrerPolicy.isSameHost("https://cdn.example.com/a", "https://example.com/b"))
        assertFalse(ReferrerPolicy.isSameHost("https://a.co.uk/a", "https://b.co.uk/b"))
        assertFalse(ReferrerPolicy.isSameHost("file:///a", "file:///a"))
        assertFalse(ReferrerPolicy.isSameHost(null, "https://example.com/a"))
    }
}
