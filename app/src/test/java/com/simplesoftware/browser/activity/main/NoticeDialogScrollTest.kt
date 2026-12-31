package com.simplesoftware.browser.activity.main

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/** The license and third-party notices of About scroll with the D-pad */
@RunWith(RobolectricTestRunner::class)
class NoticeDialogScrollTest {
    private val activity: AppCompatActivity = Robolectric.buildActivity(AppCompatActivity::class.java)
        .also { it.get().setTheme(R.style.AppTheme) }
        .setup().get()

    private fun showLicense(): Pair<AlertDialog, ScrollView> {
        val text = activity.assets.open("notices/THIRD-PARTY.md").bufferedReader().use { it.readText() }
        val dialog = showNoticeDialog(activity, "Third-party notices", text)
        ShadowLooper.idleMainLooper()
        val scroll = findScrollView(dialog.window!!.decorView)!!
        //a TV sized window: the text is taller than the visible area
        val decor = dialog.window!!.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1280, 720)
        ShadowLooper.idleMainLooper()
        return dialog to scroll
    }

    private fun findScrollView(view: View): ScrollView? {
        if (view is ScrollView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findScrollView(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun press(dialog: AlertDialog, keyCode: Int) {
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun theScrollViewHoldsTheFocusInsteadOfTheSelectableText() {
        val (dialog, scroll) = showLicense()
        val text = scroll.getChildAt(0) as TextView
        assertTrue("text taller than the view", text.height > scroll.height)
        assertTrue("ScrollView focused, focused=" + scroll.findFocus()?.javaClass?.simpleName, scroll.isFocused)
        assertFalse("selectable text must not take the focus", text.isFocused)
        //DPAD_DOWN must scroll, not move the focus into the selectable text
        press(dialog, KeyEvent.KEYCODE_DPAD_DOWN)
        val focused = dialog.window!!.decorView.findFocus()
        assertTrue("ScrollView keeps the focus after DPAD_DOWN, focused=" + focused?.javaClass?.simpleName, scroll.isFocused)
        assertFalse("selectable text must not take the focus on DPAD_DOWN", text.isFocused)
    }

    @Test
    fun dpadDownAndUpScrollTheNotice() {
        val (dialog, scroll) = showLicense()
        assertEquals(0, scroll.scrollY)
        press(dialog, KeyEvent.KEYCODE_DPAD_DOWN)
        val down = scroll.scrollY
        assertTrue("DPAD_DOWN scrolls down, scrollY=" + down, down > 0)
        press(dialog, KeyEvent.KEYCODE_DPAD_UP)
        assertTrue("DPAD_UP scrolls up, scrollY=" + scroll.scrollY, scroll.scrollY < down)
    }

    @Test
    fun whatsNewDialogScrollsWithDpadAndHidesVersionSummary() {
        val longNotes = (1..30).joinToString("\n") { "- Improvement item $it for TV users" }
        val dialog = showWhatsNewDialog(activity, "What's new", "## 1.2.5\n\n$longNotes")
        ShadowLooper.idleMainLooper()
        val summary = dialog.findViewById<TextView>(R.id.tvVersionSummary)!!
        val scroll = dialog.findViewById<ScrollView>(R.id.scrollChanges)!!
        assertEquals(View.GONE, summary.visibility)
        val decor = dialog.window!!.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1280, 720)
        ShadowLooper.idleMainLooper()
        assertTrue("ScrollView focused", scroll.isFocused)
        press(dialog, KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("DPAD_DOWN scrolls What's new", scroll.scrollY > 0)
        dialog.dismiss()
    }
}
