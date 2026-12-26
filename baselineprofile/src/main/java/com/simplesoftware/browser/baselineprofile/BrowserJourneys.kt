package com.simplesoftware.browser.baselineprofile

import android.content.Intent
import android.net.Uri
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * The critical user journeys shared by [StartupProfileGenerator] and [BaselineProfileGenerator].
 *
 * The app picks its interface from the screen (UiModeSelector): the TV interface (the bar over the page,
 * rlActionBar) on TVs and on screens of 600dp or more, the phone interface (the bottom bar, vPhoneBar)
 * on touch phones. The journeys follow whichever interface is shown.
 */
internal object BrowserJourneys {

    private const val MAIN_ACTIVITY = "com.simplesoftware.browser.activity.main.MainActivity"
    private const val LAUNCH_TIMEOUT_MS = 15_000L
    private const val UI_TIMEOUT_MS = 5_000L
    private const val BAR_ANIMATION_MS = 600L

    /**
     * The application id of the app under test. The Baseline Profile plugin passes it as
     * `androidx.benchmark.targetPackageName`, so the foss flavor (`.foss` suffix) works too.
     */
    val targetPackage: String
        get() = InstrumentationRegistry.getArguments().getString("androidx.benchmark.targetPackageName")
            ?: "com.simplesoftware.browser"

    private fun id(name: String): BySelector = By.res(targetPackage, name)

    private fun MacrobenchmarkScope.find(name: String, timeoutMs: Long = UI_TIMEOUT_MS): UiObject2? =
        device.wait(Until.findObject(id(name)), timeoutMs)

    private fun MacrobenchmarkScope.exists(name: String): Boolean = device.hasObject(id(name))

    /**
     * On TV, `rlActionBar` starts hidden (`View.GONE`) so UiAutomator does not report it until Back opens
     * the bar. On phone, `vPhoneBar` is visible whenever not in fullscreen.
     */
    private fun MacrobenchmarkScope.isTvInterface(): Boolean = exists("flWebViewContainer") && !exists("vPhoneBar")

    /** Cold start of MainActivity from the launcher, until the first frame and the browser UI are there. */
    fun MacrobenchmarkScope.coldStart() {
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.pkg(targetPackage)), LAUNCH_TIMEOUT_MS)
        device.wait(
            Until.hasObject(By.pkg(targetPackage).res(targetPackage, "flWebViewContainer")),
            LAUNCH_TIMEOUT_MS
        )
        device.waitForIdle()
    }

    /** Opens [url] in MainActivity through a VIEW intent, as a link or a home screen tile does. */
    fun MacrobenchmarkScope.openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .setClassName(targetPackage, MAIN_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivityAndWait(intent)
        device.waitForIdle()
    }

    /** Shows the TV bar (Back on the remote toggles it) or the phone menu sheet. */
    fun MacrobenchmarkScope.openMenuBar() {
        if (isTvInterface()) {
            if (find("ibFavorites", 500) == null) {
                device.pressBack()
                device.waitForIdle()
                Thread.sleep(BAR_ANIMATION_MS)
            }
            find("ibFavorites")
        } else {
            find("ibMenu")?.click()
            device.waitForIdle()
        }
    }

    /** Moves through the tab strip of the TV bar, which previews the restored tabs. */
    fun MacrobenchmarkScope.browseTabs() {
        if (!isTvInterface()) return
        openMenuBar()
        val tabs = find("rvTabs") ?: return
        tabs.children.firstOrNull()?.click()
        device.waitForIdle()
        device.pressDPadRight()
        device.pressDPadLeft()
        device.waitForIdle()
    }

    /** Opens the bookmarks panel (TV) or screen (phone), scrolls it and goes back. */
    fun MacrobenchmarkScope.browseBookmarks() {
        if (isTvInterface()) {
            openMenuBar()
            find("ibFavorites")?.click()
        } else {
            openMenuBar()
            find("llBookmarks")?.click()
        }
        device.waitForIdle()
        scrollLists()
        device.pressBack()
        device.waitForIdle()
    }

    /** Opens the history screen from the menu of the TV bar (its first item) or from the phone menu sheet. */
    fun MacrobenchmarkScope.browseHistory() {
        if (isTvInterface()) {
            openMenuBar()
            find("ibMore")?.click()
            device.waitForIdle()
            find("llMenu")?.children?.firstOrNull()?.click()
        } else {
            openMenuBar()
            find("llHistory")?.click()
        }
        device.waitForIdle()
        scrollLists()
        device.pressBack()
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.scrollLists() {
        for (list in device.findObjects(id("rvItems"))) {
            runCatching {
                list.scroll(Direction.DOWN, 1.5f)
                list.scroll(Direction.UP, 1.5f)
            }
        }
        // on TV the remote scrolls lists with the D-pad
        repeat(3) { device.pressDPadDown() }
        repeat(3) { device.pressDPadUp() }
        device.waitForIdle()
    }

    /**
     * Opens the built-in player (TV interface only) on the video of [pageUrl], served by [LocalVideoServer],
     * through the Videos button of the bar, then opens its menu and closes it.
     */
    fun MacrobenchmarkScope.playInBuiltInPlayer(pageUrl: String) {
        openUrl(pageUrl)
        if (!isTvInterface()) return
        // the page reports its videos about half a second after they load
        Thread.sleep(3_000)
        openMenuBar()
        find("ibVideos")?.click()
        device.waitForIdle()
        val row = device.wait(Until.findObject(id("llMain")), UI_TIMEOUT_MS)
        if (row == null) {
            device.pressBack()
            device.waitForIdle()
            return
        }
        row.click()
        device.waitForIdle()
        find("vPlayer", LAUNCH_TIMEOUT_MS) ?: return
        // let the player prepare and play for a moment
        Thread.sleep(3_000)
        // Down opens the menu of the player, Back closes the menu, then the player
        device.pressDPadDown()
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
    }
}
