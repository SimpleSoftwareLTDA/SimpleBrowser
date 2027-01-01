package com.simplesoftware.browser.stats

import com.simplesoftware.browser.net.AppProxy
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Sends the events of [UsageStats] to PostHog, through the proxy of the app if there is one */
class UsageStatsSender(private val url: URL, private val versionName: String) {
    companion object {
        const val POSTHOG_URL = "https://us.i.posthog.com/i/v0/e/"
        private const val TIMEOUT = 10_000
    }

    @Throws(IOException::class)
    fun send(body: ByteArray) {
        val connection = AppProxy.open(url) as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.setRequestProperty("Content-Type", "application/json")
            //the default one of Android tells the model of the device
            connection.setRequestProperty("User-Agent", "SimpleBrowser/$versionName")
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("usage statistics: HTTP $code")
        } finally {
            connection.disconnect()
        }
    }
}
