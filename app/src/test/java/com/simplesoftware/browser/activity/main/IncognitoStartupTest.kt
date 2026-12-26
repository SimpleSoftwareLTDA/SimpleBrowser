package com.simplesoftware.browser.activity.main

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.ViewGroup
import androidx.room.Room
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.activity.IncognitoModeMainActivity
import com.simplesoftware.browser.browser.FakeWebEngine
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.model.TabEntity
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.webengine.WebEngine
import com.simplesoftware.browser.webengine.WebEngineFactory
import com.simplesoftware.browser.webengine.WebEngineProvider
import com.simplesoftware.browser.webengine.WebEngineProviderCallback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
class IncognitoStartupTest {
    private lateinit var db: AppDatabase
    private val config get() = AppContext.provideConfig()

    @Before
    fun setUp() {
        val context = SimpleBrowser.instance
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        config.incognitoMode = false
        config.incognitoModeHintSuppress = false
    }

    @After
    fun tearDown() {
        runBlocking { SimpleBrowser.container.tabWrites.awaitPending() }
        ActiveModelsRepository.releaseAll()
        config.incognitoMode = false
        config.incognitoModeHintSuppress = false
        WebEngineFactory.initializeForTests(FakeWebEngine.provider)
        AppDatabase.setInstanceForTests(null)
        db.close()
    }

    @Test
    fun unsupportedIncognitoWaitsForEngineReadyBeforeCheckingSupportAndDropsTabs() {
        val engineReady = CompletableDeferred<Unit>()
        val events = Collections.synchronizedList(ArrayList<String>())
        val provider = WebEngineProvider("Test", object : WebEngineProviderCallback {
            override suspend fun initialize(context: Context, webViewContainer: ViewGroup) {
                events += "initialize"
            }

            override fun createWebEngine(tab: BrowserTab): WebEngine = FakeWebEngine(tab)
            override suspend fun clearCache(ctx: Context) {}
            override fun onThemeSettingUpdated(value: Config.Theme) {}
            override fun getWebEngineVersionString(): String = "test"
            override fun supportsIncognito(): Boolean {
                events += "supportsIncognito"
                return false
            }

            override suspend fun awaitEngineReady() {
                events += "awaitEngineReady:start"
                engineReady.await()
                events += "awaitEngineReady:done"
            }
        })
        WebEngineFactory.initializeForTests(provider)

        runBlocking {
            SimpleBrowser.container.data.tabs.save(
                TabEntity(title = "Secret", url = "https://example.com", incognito = true, selected = true, position = 0)
            )
        }
        config.incognitoMode = true

        val controller = Robolectric.buildActivity(IncognitoModeMainActivity::class.java).create()
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse("supportsIncognito must wait until engine is ready: $events", "supportsIncognito" in events)
        assertNull(ShadowAlertDialog.getLatestDialog())
        assertFalse(activity.isFinishing)

        engineReady.complete(Unit)
        val deadline = System.currentTimeMillis() + 5000
        while (!activity.isFinishing && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }

        val awaitIndex = events.indexOf("awaitEngineReady:done")
        val supportsIndex = events.indexOf("supportsIncognito")
        assertTrue("Expected awaitEngineReady:done before supportsIncognito, got $events",
            awaitIndex >= 0 && supportsIndex > awaitIndex)
        assertFalse("initialize should not run when switching back to normal mode: $events", "initialize" in events)
        assertNull(ShadowAlertDialog.getLatestDialog())
        assertFalse(config.incognitoMode)
        runBlocking {
            assertTrue(SimpleBrowser.container.data.tabs.load(incognito = true).isEmpty())
        }
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertTrue(activity.isFinishing)
        controller.destroy()
    }

    @Test
    fun modeSwitchKeepsActivityAliveUntilPendingWritesComplete() {
        val gate = CompletableDeferred<Unit>()
        var switchStarted = false
        SimpleBrowser.container.tabWrites.enqueue {
            switchStarted = true
            gate.await()
        }
        config.incognitoMode = true

        val sourceIntent = Intent(Intent.ACTION_VIEW)
        val controller = Robolectric.buildActivity(MainActivity::class.java, sourceIntent).create()
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()

        // While the async redirect waits for pending tab writes, Android may advance lifecycle callbacks.
        controller.start().resume().pause().stop()

        assertTrue(switchStarted)
        assertFalse("Activity should stay alive while pending tab writes finish", activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)

        gate.complete(Unit)
        val deadline = System.currentTimeMillis() + 5000
        while (!activity.isFinishing && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(IncognitoModeMainActivity::class.java.name, started.component?.className)
        assertTrue(activity.isFinishing)
        controller.destroy()
    }
}
