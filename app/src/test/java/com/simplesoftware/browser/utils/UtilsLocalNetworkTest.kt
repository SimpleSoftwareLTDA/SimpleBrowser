package com.simplesoftware.browser.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UtilsLocalNetworkTest {
    @Test
    fun localDomainsAndAddressesReturnTrue() {
        val localUrls = listOf(
            "http://localhost",
            "http://localhost:8080/api",
            "http://app.localhost/",
            "http://LOCALHOST./index.html",
            "http://printer.local/",
            "https://nas.local./files",
            "http://router/",
            "https://ROUTER:8080/admin",
            "http://nas.lan/",
            "http://NAS.LAN./files",
            "http://printer.home.arpa/",
            "https://home.arpa/",
            "http://git.internal/",
            "http://127.0.0.1/",
            "http://10.0.0.1:3000/",
            "http://172.16.0.1/",
            "http://172.31.255.254/",
            "http://192.168.1.1/",
            "http://169.254.1.1/",
            "http://[::1]:8080/",
            "http://[fd12::1]/",
            "http://[fe80::1]/",
            "http://[fe80::1%25wlan0]/"
        )
        for (url in localUrls) {
            assertTrue(url, Utils.isLocalNetworkUrl(url))
        }
    }

    @Test
    fun publicHostsAndMalformedValuesReturnFalse() {
        val nonLocalUrls = listOf(
            "https://example.com/",
            "https://www.local-news.org/",
            "https://definitely-unresolvable-host.invalid/",
            "intent://x#Intent;end",
            "intent://router#Intent;end",
            "file://router/share",
            "ftp://router/",
            "https://lan.example.com/",
            "https://internal.example.com/",
            "https://home.arpa.example.com/",
            "http://8.8.8.8/",
            "http://172.15.255.255/",
            "http://172.32.0.1/",
            "http://192.169.0.1/",
            "http://999.1.1.1/",
            "http://1.2.3/",
            "http://[not:ip]/",
            "about:blank",
            ""
        )
        for (url in nonLocalUrls) {
            assertFalse(url, Utils.isLocalNetworkUrl(url))
        }
    }
}
