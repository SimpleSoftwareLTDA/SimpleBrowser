package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** A WebView that reports client hints as supported but throws when they are read, as on Fire OS */
@Implements(WebViewFeature::class)
class SupportedUserAgentMetadataShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun isFeatureSupported(feature: String): Boolean = feature == WebViewFeature.USER_AGENT_METADATA
    }
}

@Implements(WebSettingsCompat::class)
class ThrowingUserAgentMetadataShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun getUserAgentMetadata(settings: WebSettings): UserAgentMetadata =
            throw UnsupportedOperationException("client hints unavailable")

        @JvmStatic
        @Implementation
        fun setUserAgentMetadata(settings: WebSettings, metadata: UserAgentMetadata) {
            metadataSets++
        }

        var metadataSets = 0
    }
}

@RunWith(RobolectricTestRunner::class)
class DesktopViewMetadataTest {
    private fun withWebView(block: (WebView) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            block(WebView(controller.get()))
        } finally {
            controller.close()
        }
    }

    @Test
    @Config(shadows = [SupportedUserAgentMetadataShadow::class, ThrowingUserAgentMetadataShadow::class])
    fun desktopViewStillAppliesWhenTheClientHintsCanNotBeRead() {
        withWebView { webView ->
            assertTrue(WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA))
            val systemUserAgent = webView.settings.userAgentString
            val desktopView = DesktopView(webView)

            desktopView.apply(desktop = true, userAgent = null)

            val desktopUserAgent = webView.settings.userAgentString
            assertNotEquals(systemUserAgent, desktopUserAgent)
            assertEquals(0, ThrowingUserAgentMetadataShadow.metadataSets)

            desktopView.apply(desktop = false, userAgent = null)
            assertEquals(systemUserAgent, webView.settings.userAgentString)
        }
    }

    @Test
    @Config(shadows = [SupportedUserAgentMetadataShadow::class, ThrowingUserAgentMetadataShadow::class])
    fun aUserAgentChosenByTheUserIsKeptWhenTheClientHintsCanNotBeRead() {
        withWebView { webView ->
            DesktopView(webView).apply(desktop = true, userAgent = "CustomAgent/1.0")
            assertEquals("CustomAgent/1.0", webView.settings.userAgentString)
        }
    }

    @Test
    fun desktopViewAppliesWhenTheClientHintsAreNotSupported() {
        withWebView { webView ->
            val systemUserAgent = webView.settings.userAgentString
            val desktopView = DesktopView(webView)
            desktopView.apply(desktop = true, userAgent = null)
            assertNotEquals(systemUserAgent, webView.settings.userAgentString)
            desktopView.apply(desktop = false, userAgent = null)
            assertEquals(systemUserAgent, webView.settings.userAgentString)
        }
    }
}
