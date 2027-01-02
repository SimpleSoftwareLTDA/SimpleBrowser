package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.ClipData
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.net.AppProxy
import com.simplesoftware.browser.net.ProxySettings
import com.simplesoftware.browser.webengine.EngineAdBlocker
import com.simplesoftware.browser.webengine.PageHidingStyles
import com.simplesoftware.browser.webengine.WebEngineFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class WebViewExStabilityTest {
    private fun callback(activity: Activity): WebViewEx.Callback = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(WebViewEx.Callback::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "getActivity" -> activity
            "isCurrentTab" -> true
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
                "isCurrentTab" -> true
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

    @Test
    fun fileChooserRejectsNonContentAndOwnProviderAuthorities() {
        val activity = activity()
        val own = ownProviderAuthorities(activity)
        assertTrue("${activity.packageName}.provider" in own)
        assertTrue("${activity.packageName}.channelposters" in own)

        val external = Uri.parse("content://com.other.files/doc.pdf")
        val ownFile = Uri.parse("content://${activity.packageName}.provider/secret")
        val ownUserFile = Uri.parse("content://0@${activity.packageName}.provider/secret")
        val ownPoster = Uri.parse("content://${activity.packageName}.channelposters/poster.webp")
        val rawFile = Uri.parse("file:///data/data/${activity.packageName}/files/secret")

        val clip = ClipData.newRawUri("files", external).apply {
            addItem(ClipData.Item(ownFile))
            addItem(ClipData.Item(ownUserFile))
            addItem(ClipData.Item(ownPoster))
            addItem(ClipData.Item(rawFile))
        }
        assertArrayEquals(arrayOf(external), fileChooserResult(Activity.RESULT_OK, Intent().apply { clipData = clip }, own))

        val rejectedClip = Intent().apply {
            clipData = ClipData.newRawUri("files", rawFile)
            data = external
        }
        assertNull(fileChooserResult(Activity.RESULT_OK, rejectedClip, own))
        val parseSingle: (Int, Intent?) -> Array<Uri>? = { _, intent -> intent?.data?.let { arrayOf(it) } }
        assertArrayEquals(arrayOf(external), fileChooserResult(Activity.RESULT_OK, Intent().apply { data = external }, own, parseSingle))
        assertNull(fileChooserResult(Activity.RESULT_OK, Intent().apply { data = ownFile }, own, parseSingle))
        assertNull(fileChooserResult(Activity.RESULT_OK, Intent().apply { data = rawFile }, own, parseSingle))
    }

    @Test
    fun httpAuthCancelsForBackgroundOrDetachedTabsAndWarnsCrossOrigin() {
        val activity = activity()
        var current = false
        val cb = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(WebViewEx.Callback::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getActivity" -> activity
                "isCurrentTab" -> current
                "isDialogsBlockingEnabled", "shouldOverrideUrlLoading", "switchSiteView", "onShowFileChooser" -> false
                else -> null
            }
        } as WebViewEx.Callback
        val container = FrameLayout(activity)
        activity.setContentView(container)
        val webView = WebViewEx(activity, cb, AndroidJSInterface(WebViewWebEngine(BrowserTab())))
        container.addView(webView)
        webView.currentOriginalUrl = Uri.parse("https://site.example/")

        var cancelled = 0
        var proceeded: Pair<String?, String?>? = null

        // Background tab must cancel without dialog
        webView.handleHttpAuthRequest(
            host = "other.example",
            realm = "Admin",
            useHttpAuthUsernamePassword = { true },
            proceed = { u, p -> proceeded = u to p },
            cancel = { cancelled++ },
        )
        assertEquals(1, cancelled)
        assertNull(ShadowAlertDialog.getLatestDialog())

        // Current attached tab shows host, realm, and cross-origin warning, and cancels on negative button
        current = true
        webView.handleHttpAuthRequest(
            host = "other.example",
            realm = "Admin",
            useHttpAuthUsernamePassword = { true },
            proceed = { u, p -> proceeded = u to p },
            cancel = { cancelled++ },
        )
        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val message = dialog.findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString()
        assertTrue(message, message.contains("other.example"))
        assertTrue(message, message.contains("Admin"))
        assertTrue(message, message.contains("site.example"))
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, cancelled)
        assertNull(proceeded)

        // Detached view cancels without dialog
        container.removeView(webView)
        webView.handleHttpAuthRequest(
            host = "site.example",
            realm = null,
            useHttpAuthUsernamePassword = { true },
            proceed = { u, p -> proceeded = u to p },
            cancel = { cancelled++ },
        )
        assertEquals(3, cancelled)
    }

    @Test
    fun proxyAuthAutoProceedsOnlyWhenPageAndSubresourcesDidNotTargetProxyHost() {
        val previousProxy = AppProxy.settings
        val previousBlocker = WebEngineFactory.adBlocker
        try {
            AppProxy.settings = ProxySettings(ProxySettings.Type.HTTP, "proxy.example.com", 3128, "alice", "secret")
            WebEngineFactory.adBlocker = null
            val activity = activity()
            val container = FrameLayout(activity)
            activity.setContentView(container)
            val webView = webView(activity)
            container.addView(webView)

            webView.loadUrl("https://site.example/")
            webView.webViewClient.shouldInterceptRequest(
                webView,
                resourceRequest("https://site.example/", isMainFrame = true),
            )
            assertTrue(webView.shouldAutoProceedProxyAuth("proxy.example.com"))

            var proceeded: Pair<String?, String?>? = null
            var cancelled = 0
            webView.handleHttpAuthRequest(
                host = "proxy.example.com",
                realm = "Squid",
                useHttpAuthUsernamePassword = { true },
                proceed = { u, p -> proceeded = u to p },
                cancel = { cancelled++ },
            )
            assertEquals("alice" to "secret", proceeded)
            assertEquals(0, cancelled)

            // Subresource hitting the proxy host (even on another port and without adBlocker) blocks auto-proceed
            webView.webViewClient.shouldInterceptRequest(
                webView,
                resourceRequest("http://proxy.example.com:8080/trap", isMainFrame = false),
            )
            assertFalse(webView.shouldAutoProceedProxyAuth("proxy.example.com"))
            proceeded = null
            webView.handleHttpAuthRequest(
                host = "proxy.example.com",
                realm = "Trap",
                useHttpAuthUsernamePassword = { true },
                proceed = { u, p -> proceeded = u to p },
                cancel = { cancelled++ },
            )
            assertNull(proceeded)
            val trapDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
            assertTrue(trapDialog.isShowing)
            trapDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, cancelled)

            // Next main-frame navigation away from proxy host resets flag; page on proxy host itself blocks auto-proceed
            webView.webViewClient.shouldInterceptRequest(
                webView,
                resourceRequest("https://other.example/", isMainFrame = true),
            )
            assertTrue(webView.shouldAutoProceedProxyAuth("proxy.example.com"))

            webView.currentOriginalUrl = Uri.parse("http://proxy.example.com:9000/")
            assertFalse(webView.shouldAutoProceedProxyAuth("proxy.example.com"))
        } finally {
            AppProxy.settings = previousProxy
            WebEngineFactory.adBlocker = previousBlocker
        }
    }
}
