package com.simplesoftware.browser.browser.adblock

import android.net.Uri
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.adblock.MatchResult
import com.simplesoftware.browser.adblock.ResourceType
import com.simplesoftware.browser.data.HostConfigRepository
import com.simplesoftware.browser.webengine.EngineAdBlocker
import com.simplesoftware.browser.webengine.PageHidingStyles

/**
 * What the engines ask ([com.simplesoftware.browser.webengine.WebEngineFactory.adBlocker]): the engine of the
 * [service], unless ads are shown on the site of the tab (its own setting, else the global one).
 * The repository is given once: getting it from the container takes a lock, and this runs for every request.
 */
class AppEngineAdBlocker(
    private val service: AdBlockService,
    private val hostConfigs: HostConfigRepository,
    private val config: Config,
) : EngineAdBlocker {

    override fun shouldBlock(url: Uri, type: String?, acceptHeader: String?, isMainFrame: Boolean, documentUrl: Uri?,
                             topUrl: Uri?): Boolean {
        val engine = service.engine ?: return false
        if (isNonNetworkScheme(url.scheme)) return false
        val sitePage = if (isMainFrame) url else topUrl ?: documentUrl
        val sitePageString = sitePage?.toString()
        if (!isEnabledOn(sitePage, sitePageString)) return false
        val host = url.host ?: return false
        val urlString = url.toString()
        val types = if (type != null) ResourceType.fromWebExtension(type) else
            ResourceType.guessFromAccept(acceptHeader, urlString, isMainFrame)
        //a page is first-party to itself
        val page = if (isMainFrame) url else pageOf(documentUrl, topUrl)
        val pageString = if (page === sitePage) sitePageString else page?.toString()
        return engine.match(urlString, host, pageString, page?.host, types) == MatchResult.BLOCK
    }

    /**
     * The page whose filters apply in a document: the document, or for a frame of about:blank, about:srcdoc,
     * data: or blob: the page of the tab that made it (its ads would else be of no site, and no third-party or
     * site filter would apply)
     */
    private fun pageOf(documentUrl: Uri?, topUrl: Uri?): Uri? =
        if (documentUrl != null && isWebUrl(documentUrl)) documentUrl else topUrl ?: documentUrl

    override fun hidingStyles(documentUrl: Uri, topUrl: Uri?): PageHidingStyles {
        val engine = service.engine ?: return PageHidingStyles.NONE
        if (!isEnabledOn(topUrl ?: documentUrl)) return PageHidingStyles.NONE
        val page = pageOf(documentUrl, topUrl)?.takeIf(::isWebUrl) ?: return PageHidingStyles.NONE
        val styles = engine.hidingStyles(page.toString(), page.host!!)
        return PageHidingStyles(styles.css, styles.generic)
    }

    override fun genericHidingStyles(documentUrl: Uri, topUrl: Uri?, classes: List<String>, ids: List<String>): String {
        val engine = service.engine ?: return ""
        if (!isEnabledOn(topUrl ?: documentUrl)) return ""
        val page = pageOf(documentUrl, topUrl)?.takeIf(::isWebUrl) ?: return ""
        return engine.genericHidingStyles(page.toString(), page.host!!, classes, ids)
    }

    private fun isWebUrl(uri: Uri): Boolean {
        val scheme = uri.scheme
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()
    }

    override val blocksPages: Boolean get() = service.engine?.blocksPages ?: false

    /** Whether ads are blocked on the [page]: the setting of its host, else the global one; never on the home page */
    fun isEnabledOn(page: Uri?): Boolean = isEnabledOn(page, page?.toString())

    private fun isEnabledOn(page: Uri?, pageString: String?): Boolean {
        val host = page?.host?.takeIf { it.isNotEmpty() }
        if (host != null && host == HOME_PAGE_HOST && pageString != null && pageString.startsWith(Config.HOME_PAGE_URL)) {
            return false
        }
        if (host == null) return config.adBlockEnabled
        return hostConfigs.adBlockSetting(host) ?: config.adBlockEnabled
    }

    private companion object {
        val HOME_PAGE_HOST: String? = Uri.parse(Config.HOME_PAGE_URL).host

        private fun isNonNetworkScheme(scheme: String?): Boolean =
            scheme != null && (
                scheme.equals("data", ignoreCase = true) ||
                scheme.equals("blob", ignoreCase = true) ||
                scheme.equals("about", ignoreCase = true) ||
                scheme.equals("javascript", ignoreCase = true) ||
                scheme.equals("file", ignoreCase = true) ||
                scheme.equals("content", ignoreCase = true)
            )
    }
}
