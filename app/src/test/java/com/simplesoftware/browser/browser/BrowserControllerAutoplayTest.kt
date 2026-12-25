package com.simplesoftware.browser.browser

import android.os.Looper
import androidx.room.Room
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.webengine.WebEngineFactory
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The setting "allow autoplay" reaches the tabs that are open already */
@RunWith(RobolectricTestRunner::class)
class BrowserControllerAutoplayTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var controller: BrowserController

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        WebEngineFactory.initializeForTests(FakeWebEngine.provider)
        controller = BrowserController()
        controller.viewHost = FakeTabViewHost(context)
    }

    @After
    fun tearDown() {
        val container = SimpleBrowser.container
        val job = container.appScope.launch { container.tabWrites.awaitPending() }
        while (!job.isCompleted) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        controller.clear()
        AppDatabase.setInstanceForTests(null)
        db.close()
        AppContext.provideConfig().allowAutoplayMedia = false
    }

    private fun open(url: String): BrowserTab =
        controller.openInNewTab(url, controller.tabsStates.size, navigateImmediately = true)!!

    @Test
    fun autoplaySettingReachesTheEnginesOfOpenTabs() {
        val first = open("https://a.com/")
        val second = open("https://b.com/")
        val notShown = BrowserTab(url = "https://c.com/")
        controller.tabsStates.add(notShown)
        assertTrue(first.isWebEngineCreated)
        assertTrue(second.isWebEngineCreated)
        val config = AppContext.provideConfig()

        config.allowAutoplayMedia = true
        controller.onAutoplaySettingChanged()
        assertEquals(listOf(true), (first.webEngine as FakeWebEngine).autoplayUpdates)
        assertEquals(listOf(true), (second.webEngine as FakeWebEngine).autoplayUpdates)

        config.allowAutoplayMedia = false
        controller.onAutoplaySettingChanged()
        assertEquals(listOf(true, false), (first.webEngine as FakeWebEngine).autoplayUpdates)
        assertEquals(listOf(true, false), (second.webEngine as FakeWebEngine).autoplayUpdates)
        //a tab whose engine does not exist yet reads the setting when its engine is created
        assertFalse(notShown.isWebEngineCreated)
    }
}
