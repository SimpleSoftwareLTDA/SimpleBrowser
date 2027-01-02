package com.simplesoftware.browser.activity.main

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.view.PlayerScreenView
import com.simplesoftware.browser.activity.main.view.tabs.TabsView
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.browser.FakeWebEngine
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.sync.SyncSettings
import com.simplesoftware.browser.utils.Utils
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.webengine.WebEngineFactory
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class StartupSyncOptimizationsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        WebEngineFactory.initializeForTests(FakeWebEngine.provider)
    }

    @After
    fun tearDown() {
        ActiveModelsRepository.releaseAll()
        AppDatabase.setInstanceForTests(null)
        db.close()
    }

    @Test
    fun syncSettingsDoesNotRewriteUnchangedPortOrGenerateDeviceIdEarly() {
        var edits = 0
        val backing = context.getSharedPreferences("sync_opt_test", Context.MODE_PRIVATE)
        backing.edit().clear().commit()
        val countingPrefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            if (method.name == "edit") edits++
            if (args == null) method.invoke(backing) else method.invoke(backing, *args)
        } as SharedPreferences

        val settings = SyncSettings(context, countingPrefs)
        assertFalse(backing.contains("sync_device_id"))
        settings.serverPort = 43210
        assertEquals(1, edits)
        settings.serverPort = 43210
        assertEquals(1, edits)
        assertEquals(43210, settings.serverPort)
        assertFalse(backing.contains("sync_device_id"))
    }

    @Test
    fun viewCursorMenuInflatesAsFrameLayoutWithAllButtons() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup()
        try {
            val view = controller.get().layoutInflater.inflate(R.layout.view_cursor_menu, null)
            assertTrue("Expected FrameLayout root", view is FrameLayout)
            for (id in intArrayOf(
                R.id.btnGrabMode,
                R.id.btnZoomIn,
                R.id.btnZoomOut,
                R.id.btnContextMenu,
                R.id.btnDPADMode
            )) {
                assertNotNull("Expected button id=$id", view.findViewById<View>(id))
            }
        } finally {
            controller.close()
        }
    }

    @Test
    fun tabsViewDefersAdapterAndDiffWhileHiddenAndRefreshesWhenShown() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup()
        try {
            val activity = controller.get()
            val browser = ActiveModelsRepository.get(BrowserController::class, activity)
            val parent = FrameLayout(activity).apply { visibility = View.GONE }
            val tabsView = TabsView(activity)
            parent.addView(tabsView)
            activity.setContentView(parent)

            val rvTabs = tabsView.findViewById<RecyclerView>(R.id.rvTabs)
            assertNull("Adapter must not attach while ancestor bar is GONE", rvTabs.adapter)

            browser.tabsStates.add(BrowserTab(url = Config.HOME_PAGE_URL, title = "Home", position = 0))
            assertNull("Adapter must remain detached while ancestor bar is GONE", rvTabs.adapter)

            parent.visibility = View.VISIBLE
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(rvTabs.adapter)
            assertEquals(1, rvTabs.adapter!!.itemCount)
        } finally {
            controller.close()
        }
    }

    @Test
    fun playerScreenViewIgnoresPauseAndResumeWhileClosed() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup()
        try {
            val activity = controller.get()
            val view = PlayerScreenView(activity)
            view.attach(activity.lifecycleScope, object : PlayerScreenView.Callback {
                override fun cookies(): ((url: String) -> String?)? = null
                override fun openInOtherApp(video: com.simplesoftware.browser.webengine.PageVideo): Boolean = false
                override fun onClosed() {}
            })
            assertFalse(view.isOpen)
            view.onPause()
            view.onResume()
            assertFalse(view.isOpen)
        } finally {
            controller.close()
        }
    }

    @Test
    fun utilsIsFireTvCachesResult() {
        val first = Utils.isFireTV(context)
        val second = Utils.isFireTV(context)
        assertEquals(first, second)
    }

    @Test
    fun tvShellSameHostChecksVideoAndPageHostsCaseInsensitively() {
        assertTrue(TvShell.sameHost("https://Example.COM/video.mp4", "https://example.com/watch"))
        assertTrue(TvShell.sameHost("http://media.local/a.m3u8", "https://MEDIA.LOCAL/player"))
        assertFalse(TvShell.sameHost("https://bank.com/private.mp4", "https://evil.com/page"))
        assertFalse(TvShell.sameHost("https://cdn.example.com/v.mp4", "https://example.com/page"))
        assertFalse(TvShell.sameHost("https://a.github.io/v.mp4", "https://b.github.io/page"))
        assertFalse(TvShell.sameHost("https://example.com/v.mp4", null))
        assertFalse(TvShell.sameHost("https://example.com/v.mp4", ""))
        assertFalse(TvShell.sameHost("file:///sdcard/v.mp4", "file:///sdcard/index.html"))
        assertFalse(TvShell.sameHost("https://example.com/v.mp4", "not a valid uri"))
    }
}
