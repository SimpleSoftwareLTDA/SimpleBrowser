package com.simplesoftware.browser.webengine.webview

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.PermissionRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebViewPagePermissionsTest {
    private class FakeRequest(origin: String, private vararg val res: String) : PermissionRequest() {
        private val uri = Uri.parse(origin)
        var answer: String? = null
        var grantedResources: List<String>? = null
        override fun getOrigin(): Uri = uri
        override fun getResources(): Array<String> = arrayOf(*res)
        override fun grant(resources: Array<String>) {
            check(answer == null) { "answered twice" }
            answer = "grant"; grantedResources = resources.toList()
        }
        override fun deny() {
            check(answer == null) { "answered twice" }
            answer = "deny"
        }
    }

    private class ShownDialog(val origin: String, val resources: List<String>, val onAnswer: (Boolean) -> Unit)

    private class FakeHost : WebViewPagePermissions.Host {
        val androidGranted = mutableSetOf(Manifest.permission.RECORD_AUDIO)
        val dialogs = ArrayList<ShownDialog>()
        var dismissed = 0
        var askedAndroid: List<String>? = null
        override fun hasAndroidPermission(permission: String) = permission in androidGranted
        override fun requestAndroidPermissions(permissions: Array<String>) { askedAndroid = permissions.toList() }
        override fun showDialog(origin: String, resources: Array<String>, onAnswer: (Boolean) -> Unit): (() -> Unit) {
            dialogs.add(ShownDialog(origin, resources.toList(), onAnswer))
            return { dismissed++ }
        }
    }

    private val audio = PermissionRequest.RESOURCE_AUDIO_CAPTURE
    private val video = PermissionRequest.RESOURCE_VIDEO_CAPTURE
    private val midi = PermissionRequest.RESOURCE_MIDI_SYSEX
    private lateinit var host: FakeHost
    private lateinit var permissions: WebViewPagePermissions

    @Before
    fun setUp() {
        WebViewPagePermissions.clearGrantsForTests()
        host = FakeHost()
        permissions = WebViewPagePermissions(host)
    }

    @After
    fun tearDown() = WebViewPagePermissions.clearGrantsForTests()

    @Test
    fun allowedResourceIsNotAskedAgainForTheOrigin() {
        val first = FakeRequest("https://x.com/", audio)
        permissions.onRequest(first)
        assertEquals("https://x.com/", host.dialogs.single().origin)
        host.dialogs.single().onAnswer(true)
        assertEquals("grant", first.answer)

        // another request of the page, and one of a new view of the same process (a reload)
        val second = FakeRequest("https://x.com/", audio)
        val third = FakeRequest("https://x.com/", audio)
        permissions.onRequest(second)
        WebViewPagePermissions(host).onRequest(third)
        assertEquals("grant", second.answer)
        assertEquals("grant", third.answer)
        assertEquals(1, host.dialogs.size)
    }

    @Test
    fun otherOriginsAndOtherResourcesAreAsked() {
        permissions.onRequest(FakeRequest("https://x.com/", audio))
        host.dialogs.single().onAnswer(true)

        val otherOrigin = FakeRequest("https://grok.com/", audio)
        permissions.onRequest(otherOrigin)
        assertNull(otherOrigin.answer)
        assertEquals("https://grok.com/", host.dialogs[1].origin)
        host.dialogs[1].onAnswer(false)
        assertEquals("deny", otherOrigin.answer)

        host.androidGranted.add(Manifest.permission.CAMERA)
        val more = FakeRequest("https://x.com/", audio, video)
        permissions.onRequest(more)
        assertNull(more.answer)
        assertEquals(3, host.dialogs.size)
    }

    @Test
    fun unsupportedResourcesAreDeniedWithoutDialog() {
        val request = FakeRequest("https://x.com/", midi)
        permissions.onRequest(request)
        assertEquals("deny", request.answer)
        assertTrue(host.dialogs.isEmpty())
    }

    @Test
    fun mixedRequestOnlyPromptsAndGrantsSupportedResources() {
        val request = FakeRequest("https://x.com/", audio, midi)
        permissions.onRequest(request)
        assertEquals(listOf(audio), host.dialogs.single().resources)
        host.dialogs.single().onAnswer(true)
        assertEquals("grant", request.answer)
        assertEquals(listOf(audio), request.grantedResources)
    }

    @Test
    fun mixedRequestAfterAndroidPermissionPromptOnlyGrantsSupportedResources() {
        host.androidGranted.clear()
        val request = FakeRequest("https://x.com/", audio, midi)
        permissions.onRequest(request)
        assertEquals(listOf(audio), host.dialogs.single().resources)
        host.dialogs.single().onAnswer(true)
        host.androidGranted.add(Manifest.permission.RECORD_AUDIO)
        permissions.onAndroidPermissionsResult(
            arrayOf(Manifest.permission.RECORD_AUDIO),
            intArrayOf(PackageManager.PERMISSION_GRANTED)
        )
        assertEquals("grant", request.answer)
        assertEquals(listOf(audio), request.grantedResources)
    }

    @Test
    fun deniedIsAskedAgain() {
        permissions.onRequest(FakeRequest("https://x.com/", audio))
        host.dialogs.single().onAnswer(false)
        permissions.onRequest(FakeRequest("https://x.com/", audio))
        assertEquals(2, host.dialogs.size)
    }

    @Test
    fun requestsWhileADialogIsShownWaitAndAreAnsweredByIt() {
        val first = FakeRequest("https://x.com/", audio)
        val second = FakeRequest("https://x.com/", audio)
        permissions.onRequest(first)
        permissions.onRequest(second)
        assertEquals(1, host.dialogs.size)

        host.dialogs.single().onAnswer(true)
        assertEquals("grant", first.answer)
        assertEquals("grant", second.answer)
        assertEquals(1, host.dialogs.size)
    }

    @Test
    fun waitingRequestOfAnotherOriginGetsItsOwnDialog() {
        val first = FakeRequest("https://x.com/", audio)
        val second = FakeRequest("https://grok.com/", audio)
        permissions.onRequest(first)
        permissions.onRequest(second)
        host.dialogs[0].onAnswer(false)
        assertEquals("deny", first.answer)
        assertEquals(2, host.dialogs.size)
        host.dialogs[1].onAnswer(true)
        assertEquals("grant", second.answer)
    }

    @Test
    fun cancelledRequestClosesItsDialogAndShowsTheNext() {
        val first = FakeRequest("https://x.com/", audio)
        val second = FakeRequest("https://grok.com/", audio)
        val third = FakeRequest("https://example.com/", audio)
        permissions.onRequest(first)
        permissions.onRequest(second)
        permissions.onRequest(third)

        permissions.onRequestCanceled(second)
        permissions.onRequestCanceled(first)
        assertEquals(1, host.dismissed)
        assertEquals(2, host.dialogs.size)
        host.dialogs[1].onAnswer(true)
        assertEquals("grant", third.answer)
        assertNull(first.answer)
        assertNull(second.answer)
    }

    @Test
    fun clearPendingDismissesActiveDialogAndDropsQueuedRequests() {
        val first = FakeRequest("https://x.com/", audio)
        val second = FakeRequest("https://grok.com/", audio)
        permissions.onRequest(first)
        permissions.onRequest(second)

        permissions.clearPending()
        assertEquals(1, host.dismissed)
        assertEquals(1, host.dialogs.size)
        assertNull(first.answer)
        assertNull(second.answer)

        // late answer to dismissed dialog is ignored
        host.dialogs[0].onAnswer(true)
        assertNull(first.answer)
        assertNull(second.answer)
    }

    @Test
    fun grantedAndClearGrantsForHostScopeToHostAndSubdomains() {
        host.androidGranted.add(Manifest.permission.CAMERA)
        permissions.onRequest(FakeRequest("https://app.example.com/", audio))
        host.dialogs.last().onAnswer(true)
        permissions.onRequest(FakeRequest("https://other.org/", video))
        host.dialogs.last().onAnswer(true)

        assertEquals(setOf(audio), WebViewPagePermissions.grantedResourcesForHost("example.com"))
        assertEquals(setOf(video), WebViewPagePermissions.grantedResourcesForHost("other.org"))

        WebViewPagePermissions.clearGrantsForHost("example.com")
        assertTrue(WebViewPagePermissions.grantedResourcesForHost("example.com").isEmpty())
        assertEquals(setOf(video), WebViewPagePermissions.grantedResourcesForHost("other.org"))

        // revoked host must prompt again
        permissions.onRequest(FakeRequest("https://app.example.com/", audio))
        assertEquals(3, host.dialogs.size)
    }

    @Test
    fun missingAndroidPermissionIsRequestedAndItsResultAnswers() {
        host.androidGranted.clear()
        val request = FakeRequest("https://x.com/", audio)
        permissions.onRequest(request)
        host.dialogs.single().onAnswer(true)
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), host.askedAndroid)
        assertNull(request.answer)

        host.androidGranted.add(Manifest.permission.RECORD_AUDIO)
        permissions.onAndroidPermissionsResult(arrayOf(Manifest.permission.RECORD_AUDIO),
            intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals("grant", request.answer)
        assertEquals(listOf(audio), request.grantedResources)

        permissions.onRequest(FakeRequest("https://x.com/", audio))
        assertEquals(1, host.dialogs.size)
    }

    @Test
    fun refusedAndroidPermissionDeniesAndIsNotRemembered() {
        host.androidGranted.clear()
        val request = FakeRequest("https://x.com/", audio)
        permissions.onRequest(request)
        host.dialogs.single().onAnswer(true)
        permissions.onAndroidPermissionsResult(arrayOf(Manifest.permission.RECORD_AUDIO),
            intArrayOf(PackageManager.PERMISSION_DENIED))
        assertEquals("deny", request.answer)

        permissions.onRequest(FakeRequest("https://x.com/", audio))
        assertEquals(2, host.dialogs.size)
    }

    @Test
    fun rememberedResourceIsAskedAgainWhenTheAndroidPermissionWasRevoked() {
        permissions.onRequest(FakeRequest("https://x.com/", audio))
        host.dialogs.single().onAnswer(true)
        host.androidGranted.clear()
        val again = FakeRequest("https://x.com/", audio)
        permissions.onRequest(again)
        assertNull(again.answer)
        assertEquals(2, host.dialogs.size)
    }
}
