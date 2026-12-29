package com.simplesoftware.browser.activity.main.view

import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.SettingsModel
import com.simplesoftware.browser.activity.main.dialogs.favorites.FavoriteEditorDialog
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.model.FavoriteItem
import com.simplesoftware.browser.singleton.AppDatabase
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
class HomeScreenViewTest {
    private lateinit var db: AppDatabase
    private lateinit var activity: AppCompatActivity
    private lateinit var controller: BrowserController
    private lateinit var settingsModel: SettingsModel
    private val config get() = AppContext.provideConfig()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        config.homePageMode = Config.HomePageMode.HOME_PAGE
        config.homePageLinksMode = Config.HomePageLinksMode.BOOKMARKS
        config.initialBookmarksSuggestionsLoaded = true
        activity = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup().get()
        controller = BrowserController()
        settingsModel = SettingsModel()
    }

    @After
    fun tearDown() {
        controller.clear()
        AppDatabase.setInstanceForTests(null)
        db.close()
    }

    @Test
    fun normalizeUrlValidatesAndAddsHttps() {
        assertNull(FavoriteEditorDialog.normalizeUrl(""))
        assertNull(FavoriteEditorDialog.normalizeUrl("   "))
        assertNull(FavoriteEditorDialog.normalizeUrl("not a url"))
        assertNull(FavoriteEditorDialog.normalizeUrl("javascript:alert(1)"))
        assertEquals("https://example.com", FavoriteEditorDialog.normalizeUrl("example.com"))
        assertEquals("http://tv.local:8080/app", FavoriteEditorDialog.normalizeUrl("http://tv.local:8080/app"))
    }

    @Test
    fun searchTemplateValidationRejectsInvalidTemplates() {
        assertFalse(HomeScreenView.isValidSearchTemplate(""))
        assertFalse(HomeScreenView.isValidSearchTemplate("https://example.com/search"))
        assertFalse(HomeScreenView.isValidSearchTemplate("ftp://example.com/?q=[query]"))
        assertFalse(HomeScreenView.isValidSearchTemplate("https://example.com/?q= [query]"))
        assertTrue(HomeScreenView.isValidSearchTemplate("https://example.com/search?q=[query]"))
    }

    @Test
    fun favoriteEditorDialogShowsVisibleFieldsAndRejectsBlankUrlWithoutMutatingItem() {
        val item = FavoriteItem().apply {
            title = "Initial"
            url = "https://initial.example/"
        }
        var saved: FavoriteItem? = null
        val dialog = FavoriteEditorDialog(activity, object : FavoriteEditorDialog.Callback {
            override fun onDone(item: FavoriteItem) {
                saved = item
            }
        }, item).show()

        val etTitle = dialog.findViewById<EditText>(R.id.etTitle)!!
        val etUrl = dialog.findViewById<EditText>(R.id.etUrl)!!
        assertEquals(View.VISIBLE, etTitle.visibility)
        assertEquals(View.VISIBLE, etUrl.visibility)

        etUrl.setText("")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dialog.isShowing)
        assertNotNull(etUrl.error)
        assertNull(saved)
        assertEquals("https://initial.example/", item.url)

        etTitle.setText("Updated")
        etUrl.setText("example.org")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
        assertNotNull(saved)
        assertEquals("Updated", saved?.title)
        assertEquals("https://example.org", saved?.url)
    }

    @Test
    fun gridShowsAllBookmarksBeyondEightAndHidesAddAndMoreInHistoryMode() = runBlocking {
        for (i in 0 until 10) {
            db.favoritesDao().insert(FavoriteItem().apply {
                title = "Site $i"
                url = "https://site$i.example/path?q=1"
                order = i
                homePageBookmark = true
            })
        }
        controller.homePageLinks.load()

        val homeView = HomeScreenView(activity)
        activity.setContentView(homeView)
        homeView.attach(activity, controller, settingsModel, compact = false, callback = object : HomeScreenView.Callback {
            override fun openUrl(url: String) {}
            override fun openInNewTab(url: String) {}
            override fun search(text: String) {}
            override fun startVoiceSearch() {}
        })
        homeView.measure(
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
        )
        homeView.layout(0, 0, 1280, 720)
        shadowOf(Looper.getMainLooper()).idle()

        val rv = homeView.findViewById<RecyclerView>(R.id.rvTiles)
        val tvEmpty = homeView.findViewById<TextView>(R.id.tvEmpty)
        // 10 bookmarks + 1 Add shortcut tile
        assertEquals(11, rv.adapter!!.itemCount)
        assertFalse(tvEmpty.isVisible)

        // First tile displays clean domain instead of raw URL with query params, and shows the options button
        val firstHolder = rv.findViewHolderForAdapterPosition(0)!!
        assertEquals("site0.example", firstHolder.itemView.findViewById<TextView>(R.id.tvSubtitle).text.toString())
        assertTrue(firstHolder.itemView.findViewById<View>(R.id.ibMore).isVisible)

        // Switching to LATEST_HISTORY with empty history hides Add shortcut and shows empty state
        config.homePageLinksMode = Config.HomePageLinksMode.LATEST_HISTORY
        controller.homePageLinks.load()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, rv.adapter!!.itemCount)
        assertTrue(tvEmpty.isVisible)

        // Switching to LATEST_HISTORY with history items keeps Add shortcut and ibMore hidden
        db.historyDao().insert(com.simplesoftware.browser.model.HistoryItem().apply {
            title = "History Site"
            url = "https://history.example/page"
            time = System.currentTimeMillis()
        })
        controller.homePageLinks.load()
        shadowOf(Looper.getMainLooper()).idle()
        rv.layout(0, 0, 1280, 720)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, rv.adapter!!.itemCount)
        assertFalse(tvEmpty.isVisible)
        val historyHolder = rv.findViewHolderForAdapterPosition(0)!!
        assertFalse(historyHolder.itemView.findViewById<View>(R.id.ibMore).isVisible)

        // focusDefault() focuses the first shortcut tile rather than the search input or engine selector
        assertTrue(homeView.focusDefault())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(historyHolder.itemView.hasFocus())

        // Switching back with bookmarks restores them cleanly
        config.homePageLinksMode = Config.HomePageLinksMode.BOOKMARKS
        controller.homePageLinks.load()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(11, rv.adapter!!.itemCount)
        assertFalse(tvEmpty.isVisible)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "night")
    fun darkModeUsesPureBlackBackgroundAndWindowBackground() {
        val darkActivity = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup().get()
        val typedValue = android.util.TypedValue()
        assertTrue(darkActivity.theme.resolveAttribute(R.attr.tbColorDsBgPage, typedValue, true))
        assertEquals(android.graphics.Color.BLACK, typedValue.data)
        assertTrue(darkActivity.theme.resolveAttribute(android.R.attr.windowBackground, typedValue, true))
        assertEquals(android.graphics.Color.BLACK, typedValue.data)
        assertTrue(darkActivity.theme.resolveAttribute(R.attr.tbColorDsSurface, typedValue, true))
        assertEquals(android.graphics.Color.parseColor("#0E0E12"), typedValue.data)
        assertTrue(darkActivity.theme.resolveAttribute(R.attr.tbColorDsAccent, typedValue, true))
        assertEquals(android.graphics.Color.parseColor("#DFB15B"), typedValue.data)
        assertTrue(darkActivity.theme.resolveAttribute(R.attr.tbColorDsFocus, typedValue, true))
        assertEquals(android.graphics.Color.parseColor("#F6E0A4"), typedValue.data)
        assertTrue(darkActivity.theme.resolveAttribute(R.attr.tbColorDsOnBadge, typedValue, true))
        assertEquals(android.graphics.Color.BLACK, typedValue.data)
        val homeView = HomeScreenView(darkActivity)
        assertEquals(android.graphics.Color.BLACK, (homeView.background as android.graphics.drawable.ColorDrawable).color)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "notnight")
    fun lightModeKeepsLightPageBackground() {
        val lightActivity = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup().get()
        val typedValue = android.util.TypedValue()
        assertTrue(lightActivity.theme.resolveAttribute(R.attr.tbColorDsBgPage, typedValue, true))
        assertEquals(android.graphics.Color.parseColor("#EDF6FF"), typedValue.data)
        assertTrue(lightActivity.theme.resolveAttribute(R.attr.tbColorDsAccent, typedValue, true))
        assertEquals(android.graphics.Color.parseColor("#48A0FF"), typedValue.data)
    }
}
