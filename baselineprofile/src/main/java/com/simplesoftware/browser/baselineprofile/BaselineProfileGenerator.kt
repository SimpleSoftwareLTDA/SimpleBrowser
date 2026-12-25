package com.simplesoftware.browser.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.browseBookmarks
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.browseHistory
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.browseTabs
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.coldStart
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.openMenuBar
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.openUrl
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.playInBuiltInPlayer
import com.simplesoftware.browser.baselineprofile.BrowserJourneys.targetPackage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the Baseline Profile from the critical user journeys:
 * - cold start of MainActivity, which restores the saved tabs;
 * - opening the TV bar (or the phone menu) and moving through the tab strip;
 * - opening and scrolling the bookmarks and the history;
 * - opening a local page and playing its video in the built-in player.
 * The pages come from [LocalVideoServer] on the loopback interface, so no network is needed.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun journeys() {
        LocalVideoServer().use { server ->
            baselineProfileRule.collect(
                packageName = targetPackage,
                includeInStartupProfile = false,
            ) {
                coldStart()
                browseTabs()
                browseBookmarks()
                browseHistory()
                // a local page in a new tab, then its video in the built-in player
                openUrl(server.pageUrl)
                openMenuBar()
                playInBuiltInPlayer(server.pageUrl)
            }
        }
    }
}
