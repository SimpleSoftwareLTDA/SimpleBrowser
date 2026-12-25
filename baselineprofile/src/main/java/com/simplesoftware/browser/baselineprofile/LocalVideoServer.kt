package com.simplesoftware.browser.baselineprofile

import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A small HTTP server on the loopback interface that serves a page with one video and the video itself
 * (assets/sample.mp4), so the built-in player journey works without network access.
 * The videos of a page are only picked up when their address is http or https (assets/page_videos.js).
 */
internal class LocalVideoServer : Closeable {

    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val video: ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(VIDEO).use { it.readBytes() }

    @Volatile
    private var closed = false

    /** The page with the video. */
    val pageUrl: String get() = "http://127.0.0.1:${socket.localPort}/page.html"

    init {
        thread(name = "baselineprofile-video-server", isDaemon = true) {
            while (!closed) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    break
                }
                thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
            }
        }
    }

    private fun serve(client: Socket) {
        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
        val request = reader.readLine() ?: return
        var range: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        val parts = request.split(' ')
        val path = parts.getOrElse(1) { "/" }
        val headOnly = parts.firstOrNull() == "HEAD"
        val out = client.getOutputStream()
        when (path.substringBefore('?')) {
            "/page.html" -> {
                val body = PAGE.toByteArray()
                out.write(headers("200 OK", "text/html; charset=utf-8", body.size.toLong()).toByteArray())
                if (!headOnly) out.write(body)
            }
            "/$VIDEO" -> writeVideo(out, range, headOnly)
            else -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        }
        out.flush()
    }

    /** Media players ask for byte ranges, so ranges are answered with 206. */
    private fun writeVideo(out: java.io.OutputStream, range: String?, headOnly: Boolean) {
        val total = video.size
        val match = range?.let { RANGE.matchEntire(it) }
        if (match == null) {
            out.write((headers("200 OK", "video/mp4", total.toLong()) + "Accept-Ranges: bytes\r\n").toByteArray())
            if (!headOnly) out.write(video)
            return
        }
        val start = match.groupValues[1].toIntOrNull() ?: 0
        val end = match.groupValues[2].toIntOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
        if (start > end || start >= total) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        out.write(
            (headers("206 Partial Content", "video/mp4", (end - start + 1).toLong()) +
                "Accept-Ranges: bytes\r\nContent-Range: bytes $start-$end/$total\r\n").toByteArray()
        )
        if (!headOnly) out.write(video, start, end - start + 1)
    }

    private fun headers(status: String, type: String, length: Long) =
        "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: $length\r\nConnection: close\r\n\r\n"

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }

    private companion object {
        const val VIDEO = "sample.mp4"
        val RANGE = Regex("bytes=(\\d*)-(\\d*)")
        val PAGE = """
            <!DOCTYPE html>
            <html><head><meta name="viewport" content="width=device-width"><title>Baseline Profile video</title></head>
            <body style="margin:0;background:#000">
            <video src="/$VIDEO" controls muted autoplay playsinline style="width:100%"></video>
            </body></html>
        """.trimIndent()
    }
}
