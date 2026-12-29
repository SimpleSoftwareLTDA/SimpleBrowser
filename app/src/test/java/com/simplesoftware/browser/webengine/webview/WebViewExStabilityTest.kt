package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.webengine.EngineAdBlocker
import com.simplesoftware.browser.webengine.PageHidingStyles
import com.simplesoftware.browser.webengine.WebEngineFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class WebViewExStabilityTest {
    private fun callback(activity: Activity): WebViewEx.Callback = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(WebViewEx.Callback::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "getActivity" -> activity
            "isDialogsBlockingEnabled", "shouldOverrideUrlLoading", "switchSiteView", "onShowFileChooser" -> false
            else -> null
        }
    } as WebViewEx.Callback

    private fun webView(activity: Activity) =
        WebViewEx(activity, callback(activity), AndroidJSInterface(WebViewWebEngine(BrowserTab())))

    private fun activity(): AppCompatActivity {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        return activity
    }

    /**
     * Robolectric's WebView does not take a frame from layout, so the size is set on the view directly
     */
    private fun giveSize(view: View, width: Int, height: Int) {
        View::class.java.getDeclaredField("mRight").apply { isAccessible = true }.setInt(view, width)
        View::class.java.getDeclaredField("mBottom").apply { isAccessible = true }.setInt(view, height)
        assertEquals(width, view.width)
        assertEquals(height, view.height)
    }

    @Test
    fun mixedContentUsesTheCompatibilityMode() {
        val webView = webView(activity())
        assertEquals(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE, webView.settings.mixedContentMode)
    }

    @Test
    fun fileAndContentAccessAreDisabledAndSafeBrowsingIsDeclared() {
        val activity = activity()
        val webView = webView(activity)
        assertEquals(false, webView.settings.allowFileAccess)
        assertEquals(false, webView.settings.allowContentAccess)
        val appInfo = activity.packageManager.getApplicationInfo(activity.packageName, PackageManager.GET_META_DATA)
        assertEquals(true, appInfo.metaData?.getBoolean("android.webkit.WebView.EnableSafeBrowsing"))
    }

    @Test
    fun severalFilesInTheClipDataAreAllReturned() {
        val first = Uri.parse("content://files/one")
        val second = Uri.parse("content://files/two")
        val clip = ClipData.newRawUri("files", first)
        clip.addItem(ClipData.Item(second))
        val data = Intent().apply { clipData = clip }

        assertArrayEquals(arrayOf(first, second), fileChooserResult(Activity.RESULT_OK, data))
    }

    @Test
    fun aSingleFileInTheClipDataIsReturned() {
        val uri = Uri.parse("content://files/one")
        val data = Intent().apply { clipData = ClipData.newRawUri("files", uri) }

        assertArrayEquals(arrayOf(uri), fileChooserResult(Activity.RESULT_OK, data))
    }

    @Test
    fun clipItemsWithoutAUriAreIgnored() {
        val uri = Uri.parse("content://files/one")
        val clip = ClipData.newPlainText("text", "no uri")
        clip.addItem(ClipData.Item(uri))
        val data = Intent().apply { clipData = clip }

        assertArrayEquals(arrayOf(uri), fileChooserResult(Activity.RESULT_OK, data))
    }

    @Test
    fun aCancelledChoiceReturnsNoFilesEvenWithClipData() {
        val data = Intent().apply { clipData = ClipData.newRawUri("files", Uri.parse("content://files/one")) }
        assertNull(fileChooserResult(Activity.RESULT_CANCELED, data))
    }

    @Test
    fun aDetachedViewReturnsNullThumbnail() {
        val activity = activity()
        val webView = webView(activity)
        giveSize(webView, 800, 600)
        assertEquals(false, webView.isAttachedToWindow)

        assertNull(webView.renderThumbnail(null))
    }

    @Test
    fun anAttachedViewDrawsItsThumbnail() {
        val activity = activity()
        val container = FrameLayout(activity)
        activity.setContentView(container)
        val webView = webView(activity)
        container.addView(webView, FrameLayout.LayoutParams(800, 600))
        container.layout(0, 0, 800, 600)
        giveSize(webView, 800, 600)
        assertEquals(true, webView.isAttachedToWindow)

        val thumbnail = webView.renderThumbnail(null)
        assertNotNull("attached=${webView.isAttachedToWindow} size=${webView.width}x${webView.height}", thumbnail)
        //scaled down to the maximum thumbnail height of 540
        assertEquals(720, thumbnail!!.width)
        assertEquals(540, thumbnail.height)
    }

    @Test
    fun anAttachedViewWithoutSizeHasNoThumbnail() {
        val activity = activity()
        val container = FrameLayout(activity)
        activity.setContentView(container)
        val webView = webView(activity)
        container.addView(webView, FrameLayout.LayoutParams(0, 0))
        assertEquals(true, webView.isAttachedToWindow)
        assertEquals(0, webView.width)
        assertEquals(0, webView.height)

        assertNull(webView.renderThumbnail(null))
    }

    private fun resourceRequest(
        url: String,
        isMainFrame: Boolean = false,
        headers: Map<String, String> = emptyMap(),
        onHeadersRead: (() -> Unit)? = null,
    ): WebResourceRequest = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(WebResourceRequest::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "getUrl" -> Uri.parse(url)
            "isForMainFrame" -> isMainFrame
            "getRequestHeaders" -> {
                onHeadersRead?.invoke()
                headers
            }
            else -> null
        }
    } as WebResourceRequest

    @Test
    fun shouldInterceptRequestSkipsHeadersWhenUnneededAndReadsLowercaseAccept() {
        data class Call(val url: String, val accept: String?, val isMainFrame: Boolean, val documentUrl: String?)
        val calls = ArrayList<Call>()
        var headerReads = 0
        val previous = WebEngineFactory.adBlocker
        WebEngineFactory.adBlocker = null
        try {
            val webView = webView(activity())
            val client = webView.webViewClient
            client.shouldInterceptRequest(
                webView,
                resourceRequest("https://site.com/a.js", headers = mapOf("Accept" to "*/*")) { headerReads++ },
            )
            assertEquals("headers must not be read when adBlocker is null", 0, headerReads)

            WebEngineFactory.adBlocker = object : EngineAdBlocker {
                override fun shouldBlock(
                    url: Uri,
                    type: String?,
                    acceptHeader: String?,
                    isMainFrame: Boolean,
                    documentUrl: Uri?,
                    topUrl: Uri?,
                ): Boolean {
                    calls += Call(url.toString(), acceptHeader, isMainFrame, documentUrl?.toString())
                    return false
                }

                override val blocksPages: Boolean = false
                override fun hidingStyles(documentUrl: Uri, topUrl: Uri?) = PageHidingStyles.NONE
                override fun genericHidingStyles(
                    documentUrl: Uri,
                    topUrl: Uri?,
                    classes: List<String>,
                    ids: List<String>,
                ) = ""
            }
            client.shouldInterceptRequest(
                webView,
                resourceRequest("https://site.com/", isMainFrame = true, mapOf("Accept" to "text/html")) { headerReads++ },
            )
            assertEquals("headers must not be read for main frame requests", 0, headerReads)
            for (skipped in listOf(
                "data:image/png;base64,AA==",
                "blob:https://site.com/uuid",
                "about:srcdoc",
                "javascript:void(0)",
                "file:///android_asset/a.js",
                "content://com.example/a",
            )) {
                client.shouldInterceptRequest(webView, resourceRequest(skipped) { headerReads++ })
            }
            // Non-network main-frame request must still update requestPageUrl for subsequent subresources
            client.shouldInterceptRequest(webView, resourceRequest("about:blank", isMainFrame = true) { headerReads++ })
            assertEquals("headers must not be read for non-network schemes", 0, headerReads)
            client.shouldInterceptRequest(webView, resourceRequest("https://cdn.site.com/a.png", headers = mapOf("accept" to "image/webp")) { headerReads++ })
            client.shouldInterceptRequest(
                webView,
                resourceRequest("https://cdn.site.com/b.png", headers = mapOf("Accept" to "image/avif", "accept" to "image/webp")) { headerReads++ },
            )
            assertEquals(2, headerReads)

            assertEquals(
                listOf(
                    Call("https://site.com/", null, true, "https://site.com/"),
                    Call("https://cdn.site.com/a.png", "image/webp", false, "about:blank"),
                    Call("https://cdn.site.com/b.png", "image/avif", false, "about:blank"),
                ),
                calls,
            )
        } finally {
            WebEngineFactory.adBlocker = previous
        }
    }

    @Test
    fun shouldInterceptRequestCoalescesBlockedAdPosts() {
        val blocked = ArrayList<Uri>()
        val activity = activity()
        val cb = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(WebViewEx.Callback::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getActivity" -> activity
                "onBlockedAd" -> {
                    blocked += args!![0] as Uri
                    null
                }
                "isDialogsBlockingEnabled", "shouldOverrideUrlLoading", "switchSiteView", "onShowFileChooser" -> false
                else -> null
            }
        } as WebViewEx.Callback
        val previous = WebEngineFactory.adBlocker
        WebEngineFactory.adBlocker = object : EngineAdBlocker {
            override fun shouldBlock(url: Uri, type: String?, acceptHeader: String?, isMainFrame: Boolean, documentUrl: Uri?, topUrl: Uri?) = true
            override val blocksPages: Boolean = false
            override fun hidingStyles(documentUrl: Uri, topUrl: Uri?) = PageHidingStyles.NONE
            override fun genericHidingStyles(documentUrl: Uri, topUrl: Uri?, classes: List<String>, ids: List<String>) = ""
        }
        try {
            val webView = WebViewEx(activity, cb, AndroidJSInterface(WebViewWebEngine(BrowserTab())))
            val client = webView.webViewClient
            shadowOf(Looper.getMainLooper()).idle()
            repeat(5) { i ->
                client.shouldInterceptRequest(webView, resourceRequest("https://ads.example.com/$i.js"))
            }
            shadowOf(Looper.getMainLooper()).runOneTask()
            assertEquals(5, blocked.size)
        } finally {
            WebEngineFactory.adBlocker = previous
        }
    }

    @Test
    fun renderThumbnailSkipsWhileReplacingErrorPage() {
        val activity = activity()
        val container = FrameLayout(activity)
        activity.setContentView(container)
        val webView = webView(activity)
        container.addView(webView, FrameLayout.LayoutParams(800, 600))
        container.layout(0, 0, 800, 600)
        giveSize(webView, 800, 600)

        val field = WebViewEx::class.java.getDeclaredField("replacingErrorPage").apply { isAccessible = true }
        field.setBoolean(webView, true)
        assertNull(webView.renderThumbnail(null))

        field.setBoolean(webView, false)
        assertNotNull(webView.renderThumbnail(null))
    }
}
