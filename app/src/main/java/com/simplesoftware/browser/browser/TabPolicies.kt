package com.simplesoftware.browser.browser

import com.simplesoftware.browser.Config
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.webengine.EnginePolicies
import com.simplesoftware.browser.webengine.SiteView

/**
 * Content blocking decisions for the engine of one tab (requests are checked by the global
 * [com.simplesoftware.browser.webengine.WebEngineFactory.adBlocker]).
 */
class TabPolicies(
    private val tab: BrowserTab,
    private val controller: BrowserController,
) : EnginePolicies {

    /** The setting of the host of this tab's page; asked on the engine's threads */
    fun isAdBlockingEnabled(): Boolean = controller.isAdBlockEnabled(tab)

    override fun isDialogsBlockingEnabled(): Boolean {
        if (tab.url == Config.HOME_PAGE_URL) return false
        return shouldBlockNewWindow(dialog = true, userGesture = false)
    }

    override fun shouldBlockNewWindow(dialog: Boolean, userGesture: Boolean): Boolean {
        val hostConfig = controller.findHostConfig(tab)
        return PopupBlockPolicy.shouldBlockNewWindow(hostConfig?.popupBlockLevel, dialog, userGesture)
    }

    override fun siteViewOf(url: String): SiteView = controller.siteViewOf(url)
}
