package com.simplesoftware.browser.webengine.webview

import android.Manifest
import android.content.pm.PackageManager
import android.webkit.GeolocationPermissions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebViewGeoPermissionsTest {
    private class RecordingCallback : GeolocationPermissions.Callback {
        var result: Triple<String?, Boolean, Boolean>? = null
        var calls = 0

        override fun invoke(origin: String?, allow: Boolean, retain: Boolean) {
            calls++
            result = Triple(origin, allow, retain)
        }
    }

    private class ShownDialog(val origin: String, val onAnswer: (Boolean) -> Unit)

    private class FakeHost : WebViewGeoPermissions.Host {
        val androidGranted = mutableSetOf(Manifest.permission.ACCESS_COARSE_LOCATION)
        val dialogs = ArrayList<ShownDialog>()
        var dismissed = 0
        var askedAndroid: List<String>? = null

        override fun hasAndroidPermission(permission: String): Boolean = permission in androidGranted
        override fun requestAndroidPermissions(permissions: Array<String>) {
            askedAndroid = permissions.toList()
        }

        override fun showDialog(origin: String, onAnswer: (Boolean) -> Unit): (() -> Unit) {
            dialogs.add(ShownDialog(origin, onAnswer))
            return { dismissed++ }
        }
    }

    private lateinit var host: FakeHost
    private lateinit var permissions: WebViewGeoPermissions

    @Before
    fun setUp() {
        WebViewGeoPermissions.clearGrantsForTests()
        host = FakeHost()
        permissions = WebViewGeoPermissions(host)
    }

    @After
    fun tearDown() = WebViewGeoPermissions.clearGrantsForTests()

    @Test
    fun concurrentRequestsQueueFifoWithoutOverwritingCallbacks() {
        val first = RecordingCallback()
        val second = RecordingCallback()
        val third = RecordingCallback()

        permissions.onRequest("https://a.example/", first)
        permissions.onRequest("https://b.example/", second)
        permissions.onRequest("https://c.example/", third)

        assertEquals(1, host.dialogs.size)
        assertEquals("https://a.example/", host.dialogs[0].origin)

        host.dialogs[0].onAnswer(true)
        assertEquals(Triple("https://a.example/", true, false), first.result)
        assertEquals(2, host.dialogs.size)
        assertEquals("https://b.example/", host.dialogs[1].origin)

        host.dialogs[1].onAnswer(false)
        assertEquals(Triple("https://b.example/", false, false), second.result)
        assertEquals(3, host.dialogs.size)
        assertEquals("https://c.example/", host.dialogs[2].origin)

        host.dialogs[2].onAnswer(true)
        assertEquals(Triple("https://c.example/", true, false), third.result)
    }

    @Test
    fun allowedOriginIsRememberedWithRetainFalseAndScopedByHost() {
        val first = RecordingCallback()
        permissions.onRequest("https://maps.example.com/", first)
        host.dialogs.single().onAnswer(true)
        assertEquals(Triple("https://maps.example.com/", true, false), first.result)

        val second = RecordingCallback()
        permissions.onRequest("https://maps.example.com/", second)
        assertEquals(Triple("https://maps.example.com/", true, false), second.result)
        assertEquals(1, host.dialogs.size)

        assertEquals(setOf("https://maps.example.com/"), WebViewGeoPermissions.grantedForHost("example.com"))
        assertTrue(WebViewGeoPermissions.grantedForHost("other.com").isEmpty())

        val cleared = WebViewGeoPermissions.clearGrantsForHost("example.com")
        assertEquals(setOf("https://maps.example.com/"), cleared)
        assertTrue(WebViewGeoPermissions.grantedForHost("example.com").isEmpty())

        val third = RecordingCallback()
        permissions.onRequest("https://maps.example.com/", third)
        assertNull(third.result)
        assertEquals(2, host.dialogs.size)
    }

    @Test
    fun clearGrantsDropsAllRememberedOrigins() {
        permissions.onRequest("https://a.example/", RecordingCallback())
        host.dialogs.last().onAnswer(true)
        permissions.onRequest("https://b.example/", RecordingCallback())
        host.dialogs.last().onAnswer(true)

        WebViewGeoPermissions.clearGrants()
        assertTrue(WebViewGeoPermissions.grantedForHost("a.example").isEmpty())
        assertTrue(WebViewGeoPermissions.grantedForHost("b.example").isEmpty())
    }

    @Test
    fun clearPendingDismissesActiveDialogAndDropsQueue() {
        val first = RecordingCallback()
        val second = RecordingCallback()
        permissions.onRequest("https://a.example/", first)
        permissions.onRequest("https://b.example/", second)

        permissions.clearPending()
        assertEquals(1, host.dismissed)
        assertEquals(1, host.dialogs.size)
        assertNull(first.result)
        assertNull(second.result)

        // Late answer is ignored
        host.dialogs[0].onAnswer(true)
        assertEquals(0, first.calls)
        assertEquals(0, second.calls)
    }

    @Test
    fun hidePromptDismissesCurrentDialogAndAdvancesQueue() {
        val first = RecordingCallback()
        val second = RecordingCallback()
        permissions.onRequest("https://a.example/", first)
        permissions.onRequest("https://b.example/", second)

        permissions.onHidePrompt()
        assertEquals(1, host.dismissed)
        assertEquals(2, host.dialogs.size)
        assertEquals("https://b.example/", host.dialogs[1].origin)

        host.dialogs[1].onAnswer(true)
        assertEquals(Triple("https://b.example/", true, false), second.result)
    }

    @Test
    fun missingAndroidPermissionPromptsAndUsesResultWithRetainFalse() {
        host.androidGranted.clear()
        val callback = RecordingCallback()
        permissions.onRequest("https://geo.example/", callback)
        host.dialogs.single().onAnswer(true)
        assertEquals(listOf(Manifest.permission.ACCESS_COARSE_LOCATION), host.askedAndroid)
        assertNull(callback.result)

        host.androidGranted.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        permissions.onAndroidPermissionsResult(
            arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION),
            intArrayOf(PackageManager.PERMISSION_GRANTED),
        )
        assertEquals(Triple("https://geo.example/", true, false), callback.result)
    }

    @Test
    fun blankOriginIsPromptedButNotRemembered() {
        val first = RecordingCallback()
        permissions.onRequest("", first)
        host.dialogs.single().onAnswer(true)
        assertEquals(Triple("", true, false), first.result)

        val second = RecordingCallback()
        permissions.onRequest("", second)
        assertNull(second.result)
        assertEquals(2, host.dialogs.size)
    }
}
