package com.simplesoftware.browser.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.net.CookieHandler
import java.net.URI

/**
 * The cookies of the requests of the built-in player. Media3 sends the headers it is given to every host a video
 * leads to (redirects, the segments and the keys of a stream), so cookies must not be among them. Instead the HTTP
 * connections ask this handler, the one of the process, for the cookies of each address, a redirect included, on
 * the thread that opens it. Connections not opened by a [dataSourceFactory] only get the cookies of the [jar].
 */
@OptIn(markerClass = [UnstableApi::class])
internal class PlayerCookies(private val jar: CookieHandler) : CookieHandler() {
    override fun get(uri: URI, requestHeaders: Map<String, List<String>>): Map<String, List<String>> {
        val kept = jar.get(uri, requestHeaders)
        val cookies = opening.get()?.invoke(uri.toString())?.takeIf { it.isNotBlank() } ?: return kept
        return kept + (COOKIE to listOf(cookies) + kept[COOKIE].orEmpty())
    }

    override fun put(uri: URI, responseHeaders: Map<String, List<String>>) = jar.put(uri, responseHeaders)

    private class Source(private val source: DataSource, private val cookiesOf: (url: String) -> String?) :
        DataSource by source {
        override fun open(dataSpec: DataSpec): Long {
            opening.set(cookiesOf)
            try {
                return source.open(dataSpec)
            } finally {
                opening.remove()
            }
        }

        //a default method of the Java interface: "by" leaves it out
        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
    }

    companion object {
        private const val COOKIE = "Cookie"
        /** Gives the cookies of an address, while a source of the player opens a connection on this thread */
        private val opening = ThreadLocal<(url: String) -> String?>()

        /** Sources of [factory] whose requests carry what [cookiesOf] (called on any thread) gives for their address */
        fun dataSourceFactory(factory: DataSource.Factory, cookiesOf: (url: String) -> String?) =
            DataSource.Factory { Source(factory.createDataSource(), cookiesOf) }
    }
}
