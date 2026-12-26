package com.simplesoftware.browser.activity.main.view.tabs

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.room.Room
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.browser.FakeWebEngine
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.singleton.FaviconsPool
import com.simplesoftware.browser.webengine.WebEngineFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class TabsAdapterTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private lateinit var originalDelegate: FaviconsPool.DatabaseDelegate
    private lateinit var originalFetcher: FaviconsPool.Fetcher
    private val faviconStored = ConcurrentHashMap<String, CountDownLatch>()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        WebEngineFactory.initializeForTests(FakeWebEngine.provider)
        FaviconsPool.clear()
        File(FaviconsPool.favIconsDir()).deleteRecursively()
        originalDelegate = FaviconsPool.databaseDelegate
        originalFetcher = FaviconsPool.fetcher
        faviconStored.clear()
        FaviconsPool.databaseDelegate = object : FaviconsPool.DatabaseDelegate {
            override suspend fun setFavicon(host: String, fileName: String) {
                faviconStoredLatch(host).countDown()
            }
        }
    }

    @After
    fun tearDown() {
        FaviconsPool.databaseDelegate = originalDelegate
        FaviconsPool.fetcher = originalFetcher
        FaviconsPool.clear()
        AppDatabase.setInstanceForTests(null)
        db.close()
    }

    private fun createActivity() = Robolectric.buildActivity(AppCompatActivity::class.java)
        .also { it.get().setTheme(R.style.AppTheme) }
        .setup()

    @Test
    fun payloadUpdateUsesAdapterOverloadAndListenersTrackLatestTab() {
        val activityController = createActivity()
        val browserController = BrowserController()
        try {
            val activity = activityController.get()
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            val tabsView = TabsView(activity)
            val adapter = TabsAdapter(tabsView)
            adapter.controller = browserController

            var selectedIndex = -1
            var menuTab: BrowserTab? = null
            var previewedIndex = -1
            adapter.listener = object : TabsAdapter.Listener {
                override fun onTitleChanged(index: Int) { previewedIndex = index }
                override fun onTitleSelected(index: Int) { selectedIndex = index }
                override fun onAddNewTabSelected() {}
                override fun showTabMenu(tab: BrowserTab, view: View) { menuTab = tab }
            }

            val tab1 = BrowserTab(url = Config.HOME_PAGE_URL, title = "Home", position = 0)
            browserController.tabsStates.add(tab1)
            adapter.onTabListChanged()

            val holder = adapter.onCreateViewHolder(parent, 0)
            parent.addView(holder.vb.root)
            holder.vb.root.layout(0, 0, 200, 48)
            assertTrue(holder.vb.root.requestFocus())

            adapter.onBindViewHolder(holder, 0)
            assertEquals("Home", holder.vb.tvTitle.text.toString())
            assertSame(tab1, holder.vb.root.tag)

            // Update title through the 3-arg payload overload used by RecyclerView
            tab1.title = "Updated Home"
            adapter.onBindViewHolder(holder, 0, mutableListOf(TabsAdapter.PAYLOAD_UPDATE))
            assertEquals("Updated Home", holder.vb.tvTitle.text.toString())

            // Rebinding holder to a different tab updates listener dispatch without reallocating listeners
            val tab2 = BrowserTab(url = Config.HOME_PAGE_URL, title = "Second", position = 1)
            browserController.tabsStates.add(tab2)
            adapter.onTabListChanged()
            adapter.onBindViewHolder(holder, 1)

            holder.vb.root.performClick()
            assertEquals(1, selectedIndex)

            holder.vb.root.performLongClick()
            assertSame(tab2, menuTab)

            menuTab = null
            assertTrue(holder.vb.root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            assertSame(tab2, menuTab)
            assertFalse(holder.vb.root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))

            holder.vb.root.onFocusChangeListener.onFocusChange(holder.vb.root, true)
            assertEquals(1, previewedIndex)
            assertSame(tab2, adapter.previewed)
        } finally {
            browserController.clear()
            activityController.close()
        }
    }

    @Test
    fun holdersShareOvalOutlineProviderAndBindCachedFaviconSynchronously() {
        val activityController = createActivity()
        val browserController = BrowserController()
        try {
            val cachedIcon = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            val fetchCalls = AtomicInteger(0)
            FaviconsPool.fetcher = FaviconsPool.Fetcher {
                fetchCalls.incrementAndGet()
                cachedIcon
            }
            // Warm the in-memory favicon cache before binding the holder
            val loaded = runBlocking { FaviconsPool.get("https://cached.example/page") }
            assertSame(cachedIcon, loaded)
            assertSame(cachedIcon, FaviconsPool.cachedBitmap("cached.example"))
            assertEquals(1, fetchCalls.get())

            val activity = activityController.get()
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            val adapter = TabsAdapter(TabsView(activity))
            adapter.controller = browserController

            val holder1 = adapter.onCreateViewHolder(parent, 0)
            val holder2 = adapter.onCreateViewHolder(parent, 0)
            assertSame(TabsAdapter.OVAL_OUTLINE_PROVIDER, holder1.vb.ivFavicon.outlineProvider)
            assertSame(holder1.vb.ivFavicon.outlineProvider, holder2.vb.ivFavicon.outlineProvider)

            val tab = BrowserTab(url = "https://cached.example/other", title = "Cached", position = 0)
            browserController.tabsStates.add(tab)
            adapter.onTabListChanged()
            adapter.onBindViewHolder(holder1, 0)

            // Applied synchronously from cache without triggering a new fetch or waiting for looper work
            val drawable = holder1.vb.ivFavicon.drawable as? BitmapDrawable
            assertSame(cachedIcon, drawable?.bitmap)
            assertEquals(1, fetchCalls.get())
        } finally {
            browserController.clear()
            activityController.close()
        }
    }

    @Test
    fun detachedCachedHolderReceivesFaviconAndRecyclePreventsStaleApply() {
        val activityController = createActivity()
        val browserController = BrowserController()
        val releaseFetch = CountDownLatch(1)
        val fetchStarted = CountDownLatch(1)
        val recycleGate = CountDownLatch(1)
        val fetchedIcon = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        FaviconsPool.fetcher = FaviconsPool.Fetcher {
            fetchStarted.countDown()
            releaseFetch.await(5, TimeUnit.SECONDS)
            fetchedIcon
        }
        try {
            val activity = activityController.get()
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            val adapter = TabsAdapter(TabsView(activity))
            adapter.controller = browserController

            val tab = BrowserTab(url = "https://slow.example/", title = "Slow", position = 0)
            browserController.tabsStates.add(tab)
            adapter.onTabListChanged()

            // Detached holder (e.g., in RecyclerView view cache) still receives favicon when URL matches
            val detachedHolder = adapter.onCreateViewHolder(parent, 0)
            adapter.onBindViewHolder(detachedHolder, 0)
            awaitLatch(fetchStarted)
            // Join the in-flight load while fetch is gated: a later FaviconsPool.get can
            // return from the cache before store() and the shared deferred finish.
            val slowLoad = startPoolLoad("https://slow.example/")
            releaseFetch.countDown()
            awaitLatch(faviconStoredLatch("slow.example"))
            awaitLatch(slowLoad.done)
            slowLoad.failure.get()?.let { throw it }
            awaitHolderFavicon(detachedHolder, fetchedIcon)
            assertSame(fetchedIcon, holderFavicon(detachedHolder))

            // Recycle clears boundTab, so a load that finishes later must not apply a stale icon
            val recycleFetchStarted = CountDownLatch(1)
            val recycledIcon = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            FaviconsPool.fetcher = FaviconsPool.Fetcher {
                recycleFetchStarted.countDown()
                recycleGate.await(5, TimeUnit.SECONDS)
                recycledIcon
            }
            val slowTab2 = BrowserTab(url = "https://recycle.example/", title = "Recycle", position = 1)
            browserController.tabsStates.add(slowTab2)
            adapter.onTabListChanged()
            adapter.onBindViewHolder(detachedHolder, 1)
            awaitLatch(recycleFetchStarted)
            adapter.onViewRecycled(detachedHolder)
            val recycleLoad = startPoolLoad("https://recycle.example/")
            recycleGate.countDown()
            awaitLatch(faviconStoredLatch("recycle.example"))
            awaitLatch(recycleLoad.done)
            recycleLoad.failure.get()?.let { throw it }
            idleMain()
            assertNotSame(recycledIcon, holderFavicon(detachedHolder))
        } finally {
            releaseFetch.countDown()
            recycleGate.countDown()
            browserController.clear()
            activityController.close()
        }
    }

    private fun holderFavicon(holder: TabsAdapter.TabViewHolder): Bitmap? =
        (holder.vb.ivFavicon.drawable as? BitmapDrawable)?.bitmap

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun faviconStoredLatch(host: String) =
        faviconStored.getOrPut(host) { CountDownLatch(1) }

    /**
     * Starts FaviconsPool.get on a worker while the fetch is still gated, so this waiter joins
     * the in-flight load. get() returns immediately on a cache hit and would not wait for store().
     */
    private fun startPoolLoad(url: String): PoolLoad {
        val load = PoolLoad()
        load.worker = thread(name = "favicon-pool-load") {
            try {
                runBlocking { FaviconsPool.get(url) }
            } catch (t: Throwable) {
                load.failure.set(t)
            } finally {
                load.done.countDown()
            }
        }
        val deadline = System.currentTimeMillis() + 5_000L
        while (!load.done.await(0, TimeUnit.MILLISECONDS)) {
            val state = load.worker.state
            if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING ||
                state == Thread.State.BLOCKED) {
                return load
            }
            assertTrue("Timed out waiting for favicon load to start", System.currentTimeMillis() < deadline)
            idleMain()
            Thread.sleep(10)
        }
        return load
    }

    private class PoolLoad {
        lateinit var worker: Thread
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
    }

    private fun awaitHolderFavicon(holder: TabsAdapter.TabViewHolder, expected: Bitmap, timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (holderFavicon(holder) !== expected) {
            idleMain()
            assertTrue("Timed out waiting for favicon", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        }
        idleMain()
    }

    private fun awaitLatch(latch: CountDownLatch, timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!latch.await(10, TimeUnit.MILLISECONDS)) {
            idleMain()
            assertTrue("Timed out waiting for latch", System.currentTimeMillis() < deadline)
        }
    }
}
