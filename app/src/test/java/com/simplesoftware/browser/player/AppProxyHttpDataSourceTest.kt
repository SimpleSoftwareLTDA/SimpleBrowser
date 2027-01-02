package com.simplesoftware.browser.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.simplesoftware.browser.net.AppProxy
import com.simplesoftware.browser.net.ProxySettings
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(markerClass = [UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
class AppProxyHttpDataSourceTest {
    private lateinit var server: HttpServer
    private val port get() = server.address.port
    private val payload = ByteArray(64) { it.toByte() }
    private val requests = ConcurrentHashMap<String, Map<String, String>>()
    private val cookieLookups = ConcurrentHashMap.newKeySet<String>()

    @Before
    fun setUp() {
        AppProxy.settings = null
        requests.clear()
        cookieLookups.clear()
        server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/") { ex ->
            val host = ex.requestHeaders.getFirst("Host").substringBefore(':')
            val path = ex.requestURI.path
            val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString("; ") }
            requests["$host$path"] = headers
            when (path) {
                "/redirect-cross" -> {
                    ex.responseHeaders.add("Location", "http://localhost:$port/target.mp4")
                    ex.sendResponseHeaders(302, -1)
                    ex.close()
                }
                "/redirect-file" -> {
                    ex.responseHeaders.add("Location", "file:///etc/passwd")
                    ex.sendResponseHeaders(302, -1)
                    ex.close()
                }
                "/redirect-loop" -> {
                    ex.responseHeaders.add("Location", "http://127.0.0.1:$port/redirect-loop")
                    ex.sendResponseHeaders(302, -1)
                    ex.close()
                }
                else -> {
                    val range = ex.requestHeaders.getFirst("Range")
                    if (range != null && range.startsWith("bytes=")) {
                        val parts = range.removePrefix("bytes=").split('-')
                        val start = parts[0].toInt()
                        val end = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: (payload.size - 1)
                        val slice = payload.copyOfRange(start, end + 1)
                        ex.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
                        ex.sendResponseHeaders(206, slice.size.toLong())
                        ex.responseBody.use { it.write(slice) }
                    } else {
                        ex.responseHeaders.add("X-Test", "ok")
                        ex.sendResponseHeaders(200, payload.size.toLong())
                        ex.responseBody.use { it.write(payload) }
                    }
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        AppProxy.settings = null
        server.stop(0)
    }

    private fun readAll(source: HttpDataSource): ByteArray {
        val out = ArrayList<Byte>()
        val buf = ByteArray(16)
        while (true) {
            val n = source.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            for (i in 0 until n) out.add(buf[i])
        }
        return out.toByteArray()
    }

    @Test
    fun sameHostGetsFullRefererCookiesUserAgentAndStripsManagedDefaultHeaders() {
        var transferred = 0L
        var ended = false
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                transferred += bytesTransferred
            }
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                ended = true
            }
        }
        val source = AppProxyHttpDataSource.Factory()
            .setUserAgent("PlayerUA/1.0")
            .setRefererSource("http://127.0.0.1:$port/watch?v=1#frag")
            .setDefaultRequestProperties(mapOf("Cookie" to "evil=1", "Referer" to "https://evil.example/", "X-Custom" to "yes"))
            .setCookiesOf { url -> cookieLookups.add(url); "sid=REAL" }
            .setAllowCookies(true)
            .setTransferListener(listener)
            .createDataSource()
        source.setRequestProperty("cookie", "evil=2")
        source.setRequestProperty("referer", "https://evil2.example/")

        val spec = DataSpec.Builder()
            .setUri(Uri.parse("http://127.0.0.1:$port/video.mp4"))
            .setHttpRequestHeaders(mapOf("COOKIE" to "evil=3", "REFERER" to "https://evil3.example/"))
            .build()
        try {
            assertEquals(payload.size.toLong(), source.open(spec))
            assertEquals(200, source.responseCode)
            assertEquals("ok", source.responseHeaders["X-test"]?.firstOrNull() ?: source.responseHeaders["X-Test"]?.firstOrNull())
            assertFalse((source.responseHeaders as Map<*, *>).containsKey(null))
            assertArrayEquals(payload, readAll(source))
        } finally {
            source.close()
        }
        assertEquals(payload.size.toLong(), transferred)
        assertTrue(ended)

        val headers = requests["127.0.0.1/video.mp4"]!!
        assertEquals("PlayerUA/1.0", headers["user-agent"])
        assertEquals("http://127.0.0.1:$port/watch?v=1", headers["referer"])
        assertEquals("sid=REAL", headers["cookie"])
        assertEquals("yes", headers["x-custom"])
    }

    @Test
    fun crossOriginRedirectSendsOriginOnlyRefererAndNoCookies() {
        val source = AppProxyHttpDataSource.Factory()
            .setRefererSource("http://127.0.0.1:$port/watch?secret=1#frag")
            .setCookiesOf { url -> cookieLookups.add(url); "sid=SECRET" }
            .setAllowCookies(true)
            .createDataSource()
        try {
            source.open(DataSpec(Uri.parse("http://127.0.0.1:$port/redirect-cross")))
            assertArrayEquals(payload, readAll(source))
            assertEquals("http://localhost:$port/target.mp4", source.uri.toString())
        } finally {
            source.close()
        }

        val hop1 = requests["127.0.0.1/redirect-cross"]!!
        assertEquals("http://127.0.0.1:$port/watch?secret=1", hop1["referer"])
        assertEquals("sid=SECRET", hop1["cookie"])

        val hop2 = requests["localhost/target.mp4"]!!
        assertEquals("http://127.0.0.1:$port/", hop2["referer"])
        assertNull(hop2["cookie"])
        assertTrue(cookieLookups.none { it.contains("localhost") })
    }

    @Test
    fun httpsRefererToHttpVideoSuppressesRefererAndCookies() {
        val source = AppProxyHttpDataSource.Factory()
            .setRefererSource("https://127.0.0.1:$port/watch")
            .setCookiesOf { url -> cookieLookups.add(url); "sid=SECRET" }
            .setAllowCookies(true)
            .createDataSource()
        try {
            source.open(DataSpec(Uri.parse("http://127.0.0.1:$port/video.mp4")))
            readAll(source)
        } finally {
            source.close()
        }

        val headers = requests["127.0.0.1/video.mp4"]!!
        assertNull(headers["referer"])
        assertNull(headers["cookie"])
        assertTrue(cookieLookups.isEmpty())
    }

    @Test
    fun rangePositionAndLengthAreHonored() {
        val source = AppProxyHttpDataSource.Factory().createDataSource()
        val spec = DataSpec.Builder()
            .setUri(Uri.parse("http://127.0.0.1:$port/video.mp4"))
            .setPosition(10)
            .setLength(12)
            .build()
        try {
            assertEquals(12L, source.open(spec))
            assertArrayEquals(payload.copyOfRange(10, 22), readAll(source))
        } finally {
            source.close()
        }
        assertEquals("bytes=10-21", requests["127.0.0.1/video.mp4"]!!["range"])
    }

    @Test
    fun nonHttpRedirectAndRedirectLimitAreRejected() {
        val source = AppProxyHttpDataSource.Factory().createDataSource()
        try {
            source.open(DataSpec(Uri.parse("http://127.0.0.1:$port/redirect-file")))
            fail("Expected non-http redirect to fail")
        } catch (e: HttpDataSource.HttpDataSourceException) {
            assertNotNull(e.cause)
        } finally {
            source.close()
        }

        try {
            source.open(DataSpec(Uri.parse("http://127.0.0.1:$port/redirect-loop")))
            fail("Expected redirect loop to fail")
        } catch (e: HttpDataSource.HttpDataSourceException) {
            assertTrue(e.cause?.message?.contains("redirects") == true)
        } finally {
            source.close()
        }
    }

    @Test
    fun unreachableProxyFailsInsteadOfFallingBackToDirectConnection() {
        val unusedPort = ServerSocket(0).use { it.localPort }
        AppProxy.settings = ProxySettings(ProxySettings.Type.HTTP, "203.0.113.1", unusedPort)
        val source = AppProxyHttpDataSource.Factory()
            .setConnectTimeoutMs(500)
            .setReadTimeoutMs(500)
            .createDataSource()
        try {
            // Use a non-bypassed hostname (AppProxy bypasses 127.0.0.1/localhost).
            source.open(DataSpec(Uri.parse("http://example.invalid/video.mp4")))
            fail("Expected connection through unreachable proxy to fail")
        } catch (e: HttpDataSource.HttpDataSourceException) {
            assertNotNull(e)
        } finally {
            source.close()
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun httpsToHttpRedirectDowngradeDropsCookiesAndRefererOnAllSubsequentHops() {
        val recorded = ArrayList<Pair<String, Map<String, String>>>()
        val hops = mapOf(
            "https://site.example/start" to (302 to "http://site.example/mid"),
            "http://site.example/mid" to (302 to "https://site.example/end"),
            "https://site.example/end" to (200 to null),
        )
        val source = AppProxyHttpDataSource(
            refererSource = "https://site.example/watch?x=1#frag",
            cookiesOf = { "session=SECRET" },
            allowCookies = true,
            opener = { url -> FakeHttpConnection(url, hops, recorded) },
        )
        try {
            source.open(DataSpec(Uri.parse("https://site.example/start")))
            assertArrayEquals("ok".toByteArray(), readAll(source))
        } finally {
            source.close()
        }
        assertEquals(3, recorded.size)
        assertEquals("https://site.example/watch?x=1", recorded[0].second["referer"])
        assertEquals("session=SECRET", recorded[0].second["cookie"])
        assertNull(recorded[1].second["referer"])
        assertNull(recorded[1].second["cookie"])
        // Even after redirecting back to HTTPS, downgrade stays sticky for cookies and Referer.
        assertNull(recorded[2].second["referer"])
        assertNull(recorded[2].second["cookie"])
    }

    @Test
    fun allowCookiesFalseNeverQueriesCookieCallback() {
        val calls = AtomicInteger()
        val recorded = ArrayList<Pair<String, Map<String, String>>>()
        val source = AppProxyHttpDataSource(
            refererSource = "https://site.example/watch",
            cookiesOf = { calls.incrementAndGet(); "session=SECRET" },
            allowCookies = false,
            opener = { url -> FakeHttpConnection(url, mapOf("https://site.example/v.mp4" to (200 to null)), recorded) },
        )
        try {
            source.open(DataSpec(Uri.parse("https://site.example/v.mp4")))
            readAll(source)
        } finally {
            source.close()
        }
        assertEquals(0, calls.get())
        assertNull(recorded.single().second["cookie"])
    }

    private class FakeHttpConnection(
        url: URL,
        private val hops: Map<String, Pair<Int, String?>>,
        private val recorded: MutableList<Pair<String, Map<String, String>>>,
    ) : HttpURLConnection(url) {
        private val reqHeaders = LinkedHashMap<String, String>()
        private var code = 200
        private var location: String? = null

        override fun setRequestProperty(key: String, value: String?) {
            if (value != null) reqHeaders[key.lowercase()] = value
        }

        override fun connect() {
            recorded.add(url.toString() to reqHeaders.toMap())
            val spec = hops.getValue(url.toString())
            code = spec.first
            location = spec.second
        }

        override fun getResponseCode(): Int = code
        override fun getResponseMessage(): String = "OK"
        override fun getHeaderField(name: String?): String? = when (name?.lowercase()) {
            "location" -> location
            "content-length" -> if (code == 200) "2" else null
            else -> null
        }

        override fun getHeaderFields(): Map<String?, List<String>> = buildMap {
            put(null, listOf("HTTP/1.1 $code OK"))
            location?.let { put("Location", listOf(it)) }
            if (code == 200) put("Content-Length", listOf("2"))
        }

        override fun getInputStream(): InputStream = ByteArrayInputStream("ok".toByteArray())
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
    }
}
