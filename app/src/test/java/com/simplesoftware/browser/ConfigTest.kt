package com.simplesoftware.browser

import com.simplesoftware.browser.net.ProxySettings
import com.simplesoftware.browser.webengine.SiteView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConfigTest {
    private val config get() = AppContext.provideConfig()

    @Test
    fun defaultSiteViewOfOlderVersionsIsKept() {
        config.prefs.edit().putBoolean(Config.LEGACY_DEFAULT_SITE_VIEW_KEY, true).commit()
        assertEquals(SiteView.DESKTOP, config.defaultSiteView)
        config.prefs.edit().putBoolean(Config.LEGACY_DEFAULT_SITE_VIEW_KEY, false).commit()
        assertEquals(SiteView.MOBILE, config.defaultSiteView)
        config.defaultSiteView = SiteView.TABLET
        assertEquals(SiteView.TABLET, config.defaultSiteView)
        assertFalse(config.prefs.contains(Config.LEGACY_DEFAULT_SITE_VIEW_KEY))
        config.defaultSiteView = null
        assertNull(config.defaultSiteView)
    }

    @Test
    fun adBlockEnabledIsOnByDefault() {
        assertTrue(config.adBlockEnabled)
    }

    @Test
    fun adBlockEnabledFollowsThePrefs() {
        //another process (incognito) writes the same prefs
        config.prefs.edit().putBoolean(Config.ADBLOCK_ENABLED_PREF_KEY, false).commit()
        assertFalse(config.adBlockEnabled)
        config.adBlockEnabled = true
        assertTrue(config.prefs.getBoolean(Config.ADBLOCK_ENABLED_PREF_KEY, false))
    }

    @Test
    fun proxyIsUsedOnceItsAddressIsComplete() {
        assertNull(config.proxy)
        config.proxyEnabled = true
        config.proxyHost = "proxy.example.com"
        assertNull(config.proxy)
        config.proxyPort = 3128
        assertEquals(ProxySettings(ProxySettings.Type.HTTP, "proxy.example.com", 3128), config.proxy)
        config.proxyUsername = "user"
        config.proxyPassword = "secret"
        assertEquals("user" to "secret", config.proxy?.credentials)
        config.proxyType = ProxySettings.Type.SOCKS5
        assertNull(config.proxy?.credentials)
        config.proxyEnabled = false
        assertNull(config.proxy)
    }

    @Test
    fun proxyLoginIsNotInTheMainPrefs() {
        config.proxyPassword = "secret"
        assertFalse(config.prefs.contains(Config.PROXY_PASSWORD_KEY))
        assertEquals("secret", AppContext.get().getSharedPreferences(Config.CREDENTIALS_PREFS_NAME, 0)
            .getString(Config.PROXY_PASSWORD_KEY, null))
    }

    @Test
    fun credentialsPrefsAreOpenedLazilyWhenProxyIsEnabled() {
        var opened = 0
        val mainPrefs = AppContext.get().getSharedPreferences("config_lazy_main", 0)
        mainPrefs.edit().clear().commit()
        val credPrefs = AppContext.get().getSharedPreferences("config_lazy_creds", 0)
        credPrefs.edit().clear().commit()
        val cfg = Config(mainPrefs) {
            opened++
            credPrefs
        }

        assertNull(cfg.proxy)
        assertEquals(0, opened)

        cfg.proxyEnabled = true
        cfg.proxyHost = "proxy.example.com"
        cfg.proxyPort = 3128
        assertEquals(ProxySettings(ProxySettings.Type.HTTP, "proxy.example.com", 3128), cfg.proxy)
        assertEquals(1, opened)
    }

    @Test
    fun proxyGoesToTheDownloadsProcessInABundle() {
        val proxy = ProxySettings(ProxySettings.Type.HTTP, "proxy.example.com", 3128, "user", "secret")
        assertEquals(proxy, ProxySettings.fromBundle(proxy.toBundle()))
        assertNull(ProxySettings.fromBundle(null))
        assertNull(ProxySettings.fromBundle(android.os.Bundle()))
    }
}
