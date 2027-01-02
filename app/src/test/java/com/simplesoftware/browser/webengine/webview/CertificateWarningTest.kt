package com.simplesoftware.browser.webengine.webview

import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Looper
import android.webkit.SslErrorHandler
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.webengine.WebEngineCallbacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** Only the user, on the warning itself, accepts a bad certificate, and only for the host of the warning */
@RunWith(RobolectricTestRunner::class)
class CertificateWarningTest {
    private lateinit var webView: WebViewEx
    private val client get() = shadowOf(webView).webViewClient
    private val certificate = certificate(FIRST)
    private val otherCertificate = certificate(SECOND)

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        val callback = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WebViewEx.Callback::class.java)) { _, method, _ ->
            when (method.name) {
                "getActivity" -> activity
                "isCurrentTab" -> true
                "shouldOverrideUrlLoading", "switchSiteView" -> false
                else -> null
            }
        } as WebViewEx.Callback
        webView = WebViewEx(activity, callback, AndroidJSInterface(WebViewWebEngine(BrowserTab())))
    }

    private fun certificate(pem: String) = CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate

    /** @return whether the browser went on with the certificate */
    private fun sslError(url: String, certificate: X509Certificate = this.certificate): Boolean {
        val handler = Shadow.newInstanceOf(SslErrorHandler::class.java)
        client.onReceivedSslError(webView, handler, SslError(SslError.SSL_UNTRUSTED, SslCertificate(certificate), url))
        return shadowOf(handler).wasProceedCalled()
    }

    /** Opens the [url], whose certificate is bad. @return the token of the warning shown */
    private fun openWarning(url: String): String {
        webView.loadUrl(url)
        assertFalse(sslError(url))
        client.onPageStarted(webView, "file:///android_asset/", null)
        val page = shadowOf(webView).lastLoadDataWithBaseURL.data
        return Regex("data-token=\"([^\"]+)\"").find(page)!!.groupValues[1]
    }

    private fun accept(token: String?) = webView.certificateExceptions.accept(token)

    @Test
    fun continueOnTheWarningOpensThePage() {
        assertTrue(accept(openWarning(BANK)))
        webView.loadUrl(BANK)
        assertTrue(sslError(BANK))
        //once: the next error asks the user again
        assertFalse(sslError(BANK))
    }

    @Test
    fun aPageWithoutTheTokenOfTheWarningAcceptsNothing() {
        openWarning(BANK)
        assertFalse(accept(null))
        assertFalse(accept(""))
        assertFalse(accept("guess"))
        webView.loadUrl(BANK)
        assertFalse(sslError(BANK))
    }

    @Test
    fun aTokenWorksOnceAndOnlyForTheLastWarning() {
        val first = openWarning(BANK)
        val second = openWarning(BANK)
        assertNotEquals(first, second)
        assertFalse(accept(first))
        assertTrue(accept(second))
        assertFalse(accept(second))
    }

    @Test
    fun anotherHostWithTheSameCertificateIsNotAccepted() {
        assertTrue(accept(openWarning("https://harmless.example/")))
        assertFalse(sslError(BANK))
    }

    @Test
    fun anotherCertificateOfTheHostIsNotAccepted() {
        assertTrue(accept(openWarning(BANK)))
        webView.loadUrl(BANK)
        assertFalse(sslError(BANK, otherCertificate))
    }

    /** The page loaded without an error (WebView remembers the answer), so nothing used what was accepted */
    @Test
    fun whatWasAcceptedEndsWhenAnotherSiteOpens() {
        assertTrue(accept(openWarning(BANK)))
        webView.loadUrl(BANK)
        client.onPageStarted(webView, BANK, null)
        client.onPageStarted(webView, "http://evil.example/", null)
        assertFalse(sslError(BANK))
    }

    @Test
    fun reloadWithSslTrustRejectsBadTokenEvenOnFileScheme() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        val tab = BrowserTab(url = BANK)
        val engine = WebViewWebEngine(tab)
        val loaded = ArrayList<String>()
        val view = WebViewEx(activity, Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WebViewEx.Callback::class.java)) { _, method, _ ->
            when (method.name) {
                "getActivity" -> activity
                "isCurrentTab" -> true
                "shouldOverrideUrlLoading", "switchSiteView" -> false
                else -> null
            }
        } as WebViewEx.Callback, AndroidJSInterface(engine))
        view.currentOriginalUrl = Uri.parse("file:///android_asset/")
        val webViewField = WebViewWebEngine::class.java.getDeclaredField("webView").apply { isAccessible = true }
        webViewField.set(engine, view)
        engine.callback = WebEngineCallbacks(
            events = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(com.simplesoftware.browser.webengine.TabEngineEvents::class.java)) { _, method, args ->
                if (method.name == "shouldOverrideUrlLoading") {
                    loaded += args[0] as String
                    true
                } else null
            } as com.simplesoftware.browser.webengine.TabEngineEvents,
            policies = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(com.simplesoftware.browser.webengine.EnginePolicies::class.java)) { _, _, _ -> null } as com.simplesoftware.browser.webengine.EnginePolicies,
            uiHost = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(com.simplesoftware.browser.webengine.EngineUiHost::class.java)) { _, method, _ ->
                if (method.name == "getActivity") activity else null
            } as com.simplesoftware.browser.webengine.EngineUiHost,
        )

        val jsInterface = AndroidJSInterface(engine)
        jsInterface.reloadWithSslTrust(null)
        jsInterface.reloadWithSslTrust("forged")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(loaded.isEmpty())
    }

    private companion object {
        const val BANK = "https://bank.example/"
        const val FIRST = """-----BEGIN CERTIFICATE-----
MIIBVTCB/KADAgECAhQu9Ubj7b7uZvksLe8q3DsbVjbTuTAKBggqhkjOPQQDAjAQ
MQ4wDAYDVQQDDAV0ZXN0MTAgFw0yNzAxMDEyMzIyNTdaGA8yMTI2MTIwODIzMjI1
N1owEDEOMAwGA1UEAwwFdGVzdDEwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAATL
2XTNOUCDx/LEHKc53gAucL/MDpvMhMFE7R8OyKTjb0HfOL5K7DKAq5IuyNgs47zM
HTfmzwg8TNdzZqdzY0OgozIwMDAdBgNVHQ4EFgQUAYAAMKe8QpcygFyTAamae02z
P44wDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjOPQQDAgNIADBFAiAP9NsXYtaOfZRv
RjUXKP/FtBeUPqDcSnnK6CA5Nr222QIhAIPqPUK7YvxQirqlQJ1Tm8xTJi/im91y
FNwEJCdickBR
-----END CERTIFICATE-----"""
        const val SECOND = """-----BEGIN CERTIFICATE-----
MIIBVTCB/KADAgECAhQrpF1XBXbw144Jf0h2eVT/0lfu+DAKBggqhkjOPQQDAjAQ
MQ4wDAYDVQQDDAV0ZXN0MjAgFw0yNzAxMDEyMzIyNTdaGA8yMTI2MTIwODIzMjI1
N1owEDEOMAwGA1UEAwwFdGVzdDIwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAATm
7HuBN7PughvvupELPt1/8q0UPOen5RurfIGTKNH0zSy/E0mN5YUJ1S+s+8on1aO5
R+gLkgox2eV8Flu+wA2SozIwMDAdBgNVHQ4EFgQUxOvfWAZmWS1MhrudbTwzRQkG
7XQwDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjOPQQDAgNIADBFAiEA9TFdA/f0/Vzu
cwMyVx8BKvr/hTxtzcHrNMmWqX9k7x8CIFVdZix0MqnN/eNzM5/3E8I1Cw/SX6p5
WGwDXpns8cW/
-----END CERTIFICATE-----"""
    }
}
