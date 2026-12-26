package com.simplesoftware.browser.browser

import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.Config.HomePageMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HomePageUrlTest {
    private val config get() = AppContext.provideConfig()

    private fun resolve(url: String = Config.HOME_URL_ALIAS) = HomePageUrl.resolve(url, config)

    @Test
    fun builtInHomeMatchingIgnoresTrailingSlashQueryAndFragment() {
        val base = Config.HOME_PAGE_URL.trimEnd('/')
        assertTrue(HomePageUrl.isBuiltInHomeUrl(Config.HOME_PAGE_URL))
        assertTrue(HomePageUrl.isBuiltInHomeUrl(base))
        assertTrue(HomePageUrl.isBuiltInHomeUrl("$base/?foo=bar#baz"))
        assertFalse(HomePageUrl.isBuiltInHomeUrl("$base/other"))
        assertFalse(HomePageUrl.isBuiltInHomeUrl("https://example.com/"))
        assertFalse(HomePageUrl.isBuiltInHomeUrl(""))

        config.homePageMode = HomePageMode.HOME_PAGE
        assertTrue(HomePageUrl.isBuiltInHome(Config.HOME_URL_ALIAS, config))
        config.homePageMode = HomePageMode.BLANK
        assertFalse(HomePageUrl.isBuiltInHome(Config.HOME_URL_ALIAS, config))
    }

    @Test
    fun otherUrlsAreNotChanged() {
        assertEquals("https://example.com/", resolve("https://example.com/"))
        assertEquals("about:blank", resolve("about:blank"))
    }

    @Test
    fun builtInHomePage() {
        config.homePageMode = HomePageMode.HOME_PAGE
        assertEquals(Config.HOME_PAGE_URL, resolve())
    }

    @Test
    fun blankHomePage() {
        config.homePageMode = HomePageMode.BLANK
        assertEquals("about:blank", resolve())
    }

    @Test
    fun customAndSearchEngineHomePages() {
        config.homePage = "https://start.com/"
        config.homePageMode = HomePageMode.CUSTOM
        assertEquals("https://start.com/", resolve())
        config.homePageMode = HomePageMode.SEARCH_ENGINE
        assertEquals("https://start.com/", resolve())
    }

    @Test
    fun customModeWithoutUrlFallsBackToBuiltInHomePage() {
        config.homePageMode = HomePageMode.CUSTOM
        config.homePage = Config.HOME_URL_ALIAS
        assertEquals(Config.HOME_PAGE_URL, resolve())
    }
}
