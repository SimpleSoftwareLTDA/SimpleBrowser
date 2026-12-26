package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.View
import android.webkit.WebSettings
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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
}
