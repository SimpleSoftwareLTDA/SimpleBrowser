package com.simplesoftware.browser.browser

import com.simplesoftware.browser.Config

/**
 * Turns the [Config.HOME_URL_ALIAS] into the url of the home page chosen in the settings.
 * Engines get only real urls.
 */
object HomePageUrl {
    const val BLANK_PAGE_URL = "about:blank"

    private val BUILT_IN_HOME_BASE = Config.HOME_PAGE_URL.trimEnd('/')

    /** True when [url] refers to the canonical built-in home page URL (ignoring query/fragment/trailing slash). */
    fun isBuiltInHomeUrl(url: String): Boolean {
        if (url.isEmpty()) return false
        val normalized = url.substringBefore('?').substringBefore('#').trimEnd('/')
        return normalized.equals(BUILT_IN_HOME_BASE, ignoreCase = true)
    }

    /** True when [url] should show the native built-in home screen under the current [config]. */
    fun isBuiltInHome(url: String, config: Config): Boolean =
        isBuiltInHomeUrl(url) || (url == Config.HOME_URL_ALIAS && resolve(url, config) == Config.HOME_PAGE_URL)

    fun resolve(url: String, config: Config): String {
        if (url != Config.HOME_URL_ALIAS) return url
        return when (config.homePageMode) {
            Config.HomePageMode.BLANK -> BLANK_PAGE_URL
            Config.HomePageMode.HOME_PAGE -> Config.HOME_PAGE_URL
            Config.HomePageMode.CUSTOM, Config.HomePageMode.SEARCH_ENGINE -> {
                val homePage = config.homePage
                //the alias is stored when there is no custom url (or it can not be taken from the search engine one)
                if (homePage == Config.HOME_URL_ALIAS) Config.HOME_PAGE_URL else homePage
            }
        }
    }
}
