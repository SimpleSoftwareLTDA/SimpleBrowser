package com.simplesoftware.browser.service.downloads

import com.simplesoftware.browser.model.Download
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.net.URL

@RunWith(RobolectricTestRunner::class)
class HttpDownloadsTest {
    private val file = ByteArray(1000) { (it % 251).toByte() }
    private lateinit var server: HttpServer
    private var etag: String? = "\"v1\""
    private var lastModified: String? = null
    private var ranges = true
    /** The server answers ranges even when If-Range names another version */
    private var ignoresIfRange = false
    /** The headers of the last request to the file */
    private val requests = ArrayList<Map<String, String?>>()

    private val base get() = "http://127.0.0.1:${server.address.port}"

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file.bin") { serveFile(it) }
        server.createContext("/moved") { exchange ->
            requests += mapOf("Cookie" to exchange.requestHeaders.getFirst("Cookie"))
            exchange.responseHeaders.add("Location", "http://localhost:${server.address.port}/file.bin")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.start()
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    private fun serveFile(exchange: HttpExchange) {
        val headers = exchange.requestHeaders
        requests += mapOf("Range" to headers.getFirst("Range"), "If-Range" to headers.getFirst("If-Range"),
            "Cookie" to headers.getFirst("Cookie"), "Accept-Encoding" to headers.getFirst("Accept-Encoding"))
        exchange.responseHeaders.add("Content-Type", "application/octet-stream")
        etag?.let { exchange.responseHeaders.add("ETag", it) }
        lastModified?.let { exchange.responseHeaders.add("Last-Modified", it) }
        if (ranges) exchange.responseHeaders.add("Accept-Ranges", "bytes")
        val range = headers.getFirst("Range")
        val ifRange = headers.getFirst("If-Range")
        val unchanged = ifRange == null || ifRange == etag || ifRange == lastModified
        if (ranges && range != null && (ignoresIfRange || unchanged)) {
            val start = range.removePrefix("bytes=").substringBefore('-').toInt()
            if (start >= file.size) {
                exchange.responseHeaders.add("Content-Range", "bytes */${file.size}")
                exchange.sendResponseHeaders(416, -1)
                exchange.close()
                return
            }
            exchange.responseHeaders.add("Content-Range", "bytes $start-${file.size - 1}/${file.size}")
            exchange.sendResponseHeaders(206, (file.size - start).toLong())
            exchange.responseBody.use { it.write(file, start, file.size - start) }
            return
        }
        exchange.sendResponseHeaders(200, file.size.toLong())
        exchange.responseBody.use { it.write(file) }
    }

    private fun download(path: String = "/file.bin") = Download().apply {
        url = base + path
        cookies = "sid=1"
    }

    @Test
    fun rangeDecisions() {
        assertEquals(RangeDecision.APPEND, decideRange(206, 100, 100, 1000))
        assertEquals(RangeDecision.RESTART, decideRange(206, 100, 0, 1000))
        assertEquals(RangeDecision.RESTART, decideRange(200, 100, null, 1000))
        assertEquals(RangeDecision.COMPLETE, decideRange(416, 1000, null, 1000))
        assertEquals(RangeDecision.RESTART, decideRange(416, 500, null, 1000))
        assertEquals(RangeDecision.RESTART, decideRange(416, 500, null, 0))
        assertEquals(RangeDecision.FAIL, decideRange(403, 100, null, 1000))
        assertEquals(100L, contentRangeStart("bytes 100-999/1000"))
        assertEquals(1000L, contentRangeSize("bytes 100-999/1000"))
        assertNull(contentRangeSize("bytes 100-999/*"))
        assertNull(contentRangeStart(null))
    }

    @Test
    fun theWholeFileTellsWhetherItCanBeResumed() {
        val download = download()
        val response = HttpDownloads.open(download, 0)
        assertArrayEquals(file, response.input.use { it.readBytes() })
        assertEquals(0L, response.start)
        assertEquals(1000L, download.size)
        assertEquals("\"v1\"", download.etag)
        assertTrue(download.resumable)
        assertEquals("identity", requests.last()["Accept-Encoding"])
        assertNull(requests.last()["Range"])

        ranges = false
        val other = download()
        HttpDownloads.open(other, 0).input.close()
        assertFalse(other.resumable)
    }

    @Test
    fun theRestOfTheFileIsAppended() {
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        val response = HttpDownloads.open(download, 600)
        assertEquals(600L, response.start)
        assertArrayEquals(file.copyOfRange(600, 1000), response.input.use { it.readBytes() })
        assertEquals("bytes=600-", requests.last()["Range"])
        assertEquals("\"v1\"", requests.last()["If-Range"])
        assertEquals(1000L, download.size)
    }

    @Test
    fun aChangedFileOrAServerWithoutRangesStartsAgain() {
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        etag = "\"v2\""
        val response = HttpDownloads.open(download, 600)
        assertEquals(0L, response.start)
        assertArrayEquals(file, response.input.use { it.readBytes() })
        assertEquals("\"v2\"", download.etag)

        ranges = false
        val again = HttpDownloads.open(download, 600)
        assertEquals(0L, again.start)
        again.input.close()
    }

    @Test
    fun validatorsForIfRange() {
        assertEquals("\"v1\"", ifRangeValidator("\"v1\"", "Mon, 01 Jan 2024 00:00:00 GMT"))
        assertEquals("Mon, 01 Jan 2024 00:00:00 GMT", ifRangeValidator("W/\"v1\"", "Mon, 01 Jan 2024 00:00:00 GMT"))
        assertEquals("Mon, 01 Jan 2024 00:00:00 GMT", ifRangeValidator(null, "Mon, 01 Jan 2024 00:00:00 GMT"))
        assertNull(ifRangeValidator("W/\"v1\"", null))
        assertNull(ifRangeValidator(null, null))
        assertNull(ifRangeValidator("", " "))
    }

    @Test
    fun withoutAValidatorTheFileStartsAgain() {
        etag = null
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        assertNull(download.etag)
        assertNull(download.lastModified)
        val response = HttpDownloads.open(download, 600)
        assertEquals(0L, response.start)
        assertArrayEquals(file, response.input.use { it.readBytes() })
        assertNull(requests.last()["Range"])
        assertNull(requests.last()["If-Range"])
    }

    @Test
    fun withOnlyAWeakETagTheFileStartsAgain() {
        etag = "W/\"v1\""
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        assertEquals("W/\"v1\"", download.etag)
        val response = HttpDownloads.open(download, 600)
        assertEquals(0L, response.start)
        assertArrayEquals(file, response.input.use { it.readBytes() })
        assertNull(requests.last()["Range"])
    }

    @Test
    fun lastModifiedIsTheValidatorWithoutAnETag() {
        etag = null
        lastModified = "Mon, 01 Jan 2024 00:00:00 GMT"
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        assertEquals(lastModified, download.lastModified)
        val response = HttpDownloads.open(download, 600)
        assertEquals(600L, response.start)
        assertArrayEquals(file.copyOfRange(600, 1000), response.input.use { it.readBytes() })
        assertEquals("bytes=600-", requests.last()["Range"])
        assertEquals(lastModified, requests.last()["If-Range"])

        lastModified = "Tue, 02 Jan 2024 00:00:00 GMT"
        val changed = HttpDownloads.open(download, 600)
        assertEquals(0L, changed.start)
        assertArrayEquals(file, changed.input.use { it.readBytes() })
    }

    @Test
    fun aServerThatIgnoresIfRangeAndAnswersAnotherVersionStartsAgain() {
        ignoresIfRange = true
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        etag = "\"v2\""
        val response = HttpDownloads.open(download, 600)
        //the server answered 206 from the offset, but with the ETag of another version
        assertEquals("bytes=600-", requests[requests.size - 2]["Range"])
        assertEquals("\"v1\"", requests[requests.size - 2]["If-Range"])
        assertEquals(0L, response.start)
        assertArrayEquals(file, response.input.use { it.readBytes() })
        assertNull(requests.last()["Range"])
        assertEquals("\"v2\"", download.etag)
    }

    @Test
    fun aRangeOfAnotherSizeStartsAgain() {
        ignoresIfRange = true
        etag = null
        lastModified = "Mon, 01 Jan 2024 00:00:00 GMT"
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        //the same Last-Modified (one second resolution), but the file grew
        val grown = file + ByteArray(500)
        server.removeContext("/file.bin")
        server.createContext("/file.bin") { exchange ->
            requests += mapOf("Range" to exchange.requestHeaders.getFirst("Range"),
                "If-Range" to exchange.requestHeaders.getFirst("If-Range"))
            exchange.responseHeaders.add("Last-Modified", lastModified)
            val range = exchange.requestHeaders.getFirst("Range")
            if (range != null) {
                val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                exchange.responseHeaders.add("Content-Range", "bytes $start-${grown.size - 1}/${grown.size}")
                exchange.sendResponseHeaders(206, (grown.size - start).toLong())
                exchange.responseBody.use { it.write(grown, start, grown.size - start) }
            } else {
                exchange.sendResponseHeaders(200, grown.size.toLong())
                exchange.responseBody.use { it.write(grown) }
            }
        }
        val response = HttpDownloads.open(download, 600)
        assertEquals(0L, response.start)
        assertArrayEquals(grown, response.input.use { it.readBytes() })
        assertEquals(1500L, download.size)
    }

    @Test
    fun aCompleteFileOfAnotherVersionIsNotComplete() {
        ignoresIfRange = true
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        //the file changed and is shorter now: the range is not satisfiable
        etag = "\"v2\""
        server.removeContext("/file.bin")
        server.createContext("/file.bin") { exchange ->
            requests += mapOf("Range" to exchange.requestHeaders.getFirst("Range"),
                "If-Range" to exchange.requestHeaders.getFirst("If-Range"))
            exchange.responseHeaders.add("ETag", etag)
            if (exchange.requestHeaders.getFirst("Range") != null) {
                exchange.responseHeaders.add("Content-Range", "bytes */500")
                exchange.sendResponseHeaders(416, -1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(200, 500)
                exchange.responseBody.use { it.write(file, 0, 500) }
            }
        }
        val response = HttpDownloads.open(download, 1000)
        assertEquals(0L, response.start)
        assertArrayEquals(file.copyOfRange(0, 500), response.input.use { it.readBytes() })
    }

    @Test
    fun aCompleteFileIsComplete() {
        val download = download()
        HttpDownloads.open(download, 0).input.close()
        val response = HttpDownloads.open(download, 1000)
        assertEquals(1000L, response.start)
        assertEquals(-1, response.input.read())
    }

    @Test
    fun redirectsAreFollowedWithoutTheCookiesOfTheSite() {
        val download = download("/moved")
        val response = HttpDownloads.open(download, 0)
        assertArrayEquals(file, response.input.use { it.readBytes() })
        //127.0.0.1 redirected to localhost: another host
        assertEquals("sid=1", requests[0]["Cookie"])
        assertNull(requests[1]["Cookie"])
    }

    @Test
    fun errorsFail() {
        try {
            HttpDownloads.open(download("/missing"), 0)
            fail()
        } catch (e: HttpException) {
            assertEquals(404, e.code)
        }
    }

    @Test
    fun refererUsesStrictOriginWhenCrossOriginAndCookiesDropAfterHttpsDowngrade() {
        val recorded = ArrayList<Pair<String, Map<String, String>>>()
        val hops = mapOf(
            "https://site.example/start" to (302 to "http://site.example/mid"),
            "http://site.example/mid" to (302 to "https://site.example/end"),
            "https://site.example/end" to (200 to null),
        )
        val download = Download().apply {
            url = "https://site.example/start"
            refererHeader = "https://site.example/page?token=1#frag"
            cookies = "sid=SECRET"
        }
        val response = HttpDownloads.openWith(download, 0, opener = { url, _ ->
            FakeHttpConnection(url, hops, recorded)
        })
        response.input.close()
        assertEquals(3, recorded.size)
        assertEquals("https://site.example/page?token=1", recorded[0].second["referer"])
        assertEquals("sid=SECRET", recorded[0].second["cookie"])
        assertNull(recorded[1].second["referer"])
        assertNull(recorded[1].second["cookie"])
        assertNull(recorded[2].second["referer"])
        assertNull(recorded[2].second["cookie"])
    }

    @Test
    fun crossOriginRedirectSendsOriginOnlyRefererAndNoCookies() {
        val recorded = ArrayList<Pair<String, Map<String, String>>>()
        val hops = mapOf(
            "https://site.example/start" to (302 to "https://cdn.other.example/file.bin"),
            "https://cdn.other.example/file.bin" to (200 to null),
        )
        val download = Download().apply {
            url = "https://site.example/start"
            refererHeader = "https://site.example/private/path#frag"
            cookies = "sid=SECRET"
        }
        HttpDownloads.openWith(download, 0, opener = { url, _ ->
            FakeHttpConnection(url, hops, recorded)
        }).input.close()
        assertEquals("https://site.example/private/path", recorded[0].second["referer"])
        assertEquals("sid=SECRET", recorded[0].second["cookie"])
        assertEquals("https://site.example/", recorded[1].second["referer"])
        assertNull(recorded[1].second["cookie"])
    }

    @Test
    fun initialHttpDownloadWithHttpsRefererDropsCookiesAndReferer() {
        val recorded = ArrayList<Pair<String, Map<String, String>>>()
        val download = Download().apply {
            url = "http://site.example/file.bin"
            refererHeader = "https://site.example/page"
            cookies = "sid=SECRET"
        }
        HttpDownloads.openWith(download, 0, opener = { url, _ ->
            FakeHttpConnection(url, mapOf("http://site.example/file.bin" to (200 to null)), recorded)
        }).input.close()
        assertNull(recorded[0].second["referer"])
        assertNull(recorded[0].second["cookie"])
    }

    @Test
    fun nonHttpRedirectIsRejected() {
        val recorded = ArrayList<Pair<String, Map<String, String>>>()
        val download = Download().apply { url = "https://site.example/start" }
        try {
            HttpDownloads.openWith(download, 0, opener = { url, _ ->
                FakeHttpConnection(url, mapOf("https://site.example/start" to (302 to "file:///etc/passwd")), recorded)
            })
            fail("Expected non-http redirect to fail")
        } catch (e: HttpException) {
            assertEquals(302, e.code)
        }
    }

    @Test
    fun apkMimeTypeForcesApkExtensionWhenReadingResponse() {
        val recorded = ArrayList<Pair<String, Map<String, String>>>()
        val download = Download().apply {
            url = "https://site.example/download"
            filename = "photo.jpg"
            mimeType = "application/octet-stream"
        }
        HttpDownloads.openWith(download, 0, opener = { url, _ ->
            FakeHttpConnection(
                url,
                mapOf("https://site.example/download" to (200 to null)),
                recorded,
                responseHeaders = mapOf(
                    "Content-Type" to "application/vnd.android.package-archive; charset=binary",
                    "Content-Disposition" to "attachment; filename=\"photo.jpg\"",
                ),
            )
        }).input.close()
        assertEquals("photo.jpg.apk", download.filename)
        assertEquals("application/vnd.android.package-archive", download.mimeType)
    }

    private class FakeHttpConnection(
        url: URL,
        private val hops: Map<String, Pair<Int, String?>>,
        private val recorded: MutableList<Pair<String, Map<String, String>>>,
        private val responseHeaders: Map<String, String> = emptyMap(),
    ) : HttpURLConnection(url) {
        private val reqHeaders = LinkedHashMap<String, String>()
        private var code = 200
        private var location: String? = null
        private var opened = false

        override fun setRequestProperty(key: String, value: String?) {
            if (value != null) reqHeaders[key.lowercase()] = value
        }

        override fun connect() {
            if (opened) return
            opened = true
            recorded.add(url.toString() to reqHeaders.toMap())
            val spec = hops.getValue(url.toString())
            code = spec.first
            location = spec.second
        }

        override fun getResponseCode(): Int {
            connect()
            return code
        }

        override fun getHeaderField(name: String?): String? = when (name?.lowercase()) {
            "location" -> location
            else -> responseHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        override fun getInputStream(): InputStream = ByteArrayInputStream(byteArrayOf(1, 2, 3))
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
    }
}
