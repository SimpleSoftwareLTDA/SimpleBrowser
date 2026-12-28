package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.simplesoftware.browser.webengine.SiteView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** A WebView that reports client hints and document start scripts as supported, as a current WebView does */
@Implements(WebViewFeature::class)
class SupportedUserAgentMetadataShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun isFeatureSupported(feature: String): Boolean =
            feature == WebViewFeature.USER_AGENT_METADATA || feature == WebViewFeature.DOCUMENT_START_SCRIPT
    }
}

/** A WebView that reports no optional feature as supported */
@Implements(WebViewFeature::class)
class UnsupportedWebViewFeaturesShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun isFeatureSupported(feature: String): Boolean = false
    }
}

/** A WebView that throws when the client hints are read, as on Fire OS */
@Implements(WebSettingsCompat::class)
class ThrowingUserAgentMetadataShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun getUserAgentMetadata(settings: WebSettings): UserAgentMetadata {
            metadataReads++
            throw UnsupportedOperationException("client hints unavailable")
        }

        @JvmStatic
        @Implementation
        fun setUserAgentMetadata(settings: WebSettings, metadata: UserAgentMetadata) {
            metadataSets++
        }

        var metadataReads = 0
        var metadataSets = 0
    }
}

/** Records the document start scripts added to and removed from the WebView */
@Implements(WebViewCompat::class)
class RecordingDocumentStartScriptShadow {
    class Handler : ScriptHandler {
        var removed = false
        override fun remove() {
            removed = true
        }
    }

    companion object {
        val added = ArrayList<Handler>()

        @JvmStatic
        @Implementation
        fun addDocumentStartJavaScript(webView: WebView, script: String, allowedOriginRules: Set<String>): ScriptHandler =
            Handler().also { added += it }
    }
}

@RunWith(RobolectricTestRunner::class)
class DesktopViewMetadataTest {
    private fun withWebView(block: (WebView) -> Unit) {
        ThrowingUserAgentMetadataShadow.metadataReads = 0
        ThrowingUserAgentMetadataShadow.metadataSets = 0
        RecordingDocumentStartScriptShadow.added.clear()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            block(WebView(controller.get()))
        } finally {
            controller.close()
        }
    }

    @Test
    @Config(
        shadows = [
            SupportedUserAgentMetadataShadow::class,
            ThrowingUserAgentMetadataShadow::class,
            RecordingDocumentStartScriptShadow::class,
        ]
    )
    fun desktopViewStillAppliesWhenTheClientHintsCanNotBeRead() {
        withWebView { webView ->
            assertTrue(WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA))
            val systemUserAgent = webView.settings.userAgentString
            val siteView = SiteViewUserAgent(webView)

            siteView.apply(SiteView.DESKTOP, userAgent = null)

            val desktopUserAgent = webView.settings.userAgentString
            assertNotEquals(systemUserAgent, desktopUserAgent)
            assertEquals(0, ThrowingUserAgentMetadataShadow.metadataSets)
            //the wide viewport script of the desktop view is still registered
            assertEquals(1, RecordingDocumentStartScriptShadow.added.size)
            assertFalse(RecordingDocumentStartScriptShadow.added[0].removed)

            siteView.apply(SiteView.MOBILE, userAgent = null)
            assertEquals(systemUserAgent, webView.settings.userAgentString)
            assertTrue(RecordingDocumentStartScriptShadow.added[0].removed)
        }
    }

    @Test
    @Config(
        shadows = [
            SupportedUserAgentMetadataShadow::class,
            ThrowingUserAgentMetadataShadow::class,
            RecordingDocumentStartScriptShadow::class,
        ]
    )
    fun aFailedReadOfTheClientHintsIsNotRetried() {
        withWebView { webView ->
            val siteView = SiteViewUserAgent(webView)

            siteView.apply(SiteView.DESKTOP, userAgent = null)
            assertEquals(1, ThrowingUserAgentMetadataShadow.metadataReads)

            siteView.apply(SiteView.MOBILE, userAgent = null)
            siteView.apply(SiteView.DESKTOP, userAgent = null)
            assertEquals(1, ThrowingUserAgentMetadataShadow.metadataReads)
            assertEquals(0, ThrowingUserAgentMetadataShadow.metadataSets)
        }
    }

    @Test
    @Config(
        shadows = [
            SupportedUserAgentMetadataShadow::class,
            ThrowingUserAgentMetadataShadow::class,
            RecordingDocumentStartScriptShadow::class,
        ]
    )
    fun aUserAgentChosenByTheUserIsKeptWhenTheClientHintsCanNotBeRead() {
        withWebView { webView ->
            SiteViewUserAgent(webView).apply(SiteView.DESKTOP, userAgent = "CustomAgent/1.0")
            assertEquals("CustomAgent/1.0", webView.settings.userAgentString)
        }
    }

    @Test
    @Config(shadows = [UnsupportedWebViewFeaturesShadow::class, ThrowingUserAgentMetadataShadow::class])
    fun desktopViewAppliesWhenTheClientHintsAreNotSupported() {
        withWebView { webView ->
            assertFalse(WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA))
            val systemUserAgent = webView.settings.userAgentString
            val siteView = SiteViewUserAgent(webView)
            siteView.apply(SiteView.DESKTOP, userAgent = null)
            assertNotEquals(systemUserAgent, webView.settings.userAgentString)
            siteView.apply(SiteView.MOBILE, userAgent = null)
            assertEquals(systemUserAgent, webView.settings.userAgentString)
            //an unsupported feature is never read
            assertEquals(0, ThrowingUserAgentMetadataShadow.metadataReads)
        }
    }

    @Test
    @Config(
        shadows = [
            SupportedUserAgentMetadataShadow::class,
            ThrowingUserAgentMetadataShadow::class,
            RecordingDocumentStartScriptShadow::class,
        ]
    )
    fun tabletViewStillAppliesWhenTheClientHintsCanNotBeRead() {
        withWebView { webView ->
            val systemUserAgent = webView.settings.userAgentString
            val siteView = SiteViewUserAgent(webView)

            siteView.apply(SiteView.TABLET, userAgent = null)

            val tabletUserAgent = webView.settings.userAgentString
            assertNotEquals(systemUserAgent, tabletUserAgent)
            //Robolectric's default User-Agent is often not Chromium, so the tablet view may keep that
            //string with only the phone and WebView signs removed
            assertEquals(TabletUserAgent.from(WebSettings.getDefaultUserAgent(webView.context)), tabletUserAgent)
            assertFalse(tabletUserAgent!!.contains("Mobile"))
            assertFalse(tabletUserAgent.contains("; wv"))
            assertFalse(tabletUserAgent.contains("X11"))
            assertEquals(0, ThrowingUserAgentMetadataShadow.metadataSets)
            //the wide viewport of the tablet view is the one of the desktop view
            assertEquals(1, RecordingDocumentStartScriptShadow.added.size)
            assertFalse(RecordingDocumentStartScriptShadow.added[0].removed)

            siteView.apply(SiteView.MOBILE, userAgent = null)
            assertEquals(systemUserAgent, webView.settings.userAgentString)
            assertTrue(RecordingDocumentStartScriptShadow.added[0].removed)
        }
    }

    @Test
    @Config(
        shadows = [
            SupportedUserAgentMetadataShadow::class,
            ThrowingUserAgentMetadataShadow::class,
            RecordingDocumentStartScriptShadow::class,
        ]
    )
    fun switchingDesktopAndTabletReusesViewportScriptAndWideScreensSkipIt() {
        withWebView { webView ->
            webView.resources.configuration.screenWidthDp = 480
            val siteView = SiteViewUserAgent(webView)
            siteView.apply(SiteView.DESKTOP, userAgent = null)
            siteView.apply(SiteView.TABLET, userAgent = null)
            assertEquals(1, RecordingDocumentStartScriptShadow.added.size)
            assertFalse(RecordingDocumentStartScriptShadow.added[0].removed)

            siteView.apply(SiteView.MOBILE, userAgent = null)
            assertTrue(RecordingDocumentStartScriptShadow.added[0].removed)

            webView.resources.configuration.screenWidthDp = 960
            siteView.apply(SiteView.DESKTOP, userAgent = null)
            assertEquals(1, RecordingDocumentStartScriptShadow.added.size)
        }
        assertTrue(SiteViewUserAgent.WIDE_VIEWPORT_SCRIPT.contains("window !== window.top"))
        assertFalse(SiteViewUserAgent.WIDE_VIEWPORT_SCRIPT.contains("observe(document.head"))
    }
}
