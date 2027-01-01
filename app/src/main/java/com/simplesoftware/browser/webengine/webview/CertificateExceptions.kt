package com.simplesoftware.browser.webengine.webview

import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import androidx.annotation.MainThread
import java.util.UUID

/**
 * What the user accepted on the certificate warning: one certificate for one host, for the load that follows.
 * Every page can call the JavaScript bridge, so "Continue" proves with a token that it comes from the warning that
 * was shown last: only the document of that warning has it.
 */
@MainThread
internal class CertificateExceptions {
    private class Refused(val host: String, val certificate: SslCertificate)

    private var token: String? = null
    private var warned: Refused? = null
    private var accepted: Refused? = null

    /** The warning of the [error] is about to be shown. @return the token for its document */
    fun onWarning(error: SslError?): String {
        accepted = null
        val host = hostOf(error?.url)
        val certificate = error?.certificate
        warned = if (host != null && certificate != null) Refused(host, certificate) else null
        return UUID.randomUUID().toString().also { token = it }
    }

    /** "Continue" was pressed. @return false if the [token] is not the one of the last warning, or was used */
    fun accept(token: String?): Boolean {
        if (token == null || token != this.token) return false
        this.token = null
        accepted = warned
        warned = null
        return accepted != null
    }

    /** Whether the user accepted the certificate of the [error] for its host; true only once */
    fun consume(error: SslError): Boolean {
        val exception = accepted ?: return false
        if (hostOf(error.url) != exception.host ||
            !WebViewEx.certificatesEqual(exception.certificate, error.certificate)) return false
        accepted = null
        return true
    }

    /** A load of the [url] starts: what was accepted for another host ends */
    fun onLoad(url: String?) {
        if (accepted != null && hostOf(url) != accepted?.host) accepted = null
    }

    private fun hostOf(url: String?): String? = url?.let { Uri.parse(it).host }?.lowercase()?.takeIf { it.isNotEmpty() }
}
