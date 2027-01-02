package com.simplesoftware.browser.webengine.webview

import android.Manifest
import android.content.DialogInterface
import android.os.Looper
import android.webkit.GeolocationPermissions
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class WebViewExPermissionsTest {
    @Before
    fun setUp() = WebViewGeoPermissions.clearGrantsForTests()

    @After
    fun tearDown() = WebViewGeoPermissions.clearGrantsForTests()

    @Test
    fun emptyGrantResultsOnGeolocationPermissionDoesNotCrashAndDeniesCallback() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        shadowOf(activity.application).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)

        val requestedPermissions = ArrayList<Pair<List<String>, Boolean>>()
        val callback = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(WebViewEx.Callback::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getActivity" -> activity
                "isCurrentTab" -> true
                "requestPermissions" -> {
                    @Suppress("UNCHECKED_CAST")
                    requestedPermissions += (args[0] as Array<String>).toList() to (args[1] as Boolean)
                    null
                }
                "isDialogsBlockingEnabled", "shouldOverrideUrlLoading", "switchSiteView", "onShowFileChooser" -> false
                else -> null
            }
        } as WebViewEx.Callback

        val webView = WebViewEx(activity, callback, AndroidJSInterface(WebViewWebEngine(BrowserTab())))
        var callbackResult: Triple<String?, Boolean, Boolean>? = null
        val geoCallback = GeolocationPermissions.Callback { origin, allow, retain ->
            callbackResult = Triple(origin, allow, retain)
        }

        webView.webChromeClient?.onGeolocationPermissionsShowPrompt("https://example.com", geoCallback)
        val dialog = ShadowAlertDialog.getLatestDialog() as? AlertDialog
        assertNotNull(dialog)
        assertTrue(dialog!!.findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString().contains("https://example.com"))
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(listOf(Manifest.permission.ACCESS_COARSE_LOCATION) to true), requestedPermissions)

        // System-interrupted permission prompts deliver empty grantResults
        webView.onPermissionsResult(emptyArray(), IntArray(0), typeGeo = true)

        assertEquals(Triple("https://example.com", false, false), callbackResult)
        assertFalse(dialog.isShowing)
    }

    @Test
    fun hidePromptClearsStateWithoutCrashingOnLatePermissionResult() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        val callback = Proxy.newProxyInstance(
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

        val webView = WebViewEx(activity, callback, AndroidJSInterface(WebViewWebEngine(BrowserTab())))
        val geoCallback = GeolocationPermissions.Callback { _, _, _ -> }

        webView.webChromeClient?.onGeolocationPermissionsShowPrompt("https://example.com", geoCallback)
        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        webView.webChromeClient?.onGeolocationPermissionsHidePrompt()
        assertFalse(dialog.isShowing)
        webView.onPermissionsResult(emptyArray(), IntArray(0), typeGeo = true)
    }
}
