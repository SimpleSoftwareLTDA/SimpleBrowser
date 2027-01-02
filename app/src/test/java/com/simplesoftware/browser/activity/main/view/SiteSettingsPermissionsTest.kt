package com.simplesoftware.browser.activity.main.view

import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.browser.CurrentTabState
import com.simplesoftware.browser.browser.SiteConnection
import com.simplesoftware.browser.webengine.SitePermission
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SiteSettingsPermissionsTest {
    @Test
    fun permissionsRowShowsOnlyWhenSiteHoldsGrantsAndUpdatesFocusChain() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        val view = SiteSettingsView(activity)

        val base = CurrentTabState(
            host = "example.com",
            connection = SiteConnection.SECURE,
            siteViewAvailable = true,
            siteDataClearable = true
        )
        view.render(base)
        assertEquals(View.GONE, view.findViewById<View>(R.id.llPermissions).visibility)
        assertEquals(R.id.llClearData, view.findViewById<View>(R.id.llSiteView).nextFocusDownId)
        assertEquals(R.id.llSiteView, view.findViewById<View>(R.id.llClearData).nextFocusUpId)

        var revoked = false
        view.callback = object : SiteSettingsView.Callback {
            override fun toggleAdBlock() {}
            override fun choosePopupBlockLevel() {}
            override fun chooseSiteView() {}
            override fun clearSiteData() {}
            override fun revokePermissions() { revoked = true }
        }
        view.render(base.copy(sitePermissions = setOf(SitePermission.MICROPHONE, SitePermission.CAMERA, SitePermission.LOCATION)))
        val row = view.findViewById<View>(R.id.llPermissions)
        assertEquals(View.VISIBLE, row.visibility)
        val caption = view.findViewById<android.widget.TextView>(R.id.tvPermissionsValue).text.toString()
        assertEquals(true, caption.contains(activity.getString(R.string.location)))
        assertEquals(R.id.llPermissions, view.findViewById<View>(R.id.llSiteView).nextFocusDownId)
        assertEquals(R.id.llPermissions, view.findViewById<View>(R.id.llClearData).nextFocusUpId)
        row.performClick()
        assertEquals(true, revoked)
    }
}
