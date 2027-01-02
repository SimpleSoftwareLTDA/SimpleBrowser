package com.simplesoftware.browser.sync

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SyncChannelTest {
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val key = SyncCrypto.randomBytes(SyncCrypto.KEY_SIZE)

    @After
    fun tearDown() {
        server.close()
    }

    /** Runs the server side on its own thread; its result (or its failure) is the future's */
    private fun <T> serve(block: suspend (Socket) -> T): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        Thread {
            try {
                server.accept().use { future.complete(runBlocking { block(it) }) }
            } catch (e: Throwable) {
                future.completeExceptionally(e)
            }
        }.start()
        return future
    }

    private fun client(): Socket = Socket(server.inetAddress, server.localPort).apply { soTimeout = 5000 }

    private inline fun codeOf(block: () -> Unit): String? = try {
        block()
        null
    } catch (e: SyncException) {
        e.code
    }

    private fun <T> CompletableFuture<T>.result(): T = try {
        get(5, TimeUnit.SECONDS)
    } catch (e: java.util.concurrent.ExecutionException) {
        throw e.cause!!
    }

    @Test
    fun messagesGoBothWaysWithTheKeyOfThePairing() {
        val served = serve { socket ->
            val accepted = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) {
                if (it == "pairing") key else null
            }
            val request = accepted.channel.receive()
            accepted.channel.send(JSONObject().put("echo", request.getString("text")))
            accepted.pairingId
        }
        client().use { socket ->
            val channel = SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing")
            channel.send(JSONObject().put("text", "привет"))
            assertEquals("привет", channel.receive().getString("echo"))
        }
        assertEquals("pairing", served.result())
    }

    @Test
    fun bytesGoBetweenMessages() {
        val chunk = SyncCrypto.randomBytes(100_000)
        val served = serve { socket ->
            val channel = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }.channel
            val header = channel.receive().getString("name")
            val first = channel.receiveBytes()
            val end = channel.receiveBytes()
            channel.send(JSONObject().put("size", first.size).put("end", end.size))
            channel.sendBytes(first, 10, 20)
            Triple(header, first, end)
        }
        client().use { socket ->
            val channel = SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing")
            channel.send(JSONObject().put("name", "a.bin"))
            channel.sendBytes(chunk)
            channel.sendBytes(ByteArray(0))
            val answer = channel.receive()
            assertEquals(chunk.size, answer.getInt("size"))
            assertEquals(0, answer.getInt("end"))
            assertTrue(chunk.copyOfRange(10, 30).contentEquals(channel.receiveBytes()))
        }
        val (header, first, end) = served.result()
        assertEquals("a.bin", header)
        assertTrue(chunk.contentEquals(first))
        assertEquals(0, end.size)
    }

    @Test
    fun bytesOutOfTheirPlaceAreNotAccepted() {
        //a frame sent twice has the number of an earlier one
        val served = serve { socket ->
            val channel = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }.channel
            channel.receiveBytes()
            codeOf { channel.receiveBytes() }
        }
        val captured = java.io.ByteArrayOutputStream()
        client().use { socket ->
            val output = object : java.io.OutputStream() {
                override fun write(b: Int) {
                    captured.write(b)
                    socket.getOutputStream().write(b)
                }

                override fun flush() = socket.getOutputStream().flush()
            }
            val channel = SyncChannel.connect(socket.getInputStream(), output, key, "pairing")
            captured.reset()
            channel.sendBytes(byteArrayOf(1, 2, 3))
            socket.getOutputStream().write(captured.toByteArray())
            assertEquals(SyncChannel.BAD_KEY, served.result())
        }
    }

    @Test
    fun namesOfFilesAreMadeSafe() {
        assertEquals("photo.jpg", SyncRequests.safeFileName("photo.jpg"))
        assertEquals("passwd", SyncRequests.safeFileName("../../etc/passwd"))
        assertEquals("evil.apk", SyncRequests.safeFileName("..\\..\\evil.apk"))
        assertEquals("file", SyncRequests.safeFileName(".."))
        assertEquals("file", SyncRequests.safeFileName(""))
        assertEquals("file", SyncRequests.safeFileName("dir/"))
        assertEquals("hidden", SyncRequests.safeFileName(".hidden"))
        assertEquals("ab.txt", SyncRequests.safeFileName("a\u0000\nb.txt"))
        assertEquals("what.txt", SyncRequests.safeFileName("what?.txt"))
        assertEquals("Фото 1.jpg", SyncRequests.safeFileName("Фото 1.jpg"))
        //long names keep their extension and fit in 255 bytes of the file systems
        val long = SyncRequests.safeFileName("я".repeat(300) + ".mp4")
        assertTrue(long.endsWith("я.mp4"))
        assertTrue(long.toByteArray(Charsets.UTF_8).size <= SyncRequests.MAX_FILE_NAME_BYTES)
        val emoji = SyncRequests.safeFileName("😀".repeat(100))
        assertEquals(0, emoji.length % 2)
        assertTrue(emoji.toByteArray(Charsets.UTF_8).size <= SyncRequests.MAX_FILE_NAME_BYTES)
    }

    @Test
    fun typesAndUrlsOfFiles() {
        assertEquals("image/jpeg", SyncRequests.safeMimeType("Image/JPEG"))
        assertEquals("application/vnd.android.package-archive",
            SyncRequests.safeMimeType("application/vnd.android.package-archive"))
        assertNull(SyncRequests.safeMimeType(""))
        assertNull(SyncRequests.safeMimeType("text/html; charset=utf-8"))
        assertNull(SyncRequests.safeMimeType(null))
        val url = SyncRequests.phoneFileUrl("Pixel 8 & Co")
        assertFalse(url.startsWith("http"))
        assertEquals("Pixel 8 & Co", SyncRequests.phoneOfFileUrl(url))
        assertNull(SyncRequests.phoneOfFileUrl("https://example.com/a.jpg"))
    }

    @Test
    fun aClientWithAnotherKeyIsNotUnderstood() {
        val served = serve { socket ->
            val accepted = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }
            codeOf { accepted.channel.receive() }
        }
        client().use { socket ->
            val channel = SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(),
                SyncCrypto.randomBytes(SyncCrypto.KEY_SIZE), "pairing")
            channel.send(JSONObject().put("text", "x"))
            assertEquals(SyncChannel.BAD_KEY, served.result())
        }
    }

    @Test
    fun anUnknownPairingIsRefused() {
        val served = serve { socket ->
            codeOf { SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { null } }
        }
        client().use { socket ->
            assertEquals(SyncChannel.UNKNOWN_PAIRING,
                codeOf { SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing") })
        }
        assertEquals(SyncChannel.UNKNOWN_PAIRING, served.result())
    }

    @Test
    fun pairingWithoutAQrCodeIsRefused() {
        serve { socket -> codeOf { SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { null } } }
        client().use { socket ->
            assertEquals(SyncChannel.PAIRING_CLOSED,
                codeOf { SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, null) })
        }
    }

    @Test
    fun aHugeFrameIsNotRead() {
        val served = serve { socket ->
            codeOf { SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key } }
        }
        client().use { socket ->
            DataOutputStream(socket.getOutputStream()).apply {
                //the handshake allows much less than a frame of the session
                writeInt(64 * 1024)
                flush()
            }
            assertEquals(SyncChannel.BAD_MESSAGE, served.result())
        }
    }

    @Test
    fun sessionsOfTheSameKeyHaveTheirOwnKeys() {
        //a frame of one session is not accepted in another one
        val first = serve { socket ->
            SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }.channel.receive()
        }
        val captured = java.io.ByteArrayOutputStream()
        client().use { socket ->
            val output = object : java.io.OutputStream() {
                override fun write(b: Int) {
                    captured.write(b)
                    socket.getOutputStream().write(b)
                }

                override fun flush() = socket.getOutputStream().flush()
            }
            val channel = SyncChannel.connect(socket.getInputStream(), output, key, "pairing")
            captured.reset()
            channel.send(JSONObject().put("text", "first"))
            first.result()
        }
        val second = serve { socket ->
            val accepted = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }
            codeOf { accepted.channel.receive() }
        }
        client().use { socket ->
            SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing")
            socket.getOutputStream().write(captured.toByteArray())
            assertEquals(SyncChannel.BAD_KEY, second.result())
        }
    }

    @Test
    fun linkGoesThroughItsUrl() {
        val link = SyncLink(listOf("192.168.0.120", "10.0.0.2"), 41873, key, "tv-id", "Living room TV & more")
        val url = link.toUrl()
        assertTrue(url.startsWith("https://sb.robsoncassiano.software/sync#v=2&"))
        assertEquals(link, SyncLink.parse(url))
        assertTrue(SyncLink.isSyncUrl(url))
        assertTrue(SyncLink.isSyncUrl("https://sb.robsoncassiano.software/sync/"))
        assertFalse(SyncLink.isSyncUrl("https://sb.robsoncassiano.software/synchronize"))
        //the page of the site opens it in the app with its own scheme
        assertEquals(link, SyncLink.parse(url.replace(SyncLink.URL_PREFIX, SyncLink.APP_URL_PREFIX)))
        assertFalse(SyncLink.isSyncUrl("simplebrowser://other#v=2"))
    }

    @Test
    fun brokenLinksAreNotParsed() {
        val url = SyncLink(listOf("192.168.0.120"), 41873, key, "tv-id", "TV").toUrl()
        assertNull(SyncLink.parse(url.replace("v=2", "v=1")))
        assertNull(SyncLink.parse(url.replace("v=2", "v=3")))
        assertNull(SyncLink.parse(url.replace("p=41873", "p=70000")))
        assertNull(SyncLink.parse(url.substringBefore('#')))
        assertNull(SyncLink.parse(url.replace("https://sb.robsoncassiano.software/sync", "https://example.com/sync")))
        assertNull(SyncLink.parse(url.replace(Regex("k=[^&]+"), "k=short")))
    }

    @Test
    fun syncLinkOnlyAcceptsPrivateAndLinkLocalIpLiterals() {
        val allowed = listOf(
            "10.0.0.1", "10.255.255.254",
            "172.16.0.1", "172.31.255.254",
            "192.168.0.120", "192.168.255.1",
            "169.254.1.2",
            "fc00::1", "fd12:3456:789a::1",
            "fe80::1", "febf::1",
            "[fd00::1]", "fe80::192.168.1.1"
        )
        for (addr in allowed) {
            assertTrue("Expected allowed: $addr", SyncLink.isAllowedLocalAddress(addr))
            val url = SyncLink(listOf(addr), 41873, key, "tv-id", "TV").toUrl()
            assertEquals("Expected parse success for $addr", listOf(addr), SyncLink.parse(url)?.addresses)
        }

        val rejected = listOf(
            "example.com", "tv.local", "192.168.0.1.evil.com",
            "8.8.8.8", "1.1.1.1", "0.0.0.0",
            "127.0.0.1", "127.0.0.2", "::1", "::",
            "172.15.255.255", "172.32.0.0",
            "192.167.1.1", "192.169.1.1", "169.253.1.1",
            "010.0.0.1", "192.168.0.01", "192.168.0.1:41873",
            "fbff::1", "fec0::1", "2001:db8::1", "::ffff:192.168.1.1",
            "fe80::1%wlan0", "[fd00::1", "fd00::1]", "fd00::1::2",
            " 192.168.0.1", "0x7f000001"
        )
        for (addr in rejected) {
            assertFalse("Expected rejected: $addr", SyncLink.isAllowedLocalAddress(addr))
            val url = SyncLink(listOf(addr), 41873, key, "tv-id", "TV").toUrl()
            assertNull("Expected parse null for $addr", SyncLink.parse(url))
        }

        val mixedUrl = SyncLink(listOf("192.168.0.120", "8.8.8.8"), 41873, key, "tv-id", "TV").toUrl()
        assertNull(SyncLink.parse(mixedUrl))

        assertTrue(SyncLink.isAllowedLocalAddress("127.0.0.1", allowLoopback = true))
        assertTrue(SyncLink.isAllowedLocalAddress("::1", allowLoopback = true))
        assertFalse(SyncLink.isAllowedLocalAddress("8.8.8.8", allowLoopback = true))
    }

    @Test
    fun preAuthServerRejectsOversizedFrameBeforeDecrypt() {
        val served = serve { socket ->
            val accepted = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }
            codeOf { accepted.channel.receiveBytes() }
        }
        client().use { socket ->
            SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing")
            //claim 8 MB before any authenticated frame; server must reject immediately without reading payload
            DataOutputStream(socket.getOutputStream()).apply {
                writeInt(SyncChannel.MAX_FRAME)
                flush()
            }
            assertEquals(SyncChannel.BAD_MESSAGE, served.result())
        }
    }

    @Test
    fun preAuthServerRemainsUnauthenticatedAfterBadGcmFrame() {
        val served = serve { socket ->
            val accepted = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }
            val first = codeOf { accepted.channel.receiveBytes() }
            val second = codeOf { accepted.channel.receiveBytes() }
            first to second
        }
        client().use { socket ->
            val wrongClient = SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(),
                SyncCrypto.randomBytes(SyncCrypto.KEY_SIZE), "pairing")
            wrongClient.sendBytes(byteArrayOf(1, 2, 3))
            //still unauthenticated: > 4 KB must still be rejected
            DataOutputStream(socket.getOutputStream()).apply {
                writeInt(SyncChannel.MAX_HANDSHAKE_FRAME + 1)
                flush()
            }
            val (first, second) = served.result()
            assertEquals(SyncChannel.BAD_KEY, first)
            assertEquals(SyncChannel.BAD_MESSAGE, second)
        }
    }

    @Test
    fun postAuthLargeFrameIsReadInChunksAndTruncatedLargeFrameFailsWithEof() {
        val payload = SyncCrypto.randomBytes(SyncChannel.REUSABLE_BUF_MAX + 90_000)
        val served = serve { socket ->
            val accepted = SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key }
            //first small authenticated frame promotes the server out of pre-auth cap
            assertTrue(byteArrayOf(1).contentEquals(accepted.channel.receiveBytes()))
            val first = accepted.channel.receiveBytes()
            val secondError = try {
                accepted.channel.receiveBytes()
                null
            } catch (e: EOFException) {
                "eof"
            }
            first to secondError
        }
        client().use { socket ->
            val channel = SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing")
            channel.sendBytes(byteArrayOf(1))
            channel.sendBytes(payload)
            //announce max frame size then close immediately without sending 8 MB
            DataOutputStream(socket.getOutputStream()).apply {
                writeInt(SyncChannel.MAX_FRAME)
                write(byteArrayOf(1, 2, 3, 4))
                flush()
            }
        }
        val (received, secondError) = served.result()
        assertTrue(payload.contentEquals(received))
        assertEquals("eof", secondError)
    }

    @Test
    fun jsonDepthScannerEnforcesLimitAndRespectsStringsAndEscapes() {
        val depth96 = "{\"a\":".repeat(SyncChannel.MAX_JSON_DEPTH - 1) +
            "{}" + "}".repeat(SyncChannel.MAX_JSON_DEPTH - 1)
        assertEquals(SyncChannel.MAX_JSON_DEPTH, countMaxDepthCheck(depth96))
        SyncChannel.parse(depth96.toByteArray(Charsets.UTF_8))

        val depth97 = "{\"a\":".repeat(SyncChannel.MAX_JSON_DEPTH) + "{}" + "}".repeat(SyncChannel.MAX_JSON_DEPTH)
        assertEquals(SyncChannel.BAD_MESSAGE, codeOf { SyncChannel.parse(depth97.toByteArray(Charsets.UTF_8)) })

        //deep braces inside a quoted string, with escaped quotes and escaped backslashes, must not count
        val quoted = "{\"s\":\"\\\\\\\"${"{".repeat(200)}${"[".repeat(200)}\\\"\",\"ok\":true}"
        val parsed = SyncChannel.parse(quoted.toByteArray(Charsets.UTF_8))
        assertTrue(parsed.getBoolean("ok"))

        assertEquals(SyncChannel.BAD_MESSAGE, codeOf { SyncChannel.parse("{\"a\":1}}".toByteArray(Charsets.UTF_8)) })
    }

    private fun countMaxDepthCheck(text: String): Int {
        var depth = 0
        var max = 0
        for (c in text) {
            if (c == '{' || c == '[') {
                depth++
                if (depth > max) max = depth
            } else if (c == '}' || c == ']') {
                depth--
            }
        }
        return max
    }

    @Test
    fun protocolMismatchAndInvalidPubkeysAreRejected() {
        //v1 client refused with BAD_PROTOCOL
        val servedV1 = serve { socket ->
            codeOf { SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key } }
        }
        client().use { socket ->
            val out = DataOutputStream(socket.getOutputStream())
            val hello = JSONObject()
                .put("type", "hello")
                .put("protocol", 1)
                .put("nonce", SyncCrypto.encode(SyncCrypto.randomBytes(SyncCrypto.NONCE_SIZE)))
                .toString().toByteArray(Charsets.UTF_8)
            out.writeInt(hello.size)
            out.write(hello)
            out.flush()
            val input = DataInputStream(socket.getInputStream())
            val resp = ByteArray(input.readInt()).also { input.readFully(it) }
            assertEquals(SyncChannel.BAD_PROTOCOL, JSONObject(String(resp, Charsets.UTF_8)).getString("code"))
        }
        assertEquals(SyncChannel.BAD_PROTOCOL, servedV1.result())

        //server sending wrong protocol rejected by client
        serve { socket ->
            val input = DataInputStream(socket.getInputStream())
            input.readFully(ByteArray(input.readInt()))
            val out = DataOutputStream(socket.getOutputStream())
            val answer = JSONObject()
                .put("type", "hello")
                .put("protocol", 1)
                .put("nonce", SyncCrypto.encode(SyncCrypto.randomBytes(SyncCrypto.NONCE_SIZE)))
                .put("pubkey", SyncCrypto.encode(SyncCrypto.generateEphemeralKeyPair().public.encoded))
                .toString().toByteArray(Charsets.UTF_8)
            out.writeInt(answer.size)
            out.write(answer)
            out.flush()
        }
        client().use { socket ->
            assertEquals(SyncChannel.BAD_PROTOCOL,
                codeOf { SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing") })
        }

        //wrong curve (secp384r1) rejected with BAD_MESSAGE
        val p384 = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp384r1"))
        }.generateKeyPair()
        assertNull(SyncCrypto.decodePublicKey(p384.public.encoded))

        //corrupted point on P-256 SPKI rejected with BAD_MESSAGE
        val validEncoded = SyncCrypto.generateEphemeralKeyPair().public.encoded
        val offCurve = validEncoded.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        assertNull(SyncCrypto.decodePublicKey(offCurve))

        val servedBadPub = serve { socket ->
            codeOf { SyncChannel.accept(socket.getInputStream(), socket.getOutputStream()) { key } }
        }
        client().use { socket ->
            val out = DataOutputStream(socket.getOutputStream())
            val hello = JSONObject()
                .put("type", "hello")
                .put("protocol", SyncChannel.PROTOCOL)
                .put("nonce", SyncCrypto.encode(SyncCrypto.randomBytes(SyncCrypto.NONCE_SIZE)))
                .put("pubkey", SyncCrypto.encode(p384.public.encoded))
                .toString().toByteArray(Charsets.UTF_8)
            out.writeInt(hello.size)
            out.write(hello)
            out.flush()
        }
        assertEquals(SyncChannel.BAD_MESSAGE, servedBadPub.result())
    }

    @Test
    fun tamperedEphemeralPubkeyFailsAuthenticationAndPubkeysRotate() {
        val seenPubkeys = ArrayList<String>()
        val mitmKey = SyncCrypto.generateEphemeralKeyPair().public.encoded
        val mitmServer = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val mitmFuture = CompletableFuture<String?>()
        Thread {
            try {
                val realServer = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
                val serverFuture = CompletableFuture<String?>()
                Thread {
                    realServer.use { rs ->
                        rs.accept().use { s ->
                            val accepted = runBlocking {
                                SyncChannel.accept(s.getInputStream(), s.getOutputStream()) { key }
                            }
                            serverFuture.complete(codeOf { accepted.channel.receive() })
                        }
                    }
                }.start()

                mitmServer.use { ms ->
                    ms.accept().use { clientSock ->
                        Socket(realServer.inetAddress, realServer.localPort).use { upstream ->
                            val cIn = DataInputStream(clientSock.getInputStream())
                            val cOut = DataOutputStream(clientSock.getOutputStream())
                            val uIn = DataInputStream(upstream.getInputStream())
                            val uOut = DataOutputStream(upstream.getOutputStream())
                            //intercept client hello and substitute valid P-256 pubkey
                            val helloJson = JSONObject(String(ByteArray(cIn.readInt()).also { cIn.readFully(it) }, Charsets.UTF_8))
                            seenPubkeys += helloJson.getString("pubkey")
                            helloJson.put("pubkey", SyncCrypto.encode(mitmKey))
                            val modHello = helloJson.toString().toByteArray(Charsets.UTF_8)
                            uOut.writeInt(modHello.size)
                            uOut.write(modHello)
                            uOut.flush()
                            //forward server hello unchanged
                            val answerBytes = ByteArray(uIn.readInt()).also { uIn.readFully(it) }
                            cOut.writeInt(answerBytes.size)
                            cOut.write(answerBytes)
                            cOut.flush()
                            //forward encrypted frame from client to server
                            val frameSize = cIn.readInt()
                            val frame = ByteArray(frameSize).also { cIn.readFully(it) }
                            uOut.writeInt(frameSize)
                            uOut.write(frame)
                            uOut.flush()
                        }
                    }
                }
                mitmFuture.complete(serverFuture.get(5, TimeUnit.SECONDS))
            } catch (e: Throwable) {
                mitmFuture.completeExceptionally(e)
            }
        }.start()

        Socket(mitmServer.inetAddress, mitmServer.localPort).use { socket ->
            socket.soTimeout = 5000
            val channel = SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing")
            channel.send(JSONObject().put("text", "secret"))
        }
        assertEquals(SyncChannel.BAD_KEY, mitmFuture.result())

        //second legitimate session must produce a distinct ephemeral pubkey
        val secondPub = CompletableFuture<String>()
        serve { socket ->
            val input = DataInputStream(socket.getInputStream())
            val helloJson = JSONObject(String(ByteArray(input.readInt()).also { input.readFully(it) }, Charsets.UTF_8))
            secondPub.complete(helloJson.getString("pubkey"))
        }
        client().use { socket ->
            try {
                SyncChannel.connect(socket.getInputStream(), socket.getOutputStream(), key, "pairing")
            } catch (_: java.io.IOException) {
                //server intentionally closed after capturing client hello pubkey
            }
        }
        assertTrue(seenPubkeys.single() != secondPub.result())
    }

    @Test
    fun onlyWebPagesAreAllowed() {
        assertTrue(SyncRequests.isAllowedUrl("https://example.com/"))
        assertTrue(SyncRequests.isAllowedUrl("HTTP://example.com"))
        assertFalse(SyncRequests.isAllowedUrl("javascript:alert(1)"))
        assertFalse(SyncRequests.isAllowedUrl("file:///sdcard/a.html"))
        assertFalse(SyncRequests.isAllowedUrl("intent://x#Intent;end"))
        assertFalse(SyncRequests.isAllowedUrl("about:home"))
        assertFalse(SyncRequests.isAllowedUrl("https://"))
        assertFalse(SyncRequests.isAllowedUrl("https://example.com/" + "a".repeat(SyncRequests.MAX_URL_LENGTH)))
    }

    @Test
    fun hkdfMatchesRfc5869() {
        //test case 1 of RFC 5869 (the first 32 bytes of its output)
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = String(ByteArray(10) { (0xf0 + it).toByte() }, Charsets.ISO_8859_1)
        //the info of the test is not UTF-8: compare through the bytes of the expand step
        val prk = SyncCrypto.hmac(salt, ikm)
        val okm = SyncCrypto.hmac(prk, info.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(1))
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf",
            okm.joinToString("") { "%02x".format(it) })
        assertEquals(32, SyncCrypto.hkdf(ikm, salt, "x").size)
        if (SyncCrypto.hkdf(ikm, salt, "a").contentEquals(SyncCrypto.hkdf(ikm, salt, "b"))) fail()
    }
}
