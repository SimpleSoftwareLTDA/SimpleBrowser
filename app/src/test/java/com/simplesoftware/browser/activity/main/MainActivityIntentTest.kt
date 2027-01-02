package com.simplesoftware.browser.activity.main

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.room.Room
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.browser.FakeWebEngine
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.webengine.WebEngineFactory
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/** Any app can send an intent to the browser: only web addresses may reach the engine */
@RunWith(RobolectricTestRunner::class)
class MainActivityIntentTest {
    private lateinit var db: AppDatabase
    private lateinit var activity: ActivityController<MainActivity>

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(SimpleBrowser.instance, AppDatabase::class.java).allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        AppContext.provideConfig().incognitoMode = false
        WebEngineFactory.initializeForTests(FakeWebEngine.provider)
    }

    @After
    fun tearDown() {
        activity.pause().stop().destroy()
        val job = SimpleBrowser.container.appScope.launch { SimpleBrowser.container.tabWrites.awaitPending() }
        val deadline = System.currentTimeMillis() + 10_000
        while (!job.isCompleted) {
            check(System.currentTimeMillis() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        ActiveModelsRepository.releaseAll()
        AppDatabase.setInstanceForTests(null)
        db.close()
    }

    private fun intent(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .putExtra("com.simplesoftware.browser.EXTRA_OPEN_IN_SAME_TAB", true)

    private fun start(url: String) {
        activity = Robolectric.buildActivity(MainActivity::class.java, intent(url)).setup()
        await { controller.currentTab.value != null }
    }

    private fun await(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("timed out", condition())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val controller get() = activity.get().controller
    private val loadedUrls get() = (controller.currentTab.value!!.webEngine as FakeWebEngine).loadedUrls

    @Test
    fun aScriptOfAnotherAppDoesNotRunInTheOpenPage() {
        start("https://bank.example/")
        await { loadedUrls.isNotEmpty() }

        for (url in listOf("javascript:steal(document.cookie)", "JavaScript:steal()", "data:text/html,x",
            "file:///data/data/x", "content://x/y", "about:blank", "blob:https://bank.example/1")) {
            activity.newIntent(intent(url))
            shadowOf(Looper.getMainLooper()).idle()
        }

        assertEquals(listOf("https://bank.example/"), loadedUrls)
        assertEquals("https://bank.example/", controller.currentTab.value!!.url)
        assertEquals(1, controller.tabsStates.size)
    }

    @Test
    fun untrustedSameTabExtraOpensInANewTab() {
        start("https://bank.example/")
        await { loadedUrls.isNotEmpty() }

        activity.newIntent(intent("HTTP://other.example/"))
        await { controller.tabsStates.size == 2 && loadedUrls.isNotEmpty() }

        assertEquals("HTTP://other.example/", loadedUrls.last())
        assertEquals(2, controller.tabsStates.size)
        assertEquals("https://bank.example/", controller.tabsStates[0].url)
    }

    @Test
    fun signedInternalSameTabIntentReusesTheCurrentTab() {
        start("https://bank.example/")
        await { loadedUrls.isNotEmpty() }

        val internalIntent = MainActivity.markOpenInSameTab(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://other.example/"))
        )
        activity.newIntent(internalIntent)
        await { loadedUrls.size == 2 }

        assertEquals("https://other.example/", loadedUrls.last())
        assertEquals(1, controller.tabsStates.size)
    }

    /** The app starts as without an address */
    @Test
    fun aScriptInTheFirstIntentOpensTheStartTab() {
        start("javascript:steal()")

        assertEquals(1, controller.tabsStates.size)
        assertFalse(controller.currentTab.value!!.url.startsWith("javascript"))
    }
}
