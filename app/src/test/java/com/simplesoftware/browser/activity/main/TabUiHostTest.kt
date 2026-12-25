package com.simplesoftware.browser.activity.main

import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.room.Room
import com.simplesoftware.browser.R
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.browser.FakeWebEngine
import com.simplesoftware.browser.webengine.WebEngineFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class TabUiHostTest {
    private lateinit var db: AppDatabase
    private lateinit var controller: BrowserController
    private lateinit var activity: AppCompatActivity

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        WebEngineFactory.initializeForTests(FakeWebEngine.provider)
        controller = BrowserController()
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
    }

    @After
    fun tearDown() {
        controller.clear()
        AppDatabase.setInstanceForTests(null)
        db.close()
    }

    @Test
    fun onShareUrlRequestedUsesResolvedSubjectString() {
        val screen = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(TabUiHost.Screen::class.java)
        ) { _, _, _ -> null } as TabUiHost.Screen
        val host = TabUiHost(
            activity = activity,
            tab = BrowserTab(url = "https://example.com"),
            controller = controller,
            downloadLauncher = DownloadLauncher(activity, {}, {}),
            screen = screen
        )

        host.onShareUrlRequested("https://example.com/page")

        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        assertEquals(activity.getString(R.string.share_url), intent.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals("https://example.com/page", intent.getStringExtra(Intent.EXTRA_TEXT))
    }
}
