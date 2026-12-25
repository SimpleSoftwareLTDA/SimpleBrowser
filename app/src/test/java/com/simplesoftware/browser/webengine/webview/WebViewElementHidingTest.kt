package com.simplesoftware.browser.webengine.webview

import org.junit.Assert.assertEquals
import org.junit.Test

class WebViewElementHidingTest {
    @Test
    fun parseNamesMatchesSplitAndFilterBehavior() {
        assertEquals(emptyList<String>(), WebViewElementHiding.parseNames(null))
        assertEquals(emptyList<String>(), WebViewElementHiding.parseNames(""))
        assertEquals(emptyList<String>(), WebViewElementHiding.parseNames("   "))
        assertEquals(listOf("ad"), WebViewElementHiding.parseNames("ad"))
        assertEquals(listOf("ad", "banner", "slot"), WebViewElementHiding.parseNames(" ad  banner slot "))
    }
}
