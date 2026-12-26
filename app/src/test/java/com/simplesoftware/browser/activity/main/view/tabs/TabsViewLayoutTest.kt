package com.simplesoftware.browser.activity.main.view.tabs

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.browser.FakeWebEngine
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.webengine.WebEngineFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TabsViewLayoutTest {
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

    private fun createActivity() = Robolectric.buildActivity(AppCompatActivity::class.java)
        .also { it.get().setTheme(R.style.AppTheme) }
        .setup()

    private fun measureAndLayout(tabsView: TabsView, widthPx: Int, heightPx: Int) {
        tabsView.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        )
        tabsView.layout(0, 0, widthPx, heightPx)
    }

    @Test
    fun tabsViewAvoidsConstraintLayoutAndPlacesAddButtonAfterLastTab() {
        val activityController = createActivity()
        try {
            val activity = activityController.get()
            val controller = ActiveModelsRepository.get(BrowserController::class, activity)
            controller.tabsStates.add(BrowserTab(url = Config.HOME_PAGE_URL, title = "Home", position = 0))

            val tabsView = TabsView(activity)
            assertFalse(
                "TabsView should not inherit ConstraintLayout",
                ConstraintLayout::class.java.isInstance(tabsView)
            )

            val heightPx = activity.resources.getDimensionPixelSize(R.dimen.ds_size_tab_height)
            val gapPx = activity.resources.getDimensionPixelSize(R.dimen.ds_new_tab_button_gap)
            val container = FrameLayout(activity)
            container.addView(tabsView, ViewGroup.LayoutParams(1200, heightPx))
            activity.setContentView(container)

            measureAndLayout(tabsView, 1200, heightPx)

            val rvTabs = tabsView.findViewById<RecyclerView>(R.id.rvTabs)
            val btnAdd = tabsView.findViewById<View>(R.id.btnAdd)
            assertEquals(0, rvTabs.left)
            assertTrue("Expected non-zero tabs width", rvTabs.width > 0)
            assertTrue("Single tab should not fill the entire 1200px bar", rvTabs.width < 600)
            assertEquals(rvTabs.right + gapPx, btnAdd.left)
            assertEquals(heightPx, btnAdd.bottom)
        } finally {
            activityController.close()
        }
    }

    @Test
    fun tabsViewClampsOverflowingTabsToKeepAddButtonVisible() {
        val activityController = createActivity()
        try {
            val activity = activityController.get()
            val controller = ActiveModelsRepository.get(BrowserController::class, activity)
            repeat(15) { i ->
                controller.tabsStates.add(BrowserTab(url = Config.HOME_PAGE_URL, title = "Tab $i", position = i))
            }

            val tabsView = TabsView(activity)
            val heightPx = activity.resources.getDimensionPixelSize(R.dimen.ds_size_tab_height)
            val gapPx = activity.resources.getDimensionPixelSize(R.dimen.ds_new_tab_button_gap)
            val container = FrameLayout(activity)
            container.addView(tabsView, ViewGroup.LayoutParams(900, heightPx))
            activity.setContentView(container)

            measureAndLayout(tabsView, 900, heightPx)

            val rvTabs = tabsView.findViewById<RecyclerView>(R.id.rvTabs)
            val btnAdd = tabsView.findViewById<View>(R.id.btnAdd)
            assertEquals(900 - btnAdd.width - gapPx, rvTabs.width)
            assertEquals(900, btnAdd.right)
        } finally {
            activityController.close()
        }
    }

    @Test
    fun tabsViewMirrorsLayoutInRtl() {
        val activityController = createActivity()
        try {
            val activity = activityController.get()
            val controller = ActiveModelsRepository.get(BrowserController::class, activity)
            controller.tabsStates.add(BrowserTab(url = Config.HOME_PAGE_URL, title = "Home", position = 0))

            val tabsView = TabsView(activity)
            tabsView.layoutDirection = View.LAYOUT_DIRECTION_RTL
            val heightPx = activity.resources.getDimensionPixelSize(R.dimen.ds_size_tab_height)
            val gapPx = activity.resources.getDimensionPixelSize(R.dimen.ds_new_tab_button_gap)
            val container = FrameLayout(activity)
            container.addView(tabsView, ViewGroup.LayoutParams(1200, heightPx))
            activity.setContentView(container)

            measureAndLayout(tabsView, 1200, heightPx)

            val rvTabs = tabsView.findViewById<RecyclerView>(R.id.rvTabs)
            val btnAdd = tabsView.findViewById<View>(R.id.btnAdd)
            assertEquals(1200, rvTabs.right)
            assertEquals(rvTabs.left - gapPx, btnAdd.right)
        } finally {
            activityController.close()
        }
    }
}
