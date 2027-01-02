package com.simplesoftware.browser.browser.adblock

import com.simplesoftware.browser.net.AppProxy
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** Downloads filter lists (a fake one in tests) */
interface ListFetcher {
    sealed class Result {
        /** The server says the list did not change since its [ListMeta.etag] / [ListMeta.lastModified] */
        data object NotModified : Result()
        data class Downloaded(val etag: String?, val lastModified: String?) : Result()
    }

    /** Downloads the list at [url] into [destination], unless it did not change; [IOException] if it fails */
    fun fetch(url: String, etag: String?, lastModified: String?, destination: File): Result

    /**
     * Streams the downloaded body directly to [consume] without requiring an uncompressed temp file on flash.
     * Implementations that override this avoid an extra disk write/read pass.
     */
    fun fetch(
        url: String,
        etag: String?,
        lastModified: String?,
        destination: File,
        consume: (InputStream) -> Unit,
    ): Result {
        val result = fetch(url, etag, lastModified, destination)
        if (result is Result.Downloaded) {
            destination.inputStream().buffered(IO_BUFFER_BYTES).use(consume)
        }
        return result
    }

    /** Aborts any in-flight downloads (safe to call from any thread). */
    fun cancel() {}

    companion object {
        const val IO_BUFFER_BYTES = 32 * 1024
        const val MAX_LIST_BYTES = 64L * 1024 * 1024
    }
}

/** Wraps an [InputStream] and throws [IOException] as soon as more than [maxBytes] bytes are read. */
internal class LimitedInputStream(
    private val delegate: InputStream,
    private val maxBytes: Long,
    private val limitMessage: String = "stream exceeds $maxBytes bytes",
) : InputStream() {
    private var totalRead = 0L

    override fun read(): Int {
        val value = delegate.read()
        if (value < 0) return -1
        totalRead++
        if (totalRead > maxBytes) throw IOException(limitMessage)
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val remaining = maxBytes - totalRead
        val toRead = if (remaining < len.toLong()) (remaining + 1L).toInt() else len
        val count = delegate.read(b, off, toRead)
        if (count < 0) return -1
        totalRead += count
        if (totalRead > maxBytes) throw IOException(limitMessage)
        return count
    }

    override fun close() {
        delegate.close()
    }
}

class HttpListFetcher : ListFetcher {
    private val activeConnections: MutableSet<HttpURLConnection> =
        Collections.newSetFromMap(ConcurrentHashMap())

    override fun cancel() {
        for (connection in activeConnections) {
            activeConnections -= connection
            try {
                connection.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    override fun fetch(url: String, etag: String?, lastModified: String?, destination: File): ListFetcher.Result =
        withConnection(url, etag, lastModified) { input ->
            BufferedOutputStream(FileOutputStream(destination), ListFetcher.IO_BUFFER_BYTES).use { output ->
                input.copyTo(output, ListFetcher.IO_BUFFER_BYTES)
            }
        }

    override fun fetch(
        url: String,
        etag: String?,
        lastModified: String?,
        destination: File,
        consume: (InputStream) -> Unit,
    ): ListFetcher.Result = withConnection(url, etag, lastModified, consume)

    private inline fun withConnection(
        url: String,
        etag: String?,
        lastModified: String?,
        consume: (InputStream) -> Unit,
    ): ListFetcher.Result {
        val connection = try {
            AppProxy.open(URL(url)) as? HttpURLConnection ?: throw IOException("not an http address")
        } catch (e: IllegalArgumentException) {
            throw IOException(e)
        }
        activeConnections += connection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.useCaches = false
            etag?.let { connection.setRequestProperty("If-None-Match", it) }
            lastModified?.let { connection.setRequestProperty("If-Modified-Since", it) }
            when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> return ListFetcher.Result.NotModified
                HttpURLConnection.HTTP_OK -> {}
                else -> throw IOException("HTTP $code")
            }
            if (connection.contentLengthLong > ListFetcher.MAX_LIST_BYTES) {
                throw IOException("filter list exceeds ${ListFetcher.MAX_LIST_BYTES} bytes")
            }
            LimitedInputStream(
                connection.inputStream,
                ListFetcher.MAX_LIST_BYTES,
                "filter list exceeds ${ListFetcher.MAX_LIST_BYTES} bytes",
            ).buffered(ListFetcher.IO_BUFFER_BYTES).use(consume)
            return ListFetcher.Result.Downloaded(connection.getHeaderField("ETag"), connection.getHeaderField("Last-Modified"))
        } finally {
            activeConnections -= connection
            connection.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 30_000
    }
}
