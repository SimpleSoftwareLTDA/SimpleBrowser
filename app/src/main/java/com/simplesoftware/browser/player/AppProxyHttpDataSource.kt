package com.simplesoftware.browser.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.simplesoftware.browser.net.AppProxy
import com.simplesoftware.browser.net.ReferrerPolicy
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.ProtocolException
import java.net.URL
import java.util.Collections

/**
 * Media3 [HttpDataSource] that opens every connection through [AppProxy.open] (never falling back to
 * a direct connection via `ProxySelector` when a proxy fails), follows redirects manually, computes
 * `Referer` with [ReferrerPolicy.strictOriginWhenCrossOrigin] on each hop, and sends cookies only
 * when [allowCookies] is true, the hop host matches the allowed cookie host, and no `https` -> `http`
 * downgrade has occurred.
 */
@OptIn(markerClass = [UnstableApi::class])
class AppProxyHttpDataSource internal constructor(
    private val userAgent: String? = null,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val defaultRequestProperties: HttpDataSource.RequestProperties? = null,
    private val refererSource: String? = null,
    private val cookiesOf: ((url: String) -> String?)? = null,
    private val allowCookies: Boolean = false,
    private val opener: (URL) -> java.net.URLConnection,
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    constructor(
        userAgent: String? = null,
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        defaultRequestProperties: HttpDataSource.RequestProperties? = null,
        refererSource: String? = null,
        cookiesOf: ((url: String) -> String?)? = null,
        allowCookies: Boolean = false,
    ) : this(
        userAgent = userAgent,
        connectTimeoutMs = connectTimeoutMs,
        readTimeoutMs = readTimeoutMs,
        defaultRequestProperties = defaultRequestProperties,
        refererSource = refererSource,
        cookiesOf = cookiesOf,
        allowCookies = allowCookies,
        opener = { AppProxy.open(it) },
    )

    class Factory : HttpDataSource.Factory {
        private val defaultRequestProperties = HttpDataSource.RequestProperties()
        private var userAgent: String? = null
        private var connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS
        private var readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS
        private var refererSource: String? = null
        private var cookiesOf: ((url: String) -> String?)? = null
        private var allowCookies: Boolean = false
        private var transferListener: TransferListener? = null

        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): Factory {
            this.defaultRequestProperties.clearAndSet(stripManagedHeaders(defaultRequestProperties))
            return this
        }

        fun setUserAgent(userAgent: String?): Factory {
            this.userAgent = userAgent?.takeIf { it.isNotBlank() }
            return this
        }

        fun setConnectTimeoutMs(connectTimeoutMs: Int): Factory {
            this.connectTimeoutMs = connectTimeoutMs
            return this
        }

        fun setReadTimeoutMs(readTimeoutMs: Int): Factory {
            this.readTimeoutMs = readTimeoutMs
            return this
        }

        fun setRefererSource(refererSource: String?): Factory {
            this.refererSource = refererSource?.takeIf { it.isNotBlank() }
            return this
        }

        fun setCookiesOf(cookiesOf: ((url: String) -> String?)?): Factory {
            this.cookiesOf = cookiesOf
            return this
        }

        fun setAllowCookies(allowCookies: Boolean): Factory {
            this.allowCookies = allowCookies
            return this
        }

        fun setTransferListener(transferListener: TransferListener?): Factory {
            this.transferListener = transferListener
            return this
        }

        override fun createDataSource(): AppProxyHttpDataSource {
            val dataSource = AppProxyHttpDataSource(
                userAgent = userAgent,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                defaultRequestProperties = defaultRequestProperties,
                refererSource = refererSource,
                cookiesOf = cookiesOf,
                allowCookies = allowCookies,
            )
            transferListener?.let(dataSource::addTransferListener)
            return dataSource
        }
    }

    private val requestProperties = HttpDataSource.RequestProperties()
    private var dataSpec: DataSpec? = null
    private var connection: HttpURLConnection? = null
    private var inputStream: InputStream? = null
    private var opened = false
    private var responseCode = -1
    private var bytesToRead = C.LENGTH_UNSET.toLong()
    private var bytesRead = 0L

    override fun getUri(): Uri? = connection?.url?.toString()?.let(Uri::parse) ?: dataSpec?.uri

    override fun getResponseCode(): Int = if (connection == null || responseCode <= 0) -1 else responseCode

    override fun getResponseHeaders(): Map<String, List<String>> {
        val active = connection ?: return emptyMap()
        val result = LinkedHashMap<String, List<String>>()
        for ((key, value) in active.headerFields) {
            if (key != null && value != null) {
                result[key] = Collections.unmodifiableList(value)
            }
        }
        return Collections.unmodifiableMap(result)
    }

    override fun setRequestProperty(name: String, value: String) {
        if (isManagedHeader(name)) return
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        bytesRead = 0L
        bytesToRead = C.LENGTH_UNSET.toLong()
        transferInitializing(dataSpec)

        val openedConnection = try {
            makeConnection(dataSpec)
        } catch (e: HttpDataSource.HttpDataSourceException) {
            closeConnectionQuietly()
            throw e
        } catch (e: IOException) {
            closeConnectionQuietly()
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        connection = openedConnection

        val headers = responseHeaders
        val code = responseCode
        if (code < 200 || code > 299) {
            val errorBody = readErrorBody(openedConnection)
            val message = try {
                openedConnection.responseMessage
            } catch (_: IOException) {
                null
            }
            closeConnectionQuietly()
            val cause = if (code == HttpURLConnection.HTTP_BAD_REQUEST || code == 416) {
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            } else {
                null
            }
            throw HttpDataSource.InvalidResponseCodeException(code, message, cause, headers, dataSpec, errorBody)
        }

        val isGzip = openedConnection.getHeaderField("Content-Encoding").equals("gzip", ignoreCase = true)
        val bytesToSkip = if (code == HttpURLConnection.HTTP_OK && dataSpec.position != 0L) dataSpec.position else 0L

        bytesToRead = if (!isGzip) {
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                val contentLength = resolveContentLength(openedConnection)
                if (contentLength != C.LENGTH_UNSET.toLong()) {
                    (contentLength - bytesToSkip).coerceAtLeast(0L)
                } else {
                    C.LENGTH_UNSET.toLong()
                }
            }
        } else {
            dataSpec.length
        }

        val stream = try {
            openedConnection.inputStream
        } catch (e: IOException) {
            closeConnectionQuietly()
            throw HttpDataSource.HttpDataSourceException(
                e,
                dataSpec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        inputStream = stream
        opened = true
        transferStarted(dataSpec)

        if (bytesToSkip > 0L) {
            try {
                skipFully(stream, bytesToSkip, dataSpec)
            } catch (e: IOException) {
                closeConnectionQuietly()
                opened = false
                if (e is HttpDataSource.HttpDataSourceException) throw e
                throw HttpDataSource.HttpDataSourceException(
                    e,
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
        }

        return bytesToRead
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        val readLength = if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            minOf(length.toLong(), remaining).toInt()
        } else {
            length
        }
        val count = try {
            stream.read(buffer, offset, readLength)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec!!,
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
        if (count == -1) return C.RESULT_END_OF_INPUT
        bytesRead += count
        bytesTransferred(count)
        return count
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun close() {
        var closeError: IOException? = null
        try {
            try {
                inputStream?.close()
            } catch (e: IOException) {
                closeError = e
            }
        } finally {
            closeConnectionQuietly()
            if (opened) {
                opened = false
                transferEnded()
            }
        }
        if (closeError != null) {
            throw HttpDataSource.HttpDataSourceException(
                closeError,
                dataSpec!!,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_CLOSE,
            )
        }
    }

    private fun makeConnection(dataSpec: DataSpec): HttpURLConnection {
        var currentUrl = parseHttpUrl(dataSpec.uri.toString(), dataSpec)
        val initialScheme = currentUrl.protocol.lowercase()
        val refererScheme = ReferrerPolicy.schemeOf(refererSource)
        val cookieHost = ReferrerPolicy.hostOf(refererSource) ?: currentUrl.host.lowercase()
        var downgraded = refererScheme == "https" && initialScheme == "http"
        var method = dataSpec.httpMethodString
        var body = dataSpec.httpBody
        var redirects = 0
        var prevScheme = initialScheme

        val mergedHeaders = buildMergedHeaders(dataSpec)
        val allowGzip = dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)
        val rangeHeader = buildRangeHeader(dataSpec.position, dataSpec.length)

        while (true) {
            val currentScheme = currentUrl.protocol.lowercase()
            if (currentScheme != "http" && currentScheme != "https") {
                throw HttpDataSource.HttpDataSourceException(
                    ProtocolException("Unsupported protocol: $currentScheme"),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            if ((initialScheme == "https" || prevScheme == "https" || refererScheme == "https") &&
                currentScheme == "http"
            ) {
                downgraded = true
            }

            val conn = opener(currentUrl) as? HttpURLConnection
                ?: throw HttpDataSource.HttpDataSourceException(
                    IOException("Connection is not HTTP"),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            conn.instanceFollowRedirects = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.useCaches = false
            conn.requestMethod = method

            for ((name, value) in mergedHeaders) {
                conn.setRequestProperty(name, value)
            }
            userAgent?.let { conn.setRequestProperty("User-Agent", it) }
            rangeHeader?.let { conn.setRequestProperty("Range", it) }
            conn.setRequestProperty("Accept-Encoding", if (allowGzip) "gzip" else "identity")

            val currentUrlString = currentUrl.toString()
            if (!downgraded) {
                ReferrerPolicy.strictOriginWhenCrossOrigin(refererSource, currentUrlString)?.let {
                    conn.setRequestProperty("Referer", it)
                }
            }
            if (allowCookies && !downgraded && cookiesOf != null &&
                currentUrl.host.equals(cookieHost, ignoreCase = true)
            ) {
                cookiesOf.invoke(currentUrlString)?.takeIf { it.isNotBlank() }?.let {
                    conn.setRequestProperty("Cookie", it)
                }
            }

            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.connect()
                conn.outputStream.use { it.write(body) }
            } else {
                conn.connect()
            }

            val code = conn.responseCode
            responseCode = code
            val location = conn.getHeaderField("Location")
            if (code in 300..399 && code != HttpURLConnection.HTTP_NOT_MODIFIED && location != null) {
                conn.disconnect()
                if (++redirects > MAX_REDIRECTS) {
                    throw HttpDataSource.HttpDataSourceException(
                        ProtocolException("Too many redirects: $redirects"),
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    )
                }
                val nextUrl = try {
                    URL(currentUrl, location)
                } catch (e: MalformedURLException) {
                    throw HttpDataSource.HttpDataSourceException(
                        e,
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    )
                }
                val nextScheme = nextUrl.protocol.lowercase()
                if (nextScheme != "http" && nextScheme != "https") {
                    throw HttpDataSource.HttpDataSourceException(
                        ProtocolException("Unsupported redirect protocol: $nextScheme"),
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    )
                }
                if (currentScheme == "https" && nextScheme == "http") {
                    downgraded = true
                }
                if (code == HttpURLConnection.HTTP_SEE_OTHER ||
                    ((code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP) &&
                        method == "POST")
                ) {
                    method = "GET"
                    body = null
                }
                prevScheme = currentScheme
                currentUrl = nextUrl
                continue
            }
            return conn
        }
    }

    private fun buildMergedHeaders(dataSpec: DataSpec): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        defaultRequestProperties?.snapshot?.let { putFiltered(headers, it) }
        putFiltered(headers, requestProperties.snapshot)
        putFiltered(headers, dataSpec.httpRequestHeaders)
        return headers
    }

    private fun putFiltered(target: MutableMap<String, String>, source: Map<String, String>) {
        for ((name, value) in source) {
            if (!isManagedHeader(name)) {
                target[name] = value
            }
        }
    }

    private fun parseHttpUrl(raw: String, dataSpec: DataSpec): URL {
        val url = try {
            URL(raw)
        } catch (e: MalformedURLException) {
            throw HttpDataSource.HttpDataSourceException(
                e,
                dataSpec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        val scheme = url.protocol.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw HttpDataSource.HttpDataSourceException(
                ProtocolException("Unsupported protocol: $scheme"),
                dataSpec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        return url
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long, dataSpec: DataSpec) {
        var remaining = bytesToSkip
        val skipBuffer = ByteArray(SKIP_BUFFER_SIZE)
        while (remaining > 0L) {
            if (Thread.currentThread().isInterrupted) {
                throw HttpDataSource.HttpDataSourceException(
                    InterruptedIOException(),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            val read = stream.read(skipBuffer, 0, minOf(skipBuffer.size.toLong(), remaining).toInt())
            if (read == -1) {
                throw HttpDataSource.HttpDataSourceException(
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            remaining -= read
            bytesTransferred(read)
        }
    }

    private fun readErrorBody(conn: HttpURLConnection): ByteArray {
        val stream = conn.errorStream ?: return ByteArray(0)
        return try {
            stream.use {
                val out = ByteArrayOutputStream()
                val buf = ByteArray(1024)
                while (out.size() < MAX_ERROR_BODY_BYTES) {
                    val count = it.read(buf, 0, minOf(buf.size, MAX_ERROR_BODY_BYTES - out.size()))
                    if (count == -1) break
                    out.write(buf, 0, count)
                }
                out.toByteArray()
            }
        } catch (_: IOException) {
            ByteArray(0)
        }
    }

    private fun closeConnectionQuietly() {
        inputStream = null
        connection?.let {
            try {
                it.disconnect()
            } catch (_: Exception) {
            }
        }
        connection = null
        responseCode = -1
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        const val DEFAULT_READ_TIMEOUT_MS = 8_000
        private const val MAX_REDIRECTS = 10
        private const val SKIP_BUFFER_SIZE = 4_096
        private const val MAX_ERROR_BODY_BYTES = 64 * 1024
        private val CONTENT_RANGE_PATTERN = Regex("^bytes\\s+(\\d+)-(\\d+)/(?:\\d+|\\*)$", RegexOption.IGNORE_CASE)

        private fun isManagedHeader(name: String): Boolean =
            name.equals("Cookie", ignoreCase = true) ||
                name.equals("Referer", ignoreCase = true)

        private fun stripManagedHeaders(headers: Map<String, String>): Map<String, String> =
            headers.filterKeys { !isManagedHeader(it) }

        internal fun buildRangeHeader(position: Long, length: Long): String? {
            if (position == 0L && length == C.LENGTH_UNSET.toLong()) return null
            val start = position.coerceAtLeast(0L)
            return if (length != C.LENGTH_UNSET.toLong()) {
                "bytes=$start-${start + length - 1}"
            } else {
                "bytes=$start-"
            }
        }

        private fun resolveContentLength(conn: HttpURLConnection): Long {
            val contentLength = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull()
                ?.takeIf { it >= 0L } ?: C.LENGTH_UNSET.toLong()
            val contentRange = conn.getHeaderField("Content-Range")?.trim()
            if (contentRange != null) {
                val match = CONTENT_RANGE_PATTERN.matchEntire(contentRange)
                if (match != null) {
                    val start = match.groupValues[1].toLongOrNull()
                    val end = match.groupValues[2].toLongOrNull()
                    if (start != null && end != null && end >= start) {
                        val rangeLength = end - start + 1
                        return if (contentLength == C.LENGTH_UNSET.toLong()) {
                            rangeLength
                        } else {
                            maxOf(contentLength, rangeLength)
                        }
                    }
                }
            }
            return contentLength
        }
    }
}
