package com.simplesoftware.browser.player

import android.os.Looper
import com.simplesoftware.browser.webengine.PageVideo
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.net.CookieHandler
import java.net.CookieManager
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * The cookies of a site go only to that site: not to the host a video redirects to, nor to the hosts of the
 * segments of a stream. The site is 127.0.0.1 here, the other host is localhost.
 */
@RunWith(RobolectricTestRunner::class)
class PlayerCookiesTest {
    private lateinit var player: NativePlayer
    private lateinit var server: HttpServer
    private val port get() = server.address.port
    /** The Cookie header ("" without one) of the first request of each path, with the host it was sent to */
    private val cookiesSent = ConcurrentHashMap<String, String>()
    private val cookiesOf: (String) -> String? = { url ->
        when (URI(url).host) {
            "127.0.0.1" -> "session=SECRET"
            "localhost" -> "cdn=token"
            else -> null
        }
    }
    private var previousCookieHandler: CookieHandler? = null

    @Before
    fun setUp() {
        previousCookieHandler = CookieHandler.getDefault()
        CookieHandler.setDefault(PlayerCookies(CookieManager()))
        player = NativePlayer(RuntimeEnvironment.getApplication())
        server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            cookiesSent.putIfAbsent(ex.requestHeaders.getFirst("Host").substringBefore(':') + path,
                ex.requestHeaders["Cookie"]?.joinToString("; ") ?: "")
            val body = when (path) {
                "/list.m3u8" -> ("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:4,\n" +
                    "http://localhost:$port/segment.ts\n#EXT-X-ENDLIST\n").toByteArray()
                else -> ByteArray(16)
            }
            if (path == "/redirect.mp4") {
                ex.responseHeaders.add("Location", "http://localhost:$port/video.mp4")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            } else {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        player.release()
        server.stop(0)
        CookieHandler.setDefault(previousCookieHandler)
    }

    private fun awaitCookies(request: String): String? {
        val end = System.currentTimeMillis() + 10_000
        while (!cookiesSent.containsKey(request) && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertNotNull("no request of $request, only of ${cookiesSent.keys}", cookiesSent[request])
        return cookiesSent[request]
    }

    @Test
    fun aRedirectToAnotherHostGetsTheCookiesOfThatHostOnly() {
        player.open(PageVideo("http://127.0.0.1:$port/redirect.mp4", PageVideo.Kind.FILE), cookiesOf)

        assertEquals("session=SECRET", awaitCookies("127.0.0.1/redirect.mp4"))
        assertEquals("cdn=token", awaitCookies("localhost/video.mp4"))
    }

    @Test
    fun theSegmentsOfAnotherHostGetTheCookiesOfThatHostOnly() {
        player.open(PageVideo("http://127.0.0.1:$port/list.m3u8", PageVideo.Kind.HLS), cookiesOf)

        assertEquals("session=SECRET", awaitCookies("127.0.0.1/list.m3u8"))
        assertEquals("cdn=token", awaitCookies("localhost/segment.ts"))
    }

    /** Downloads and favicons share the handler of the process with the player */
    @Test
    fun connectionsOutsideThePlayerGetNoCookiesOfTheEngine() {
        player.open(PageVideo("http://127.0.0.1:$port/video.mp4", PageVideo.Kind.FILE), cookiesOf)
        awaitCookies("127.0.0.1/video.mp4")

        val cookies = CookieHandler.getDefault().get(URI("http://127.0.0.1:$port/video.mp4"), emptyMap())["Cookie"]
        assertTrue(cookies.orEmpty().isEmpty())
    }

    /** Servers of streams set cookies with the manifest and ask for them with the segments */
    @Test
    fun theCookiesTheServerSetStay() {
        val handler = PlayerCookies(CookieManager())
        val uri = URI("http://example.com/list.m3u8")
        handler.put(uri, mapOf("Set-Cookie" to listOf("token=1; Path=/")))

        assertEquals(listOf("token=1"), handler.get(uri, emptyMap())["Cookie"])
    }
}
