package com.simplesoftware.browser.browser.adblock

import android.content.SharedPreferences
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

    @Volatile
    private var adBlockEnabled: Boolean = config.adBlockEnabled

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == Config.ADBLOCK_ENABLED_PREF_KEY) {
            adBlockEnabled = config.adBlockEnabled
        }
    }

    init {
        config.prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun shouldBlock(url: Uri, type: String?, acceptHeader: String?, isMainFrame: Boolean, documentUrl: Uri?,
                             topUrl: Uri?): Boolean {
        val engine = service.engine ?: return false
        if (isMainFrame && !engine.blocksPages) return false
        if (isNonNetworkScheme(url.scheme)) return false
        val sitePage = if (isMainFrame) url else topUrl ?: documentUrl
        val siteHost = sitePage?.host?.takeIf { it.isNotEmpty() }
        val sitePageString = if (siteHost != null && siteHost == HOME_PAGE_HOST) sitePage.toString() else null
        if (!isEnabledOn(siteHost, sitePageString)) return false
        val host = if (isMainFrame) siteHost ?: return false else url.host ?: return false
        val urlString = if (isMainFrame && sitePageString != null) sitePageString else url.toString()
        val types = if (type != null) ResourceType.fromWebExtension(type) else
            ResourceType.guessFromAccept(acceptHeader, urlString, isMainFrame)
        //a page is first-party to itself
        val page = if (isMainFrame) url else pageOf(documentUrl, topUrl)
        val pageHost = if (isMainFrame) host else page?.host
        val pageString = when {
            isMainFrame -> urlString
            page === sitePage && sitePageString != null -> sitePageString
            else -> page?.toString()
        }
        return engine.match(urlString, host, pageString, pageHost, types) == MatchResult.BLOCK
    }

    /**
     * The page whose filters apply in a document: the document, or for a frame of about:blank, about:srcdoc,
     * data: or blob: the page of the tab that made it (its ads would else be of no site, and no third-party or
     * site filter would apply)
     */
    private fun pageOf(documentUrl: Uri?, topUrl: Uri?): Uri? =
        if (documentUrl != null && webHostOrNull(documentUrl) != null) documentUrl else topUrl ?: documentUrl

    override fun hidingStyles(documentUrl: Uri, topUrl: Uri?): PageHidingStyles {
        val engine = service.engine ?: return PageHidingStyles.NONE
        val sitePage = topUrl ?: documentUrl
        val docHost = webHostOrNull(documentUrl)
        val page: Uri
        val pageHost: String
        if (docHost != null) {
            page = documentUrl
            pageHost = docHost
        } else {
            page = sitePage
            pageHost = webHostOrNull(page) ?: return PageHidingStyles.NONE
        }
        val siteHost = if (sitePage === page) pageHost else sitePage.host?.takeIf { it.isNotEmpty() }
        val sitePageString = if (siteHost != null && siteHost == HOME_PAGE_HOST) sitePage.toString() else null
        if (!isEnabledOn(siteHost, sitePageString)) return PageHidingStyles.NONE
        val pageString = if (page === sitePage && sitePageString != null) sitePageString else page.toString()
        val styles = engine.hidingStyles(pageString, pageHost)
        return PageHidingStyles(styles.css, styles.generic)
    }

    override fun genericHidingStyles(documentUrl: Uri, topUrl: Uri?, classes: List<String>, ids: List<String>): String {
        val engine = service.engine ?: return ""
        if (classes.isEmpty() && ids.isEmpty()) return ""
        val sitePage = topUrl ?: documentUrl
        val docHost = webHostOrNull(documentUrl)
        val page: Uri
        val pageHost: String
        if (docHost != null) {
            page = documentUrl
            pageHost = docHost
        } else {
            page = sitePage
            pageHost = webHostOrNull(page) ?: return ""
        }
        val siteHost = if (sitePage === page) pageHost else sitePage.host?.takeIf { it.isNotEmpty() }
        val sitePageString = if (siteHost != null && siteHost == HOME_PAGE_HOST) sitePage.toString() else null
        if (!isEnabledOn(siteHost, sitePageString)) return ""
        val pageString = if (page === sitePage && sitePageString != null) sitePageString else page.toString()
        return engine.genericHidingStyles(pageString, pageHost, classes, ids)
    }

    private fun webHostOrNull(uri: Uri): String? {
        val scheme = uri.scheme
        if (scheme != "http" && scheme != "https") return null
        return uri.host?.takeIf { it.isNotEmpty() }
    }

    override val blocksPages: Boolean get() = service.engine?.blocksPages ?: false

    /** Whether ads are blocked on the [page]: the setting of its host, else the global one; never on the home page */
    fun isEnabledOn(page: Uri?): Boolean {
        val host = page?.host?.takeIf { it.isNotEmpty() }
        val pageString = if (host != null && host == HOME_PAGE_HOST) page.toString() else null
        return isEnabledOn(host, pageString)
    }

    private fun isEnabledOn(host: String?, pageString: String?): Boolean {
        if (host != null && host == HOME_PAGE_HOST && pageString != null && pageString.startsWith(Config.HOME_PAGE_URL)) {
            return false
        }
        if (host == null) return adBlockEnabled
        return hostConfigs.adBlockSetting(host) ?: adBlockEnabled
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
