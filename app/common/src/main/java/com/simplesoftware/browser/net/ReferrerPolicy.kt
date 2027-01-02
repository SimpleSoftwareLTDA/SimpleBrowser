package com.simplesoftware.browser.net

import java.net.MalformedURLException
import java.net.URL

/**
 * Computes `Referer` headers and sanitized URIs under `strict-origin-when-cross-origin`, and checks
 * strict host equality without a Public Suffix List.
 */
object ReferrerPolicy {
    private data class ParsedUrl(
        val scheme: String,
        val host: String,
        val explicitPort: Int,
        val path: String,
        val query: String?,
    ) {
        val defaultPort: Int get() = if (scheme == "https") 443 else 80
        val effectivePort: Int get() = if (explicitPort != -1) explicitPort else defaultPort

        private fun appendOrigin(out: StringBuilder) {
            out.append(scheme).append("://").append(host)
            if (effectivePort != defaultPort) {
                out.append(':').append(effectivePort)
            }
        }

        fun origin(): String = buildString {
            appendOrigin(this)
            append('/')
        }

        fun withoutFragmentAndUserInfo(ensureLeadingSlash: Boolean): String = buildString {
            appendOrigin(this)
            if (ensureLeadingSlash && path.isEmpty()) {
                append('/')
            } else {
                append(path)
            }
            if (query != null) {
                append('?').append(query)
            }
        }

        fun isSameOrigin(other: ParsedUrl): Boolean =
            scheme == other.scheme && host == other.host && effectivePort == other.effectivePort
    }

    private fun parseHttpUrl(raw: String?): ParsedUrl? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = try {
            URL(trimmed)
        } catch (_: MalformedURLException) {
            return null
        }
        val scheme = url.protocol.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = url.host?.takeIf { it.isNotEmpty() }?.lowercase() ?: return null
        val port = url.port
        if (port != -1 && port !in 1..65535) return null
        return ParsedUrl(
            scheme = scheme,
            host = host,
            explicitPort = port,
            path = url.path,
            query = url.query,
        )
    }

    /**
     * Returns the `Referer` header value under `strict-origin-when-cross-origin`:
     * - Always strips fragment and userinfo.
     * - Returns `null` for non-`http(s)` or invalid URLs, and on `https` -> `http` downgrades.
     * - Returns the full URL (without fragment/userinfo) for same origin (scheme, lowercased host, effective port).
     * - Returns `scheme://host[:nonDefaultPort]/` for cross-origin requests without downgrade.
     */
    fun strictOriginWhenCrossOrigin(sourceUrl: String?, targetUrl: String): String? {
        val source = parseHttpUrl(sourceUrl) ?: return null
        val target = parseHttpUrl(targetUrl) ?: return null
        if (source.scheme == "https" && target.scheme == "http") return null
        return if (source.isSameOrigin(target)) {
            source.withoutFragmentAndUserInfo(ensureLeadingSlash = true)
        } else {
            source.origin()
        }
    }

    /** Returns `scheme://host[:nonDefaultPort]/`, or `null` for non-`http(s)` or invalid URLs. */
    fun originOf(url: String?): String? = parseHttpUrl(url)?.origin()

    /**
     * Returns [url] without fragment or userinfo, lowercasing scheme and host and omitting default ports.
     * Returns `null` for non-`http(s)` or invalid URLs.
     */
    fun stripFragmentAndUserInfo(url: String?): String? =
        parseHttpUrl(url)?.withoutFragmentAndUserInfo(ensureLeadingSlash = false)

    /**
     * Returns `true` when both URLs are valid `http(s)` URLs with equal lowercased hosts.
     * Strict host equality is used because `:app:common` has no Public Suffix List.
     */
    fun isSameHost(a: String?, b: String?): Boolean {
        val parsedA = parseHttpUrl(a) ?: return false
        val parsedB = parseHttpUrl(b) ?: return false
        return parsedA.host == parsedB.host
    }

    /** Returns the lowercased host of a valid `http(s)` URL, or `null` otherwise. */
    fun hostOf(url: String?): String? = parseHttpUrl(url)?.host

    /** Returns the lowercased scheme (`http` or `https`) of a valid `http(s)` URL, or `null` otherwise. */
    fun schemeOf(url: String?): String? = parseHttpUrl(url)?.scheme
}
