package com.simplesoftware.browser.activity.main.view.tabs

import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TabsAdapterTest {
    private fun createActivity() = Robolectric.buildActivity(AppCompatActivity::class.java)
        .also { it.get().setTheme(R.style.AppTheme) }
        .setup()

    @Test
    fun activityMainStartsActionBarGone() {
        val controller = createActivity()
        try {
            val root = controller.get().layoutInflater.inflate(R.layout.activity_main, null, false)
            val actionBar = root.findViewById<View>(R.id.rlActionBar)
            assertEquals(View.GONE, actionBar.visibility)
        } finally {
            controller.close()
        }
    }

    @Test
    fun payloadUpdateRebindsTitleAndListenersTrackLatestTab() {
        val activityController = createActivity()
        try {
            val activity = activityController.get()
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            val tabsView = TabsView(activity)
            val adapter = TabsAdapter(tabsView)
            var selectedIndex = -1
            var menuTab: BrowserTab? = null
            var previewedIndex = -1
            adapter.listener = object : TabsAdapter.Listener {
                override fun onTitleChanged(index: Int) { previewedIndex = index }
                override fun onTitleSelected(index: Int) { selectedIndex = index }
                override fun onAddNewTabSelected() {}
                override fun showTabMenu(tab: BrowserTab, view: View) { menuTab = tab }
            }

            val holder = adapter.onCreateViewHolder(parent, 0)
            parent.addView(holder.vb.root)
            holder.vb.root.layout(0, 0, 200, 48)
            assertTrue(holder.vb.root.requestFocus())

            val tab1 = BrowserTab(url = Config.HOME_PAGE_URL, title = "Home", position = 0)
            holder.bind(tab1, isPayloadUpdate = false)
            assertEquals("Home", holder.vb.tvTitle.text.toString())
            assertSame(tab1, holder.vb.root.tag)

            // Payload update updates title in place and keeps same view holder
            tab1.title = "Updated Home"
            holder.bind(tab1, isPayloadUpdate = true)
            assertEquals("Updated Home", holder.vb.tvTitle.text.toString())

            // Rebinding holder to a different tab updates listener dispatch without reallocating listeners
            val tab2 = BrowserTab(url = Config.HOME_PAGE_URL, title = "Second", position = 1)
            holder.bind(tab2, isPayloadUpdate = false)

            holder.vb.root.performClick()
            assertEquals(1, selectedIndex)

            holder.vb.root.performLongClick()
            assertSame(tab2, menuTab)

            menuTab = null
            val downEvent = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
            assertTrue(holder.vb.root.dispatchKeyEvent(downEvent))
            assertSame(tab2, menuTab)

            val rightEvent = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertFalse(holder.vb.root.dispatchKeyEvent(rightEvent))

            holder.vb.root.onFocusChangeListener.onFocusChange(holder.vb.root, true)
            assertEquals(1, previewedIndex)
            assertSame(tab2, adapter.previewed)
        } finally {
            activityController.close()
        }
    }
}
