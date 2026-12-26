package com.simplesoftware.browser.webengine.webview

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.simplesoftware.browser.BuildConfig
import com.simplesoftware.browser.singleton.FaviconsPool
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URLConnection

object HomePageHelper {
    private val TAG = HomePageHelper::class.java.simpleName

    fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (BuildConfig.DEBUG) Log.d(TAG, "shouldInterceptRequest: " + request.url)
        // favicon:// requests are served from the saved icon.
        if (request.url.scheme == "favicon") {
            val host = request.url.host ?: return null
            return faviconResponse(
                host = host,
                savedFile = { runBlocking { FaviconsPool.savedFile(it) } },
                cachedBitmap = FaviconsPool::cachedBitmap,
                fetchBitmap = { runBlocking { FaviconsPool.get(it) } },
            )
        }
        return null
    }

    internal fun faviconResponse(
        host: String,
        savedFile: (String) -> File?,
        cachedBitmap: (String) -> Bitmap?,
        fetchBitmap: (String) -> Bitmap?,
    ): WebResourceResponse {
        // Fast path: stream the saved PNG directly without decoding to a Bitmap and re-encoding it
        savedFile(host)?.let { file ->
            try {
                return WebResourceResponse("image/png", "utf-8", FileInputStream(file))
            } catch (_: IOException) {
                // Fall through if the file vanished between the check and open
            }
        }
        val favicon = cachedBitmap(host) ?: fetchBitmap(host)
        return if (favicon != null) {
            if (BuildConfig.DEBUG) Log.d(TAG, "shouldInterceptRequest: favicon found for $host")
            val bytes = ByteArrayOutputStream()
            favicon.compress(Bitmap.CompressFormat.PNG, 100, bytes)
            WebResourceResponse("image/png", "utf-8", bytes.toByteArray().inputStream())
        } else {
            WebResourceResponse(null, null, 404, "Not Found", null, null)
        }
    }

    fun getWebResourceResponseFromAssets(context: Context, path: String): WebResourceResponse? {
        return try {
            val inputStream = context.assets.open(path)
            val mimeType = URLConnection.guessContentTypeFromName(path) ?: "application/octet-stream"
            WebResourceResponse(mimeType, "UTF-8", inputStream)
        } catch (e: IOException) {
            null
        }
    }
}