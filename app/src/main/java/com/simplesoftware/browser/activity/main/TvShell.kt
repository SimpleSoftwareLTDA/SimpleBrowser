package com.simplesoftware.browser.activity.main

import android.animation.ValueAnimator
import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.simplesoftware.browser.utils.launchForResult
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.KeyEvent
import android.os.SystemClock
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.view.animation.DecelerateInterpolator
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.view.ActionBar
import com.simplesoftware.browser.activity.main.view.BookmarksPanelView
import com.simplesoftware.browser.activity.main.view.ClearDownloadsDialog
import com.simplesoftware.browser.activity.main.view.CursorMenuView
import com.simplesoftware.browser.activity.main.view.DownloadsPanelView
import com.simplesoftware.browser.activity.main.view.DownloadsScreenView
import com.simplesoftware.browser.activity.main.view.HistoryScreenView
import com.simplesoftware.browser.activity.main.view.HomeScreenView
import com.simplesoftware.browser.activity.main.view.PageVideoHintView
import com.simplesoftware.browser.activity.main.view.PopupMenuView
import com.simplesoftware.browser.activity.main.view.SettingsScreenView
import com.simplesoftware.browser.activity.main.view.SitePanelView
import com.simplesoftware.browser.activity.main.view.SiteSettingsView
import com.simplesoftware.browser.activity.main.view.TabMenuView
import com.simplesoftware.browser.activity.main.view.TvSyncScreenView
import com.simplesoftware.browser.activity.main.view.tabs.TabsAdapter.Listener
import com.simplesoftware.browser.browser.BrowserUiEvent
import com.simplesoftware.browser.browser.DownloadEvent
import com.simplesoftware.browser.browser.DownloadsModel
import com.simplesoftware.browser.browser.CurrentTabState
import com.simplesoftware.browser.browser.HomePageUrl
import com.simplesoftware.browser.databinding.ActivityMainBinding
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.player.PlaybackScreenOn
import com.simplesoftware.browser.model.Download
import com.simplesoftware.browser.model.PairedDevice
import com.simplesoftware.browser.sync.BookmarksBackup
import com.simplesoftware.browser.sync.BookmarksReplacer
import com.simplesoftware.browser.sync.LocalBookmarks
import com.simplesoftware.browser.sync.SyncDiscovery
import com.simplesoftware.browser.sync.SyncLink
import com.simplesoftware.browser.sync.SyncServer
import com.simplesoftware.browser.sync.SyncSettings
import com.simplesoftware.browser.sync.SyncTab
import com.simplesoftware.browser.utils.BaseAnimationListener
import com.simplesoftware.browser.utils.traceSection
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.webengine.CursorModes
import com.simplesoftware.browser.webengine.EngineUiHost
import com.simplesoftware.browser.webengine.virtualCursor
import com.simplesoftware.browser.webengine.mediaPlayback
import com.simplesoftware.browser.webengine.MediaState
import com.simplesoftware.browser.webengine.PageVideosSupport
import com.simplesoftware.browser.webengine.MediaCommand
import com.simplesoftware.browser.activity.main.view.PlayerScreenView
import com.simplesoftware.browser.webengine.DownloadRequest
import com.simplesoftware.browser.webengine.pageVideosSupport
import com.simplesoftware.browser.webengine.PageVideo
import com.simplesoftware.browser.utils.ExternalVideoPlayer
import com.simplesoftware.browser.activity.main.view.VideosPanelView
import com.simplesoftware.browser.webengine.WebEngineFactory
import com.simplesoftware.browser.widgets.NotificationView
import com.simplesoftware.browser.widgets.cursor.CursorDrawerDelegate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The TV look: the bar above the page (its row of buttons and the address, and the tabs; opened and
 * closed with Back), its panels and menus, and the virtual cursor.
 */
class TvShell(private val host: BrowserShell.Host) : BrowserShell, ActionBar.Callback {
    companion object {
        private val TAG = TvShell::class.java.simpleName

        /** Only pass cookies when the video URL and reporting page URL share the same HTTP(S) host */
        internal fun sameHost(videoUrl: String, pageUrl: String?): Boolean {
            if (pageUrl.isNullOrBlank()) return false
            val videoHost = hostOf(videoUrl) ?: return false
            val pageHost = hostOf(pageUrl) ?: return false
            return videoHost.equals(pageHost, ignoreCase = true)
        }

        private fun hostOf(url: String): String? = try {
            val uri = java.net.URI(url)
            if (!uri.scheme.equals("http", ignoreCase = true) && !uri.scheme.equals("https", ignoreCase = true)) null
            else uri.host?.takeIf { it.isNotBlank() }
        } catch (e: java.net.URISyntaxException) {
            null
        }
    }

    private val activity = host.activity
    private val controller = host.controller
    private val settingsModel = host.settingsModel
    private val lifecycleScope = activity.lifecycleScope
    private val uiHandler = Handler(Looper.getMainLooper())
    private val vb = ActivityMainBinding.inflate(activity.layoutInflater)

    override val root: View get() = vb.root
    override val tabsContainer: ViewGroup get() = vb.flWebViewContainer
    override val screenOrientation: Int get() = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

    private var pageVideoHintView: PageVideoHintView? = null
    private var phoneTypingHintView: View? = null
    private var tabMenu: TabMenuView? = null
    private var sitePanel: SitePanelView? = null
    private var bookmarksPanel: BookmarksPanelView? = null
    private var downloadsPanel: DownloadsPanelView? = null
    private var videosPanel: VideosPanelView? = null
    private var popupMenu: PopupMenuView? = null
    private var cursorMenu: CursorMenuView? = null
    private var downloadsScreen: DownloadsScreenView? = null
    private var historyScreen: HistoryScreenView? = null
    private var settingsScreen: SettingsScreenView? = null
    private var syncScreen: TvSyncScreenView? = null
    private var playerScreen: PlayerScreenView? = null
    private var homeScreen: HomeScreenView? = null

    private var lastTabState: CurrentTabState? = null
    private var latestPageVideos: List<PageVideo> = emptyList()
    private var latestPlayingVideoUrl: String? = null

    private var backDispatcher: OnBackPressedDispatcher? = null
    private var fullscreenBackCallback: OnBackPressedCallback? = null
    private var voiceSearchBackCallback: OnBackPressedCallback? = null
    private val registeredBackCallbacks = mutableListOf<OnBackPressedCallback>()

    private fun getOrCreatePageVideoHint(): PageVideoHintView =
        pageVideoHintView ?: (vb.stubPageVideoHint.inflate() as PageVideoHintView).also { view ->
            pageVideoHintView = view
        }

    private fun getOrCreatePopupMenu(): PopupMenuView =
        popupMenu ?: (vb.stubPopupMenu.inflate() as PopupMenuView).also { view ->
            view.onOpenChanged = { updatePageCovered() }
            popupMenu = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateTabMenu(): TabMenuView =
        tabMenu ?: (vb.stubTabMenu.inflate() as TabMenuView).also { view ->
            view.callback = tabMenuCallback
            view.onOpenChanged = { updatePageCovered() }
            tabMenu = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateSitePanel(): SitePanelView =
        sitePanel ?: (vb.stubSitePanel.inflate() as SitePanelView).also { view ->
            view.callback = sitePanelCallback
            view.onOpenChanged = { updatePageCovered() }
            sitePanel = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateBookmarksPanel(): BookmarksPanelView =
        bookmarksPanel ?: (vb.stubBookmarksPanel.inflate() as BookmarksPanelView).also { view ->
            view.attach(lifecycleScope, getOrCreatePopupMenu(), bookmarksCallback)
            view.onOpenChanged = { updatePageCovered() }
            bookmarksPanel = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateDownloadsPanel(): DownloadsPanelView =
        downloadsPanel ?: (vb.stubDownloadsPanel.inflate() as DownloadsPanelView).also { view ->
            view.attach(lifecycleScope, getOrCreatePopupMenu(), downloadsCallback) { showAllDownloads(it) }
            view.onOpenChanged = { updatePageCovered() }
            downloadsPanel = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateVideosPanel(): VideosPanelView =
        videosPanel ?: (vb.stubVideosPanel.inflate() as VideosPanelView).also { view ->
            view.attach(getOrCreatePopupMenu(), videosCallback)
            view.onOpenChanged = { updatePageCovered() }
            view.render(latestPageVideos)
            view.setPlaying(latestPlayingVideoUrl)
            videosPanel = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateCursorMenu(): CursorMenuView =
        cursorMenu ?: (vb.stubCursorMenu.inflate() as CursorMenuView).also { view ->
            view.onOpenChanged = { updatePageCovered() }
            cursorMenu = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateDownloadsScreen(): DownloadsScreenView =
        downloadsScreen ?: (vb.stubDownloadsScreen.inflate() as DownloadsScreenView).also { view ->
            view.attach(lifecycleScope, getOrCreatePopupMenu(), downloadsCallback, ::onDownloadsScreenClosed)
            downloadsScreen = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateHistoryScreen(): HistoryScreenView =
        historyScreen ?: (vb.stubHistoryScreen.inflate() as HistoryScreenView).also { view ->
            view.attach(lifecycleScope, getOrCreatePopupMenu(), historyCallback, ::onHistoryScreenClosed)
            historyScreen = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateSettingsScreen(): SettingsScreenView =
        settingsScreen ?: (vb.stubSettingsScreen.inflate() as SettingsScreenView).also { view ->
            view.attach(lifecycleScope, getOrCreatePopupMenu(), settingsCallback, ::onSettingsClosed)
            settingsScreen = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateSyncScreen(): TvSyncScreenView =
        syncScreen ?: (vb.stubSyncScreen.inflate() as TvSyncScreenView).also { view ->
            view.attach(lifecycleScope, syncScreenCallback)
            syncScreen = view
            reregisterBackCallbacks()
        }

    private fun getOrCreateHomeScreen(): HomeScreenView =
        homeScreen ?: (vb.stubHomeScreen.inflate() as HomeScreenView).also { view ->
            view.attach(activity, controller, settingsModel, compact = false, callback = homeScreenCallback)
            homeScreen = view
        }

    private val homeScreenCallback = object : HomeScreenView.Callback {
        override fun openUrl(url: String) = host.navigate(url)
        override fun openInNewTab(url: String) {
            host.openInNewTab(url, controller.tabsStates.size)
        }
        override fun search(text: String) = host.search(text)
        override fun startVoiceSearch() = host.commands.startVoiceSearch()
    }

    private fun getOrCreatePlayerScreen(): PlayerScreenView =
        playerScreen ?: (vb.stubPlayerScreen.inflate() as PlayerScreenView).also { view ->
            view.attach(lifecycleScope, playerCallback)
            playerScreen = view
            reregisterBackCallbacks()
        }

    private val progressBarHideAnim: Animation by lazy {
        AnimationUtils.loadAnimation(activity, android.R.anim.fade_out).apply {
            setAnimationListener(object : BaseAnimationListener() {
                override fun onAnimationEnd(animation: Animation) {
                    vb.progressBar.visibility = View.GONE
                }
            })
        }
    }

    private val progressBarHideRunnable: Runnable = Runnable {
        vb.progressBar.startAnimation(progressBarHideAnim)
    }

    private val displayThumbnailRunnable = object : Runnable {
        var tabState: BrowserTab? = null
        override fun run() {
            tabState?.let {
                lifecycleScope.launch(Dispatchers.Main) {
                    displayThumbnail(it)
                }
            }
        }
    }

    private val tabsListener = object : Listener {
        override fun onTitleChanged(index: Int) {
            Log.d(TAG, "onTitleChanged: $index")
            val tab = tabByTitleIndex(index)
            vb.vActionBar.setAddressBoxText(tab?.url ?: "")
            uiHandler.removeCallbacks(displayThumbnailRunnable)
            displayThumbnailRunnable.tabState = tab
            uiHandler.postDelayed(displayThumbnailRunnable, 200)
        }

        override fun onTitleSelected(index: Int) {
            syncTabWithTitles()
            hideMenuOverlay()
        }

        override fun onAddNewTabSelected() {
            openHomeTab(controller.tabsStates.size)
        }

        override fun showTabMenu(tab: BrowserTab, view: View) {
            setTabOptionsHintAnchor(null)
            vb.llTabOptionsHint.visibility = View.GONE
            getOrCreateTabMenu().show(tab, view, controller.tabsStates.indexOf(tab), controller.tabsStates.size)
        }
    }

    private val tabMenuCallback = object : TabMenuView.Callback {
        override fun closeTab(tab: BrowserTab) = closeTabInPlace(tab)

        override fun closeOtherTabs(tab: BrowserTab) {
            //the kept tab becomes the current one; the bar stays open
            controller.closeOtherTabs(tab)
            vb.vTabs.post { vb.vTabs.focusTab(tab) }
        }

        override fun openNewTabToTheRight(tab: BrowserTab) {
            openHomeTab(controller.tabsStates.indexOf(tab) + 1)
        }

        override fun moveTab(tab: BrowserTab, offset: Int) {
            if (!controller.moveTab(tab, offset)) return
            //the tab keeps its view (and the focus) when it moves; the tab it traded places with stays in view
            vb.vTabs.post {
                vb.vTabs.focusTab(tab)
                vb.vTabs.scrollToShow(controller.tabsStates.indexOf(tab) - offset)
            }
        }
    }

    /** Opens a tab with the home page at [index] */
    private fun openHomeTab(index: Int) {
        host.openInNewTab(settingsModel.homePage, index)
    }

    /**
     * Closes the tab of the strip, not necessarily the current one. The bar stays open (to close more
     * tabs), and the focus goes to the tab that takes its place (the next one, the previous one if it was
     * the last), before the tab is removed: the strip loses the focus if the focused view is removed.
     */
    private fun closeTabInPlace(tab: BrowserTab) {
        val tabs = controller.tabsStates
        val index = tabs.indexOf(tab)
        if (index == -1) return
        val neighbour = tabs.getOrNull(index + 1) ?: tabs.getOrNull(index - 1)
        if (neighbour != null) {
            vb.vTabs.focusTab(neighbour)
        }
        controller.closeTab(tab)
        //closing the only tab opens a new one with the home page
        val focusTarget = neighbour ?: controller.currentTab.value
        if (focusTarget != null) {
            vb.vTabs.post { vb.vTabs.focusTab(focusTarget) }
        }
        val name = tab.title.ifEmpty { tab.url }
        NotificationView.show(vb.rlRoot, R.drawable.ic_close, activity.getString(R.string.tab_closed, name))
    }

    /** Tracks the requested overlay state so a deferred pre-draw animation cannot re-show after hide */
    private var menuWantedVisible = false
    private val overlayInterpolator = DecelerateInterpolator()

    /** The focused tab of the strip that the "Tab options" hint is under (Down opens its menu) */
    private var tabOptionsHintAnchor: View? = null
    private var tabOptionsHintListenerAttached = false
    private var tabOptionsHintFocusListenerAttached = false
    private val tmpTabPosition = IntArray(2)
    private val tmpRootPosition = IntArray(2)
    private val tabHintOffsetX = activity.resources.getDimensionPixelSize(R.dimen.ds_tab_hint_offset_x)
    private val tabHintOffsetY = activity.resources.getDimensionPixelSize(R.dimen.ds_tab_hint_offset_y)

    private fun syncTabOptionsHintFocusListener(attachedAllowed: Boolean = true) {
        val shouldAttach = attachedAllowed && menuWantedVisible && vb.rlActionBar.isVisible
        if (shouldAttach == tabOptionsHintFocusListenerAttached) return
        val observer = vb.rlRoot.viewTreeObserver
        if (!observer.isAlive) {
            tabOptionsHintFocusListenerAttached = false
            return
        }
        if (shouldAttach) {
            observer.addOnGlobalFocusChangeListener(tabOptionsHintFocusListener)
            tabOptionsHintFocusListenerAttached = true
        } else {
            observer.removeOnGlobalFocusChangeListener(tabOptionsHintFocusListener)
            tabOptionsHintFocusListenerAttached = false
        }
    }

    private fun setTabOptionsHintAnchor(anchor: View?) {
        tabOptionsHintAnchor = anchor
        syncTabOptionsHintListener()
    }

    private fun syncTabOptionsHintListener(attachedAllowed: Boolean = true) {
        val shouldAttach = attachedAllowed && tabOptionsHintAnchor != null
        if (shouldAttach == tabOptionsHintListenerAttached) return
        val rvTabs = vb.vTabs.tabsRecyclerView
        if (shouldAttach) {
            rvTabs.addOnScrollListener(tabOptionsHintScrollListener)
            rvTabs.addOnLayoutChangeListener(tabOptionsHintLayoutListener)
            tabOptionsHintListenerAttached = true
        } else {
            rvTabs.removeOnScrollListener(tabOptionsHintScrollListener)
            rvTabs.removeOnLayoutChangeListener(tabOptionsHintLayoutListener)
            tabOptionsHintListenerAttached = false
        }
    }

    private val tabOptionsHintFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        if (!vb.rlActionBar.isVisible && tabOptionsHintAnchor == null) return@OnGlobalFocusChangeListener
        val showHint = newFocus != null && newFocus.tag is BrowserTab && tabMenu?.isOpen != true && vb.rlActionBar.isVisible
        setTabOptionsHintAnchor(if (showHint) newFocus else null)
        placeTabOptionsHint()
    }

    /** The hint follows its tab when the strip scrolls */
    private val tabOptionsHintScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (tabOptionsHintAnchor != null) placeTabOptionsHint()
        }
    }

    /** The hint follows its tab when the strip lays out */
    private val tabOptionsHintLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (tabOptionsHintAnchor != null) placeTabOptionsHint()
    }

    private fun placeTabOptionsHint() {
        val hint = vb.llTabOptionsHint
        val anchor = tabOptionsHintAnchor
        if (anchor == null || !anchor.isAttachedToWindow || !anchor.hasFocus()) {
            setTabOptionsHintAnchor(null)
            hint.visibility = View.GONE
            return
        }
        anchor.getLocationInWindow(tmpTabPosition)
        vb.rlRoot.getLocationInWindow(tmpRootPosition)
        val x = (tmpTabPosition[0] - tmpRootPosition[0] + tabHintOffsetX).toFloat()
        val y = (tmpTabPosition[1] - tmpRootPosition[1] + anchor.height + tabHintOffsetY).toFloat()
        if (hint.translationX != x) hint.translationX = x
        if (hint.translationY != y) hint.translationY = y
        hint.visibility = View.VISIBLE
    }

    override fun closeWindow() = host.closeWindow()

    //the bar stays open: the page under it is updated when it finishes loading
    override fun navigateBack() {
        //a dimmed Back does nothing (Back of the remote opens and closes the bar)
        controller.goBack()
    }

    override fun navigateForward() = controller.goForward()

    override fun reloadOrStop() {
        if (controller.currentTabState.value.loading) {
            controller.stopLoading()
        } else {
            controller.reload()
        }
    }

    /** The Videos button of the bar */
    override fun showPageVideos() {
        getOrCreateVideosPanel().show(vb.vActionBar.videosButton, vb.vActionBar.functionsGroup)
    }

    private val videosCallback = object : VideosPanelView.Callback {
        //the video the page plays goes on from where it is
        override fun play(video: PageVideo) {
            if (video == mediaVideo) openMediaVideoInPlayer() else openBuiltInPlayer(video, 0.0)
        }

        override fun openInOtherApp(video: PageVideo) {
            this@TvShell.openInOtherApp(video)
        }

        override fun copyLink(video: PageVideo) = host.copyToClipboard(video.url)

        override fun download(video: PageVideo) {
            val cookies = controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.getCookies(video.url)
            host.download(DownloadRequest.forLink(video.url, video.pageUrl ?: "", video.userAgent, cookies))
        }
    }

    /** In a player app chosen in the dialog of Android; @return false if there is none (the user is told) */
    private fun openInOtherApp(video: PageVideo): Boolean {
        val cookies = if (sameHost(video.url, video.pageUrl)) {
            controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.getCookies(video.url)
        } else {
            null
        }
        val opened = ExternalVideoPlayer.open(activity, video, cookies)
        if (!opened) NotificationView.show(vb.rlRoot, R.drawable.ic_video, activity.getString(R.string.err_no_video_player))
        return opened
    }

    /**
     * Plays the [video] in the built-in player from [startPosition] seconds: the bar closes, the page leaves
     * fullscreen and pauses its media (the player plays it instead)
     */
    private fun openBuiltInPlayer(video: PageVideo, startPosition: Double) {
        videosPanel?.hide()
        hideMenuOverlay()
        val engine = controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine
        engine?.mediaPlayback?.pausePlayback()
        if (fullscreen) engine?.hideFullscreenView()
        getOrCreatePlayerScreen().show(video, startPosition)
        updatePageCovered()
        if (!showingHome) vb.flWebViewContainer.visibility = View.INVISIBLE
        controller.setPageSuspendedByOverlay(true)
    }

    private val playerCallback = object : PlayerScreenView.Callback {
        override fun cookies(): ((url: String) -> String?)? = controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.cookieReader()

        override fun openInOtherApp(video: PageVideo): Boolean = this@TvShell.openInOtherApp(video)

        override fun onClosed() {
            updatePageCovered()
            if (showingHome) {
                getOrCreateHomeScreen().visibility = View.VISIBLE
            } else {
                homeScreen?.visibility = View.GONE
            }
            vb.flWebViewContainer.visibility = if (showingHome) View.GONE else View.VISIBLE
            controller.setPageSuspendedByOverlay(false)
            focusCurrentContent()
        }
    }

    override fun onMediaCommand(command: MediaCommand): Boolean = playerScreen?.mediaCommand(command) ?: false

    /** The Downloads button of the bar */
    override fun showDownloads() {
        getOrCreateDownloadsPanel().show(vb.vActionBar.downloadsButton, vb.vActionBar.functionsGroup)
    }

    override fun showAllDownloads(focusId: Long?) {
        downloadsPanel?.hide()
        getOrCreateDownloadsScreen().show(focusId)
        updatePageCovered()
    }

    private val downloadsModel = ActiveModelsRepository.get(DownloadsModel::class, activity)
    private val downloadDevice by lazy { DeviceDownloads(activity) }

    private val downloadsCallback = object : DownloadsNavigator.ShellCallback {
        override val downloads get() = downloadsModel.downloads
        override val downloadCommands get() = host.downloadCommands
        override val downloadDevice get() = this@TvShell.downloadDevice

        override fun showMessage(icon: Int, message: String) {
            NotificationView.show(vb.rlRoot, icon, message)
        }

        override fun confirmClearAll(request: DownloadsNavigator.ClearAllRequest, onConfirm: (Boolean) -> Unit) =
            ClearDownloadsDialog.show(activity, request, onConfirm)
    }

    /** All downloads closed: the focus goes back to the bar, or to the page if the bar is closed */
    private fun onDownloadsScreenClosed() {
        updatePageCovered()
        if (vb.rlActionBar.isVisible) {
            vb.vActionBar.downloadsButton.requestFocus()
        } else {
            focusCurrentContent()
        }
    }

    /** Toasts tell when downloads end; the panel is not opened by itself (it would take the remote from the page) */
    private fun onDownloadEvent(event: DownloadEvent) {
        when (event) {
            is DownloadEvent.Completed -> NotificationView.show(vb.rlRoot, R.drawable.ic_downloads,
                activity.getString(R.string.download_complete_named, event.item.filename))
            is DownloadEvent.Failed -> NotificationView.show(vb.rlRoot, R.drawable.ic_error,
                activity.getString(R.string.download_failed_named, event.item.filename))
        }
    }

    private fun showHistory() {
        popupMenu?.hide()
        getOrCreateHistoryScreen().show()
        updatePageCovered()
    }

    private val historyCallback = object : HistoryNavigator.ShellCallback {
        override fun open(url: String) {
            hideMenuOverlay()
            host.navigate(url)
        }

        override fun openInNewTab(url: String) {
            host.openInNewTab(url, controller.tabsStates.size)
        }

        override fun showMessage(icon: Int, message: String) {
            NotificationView.show(vb.rlRoot, icon, message)
        }

        override fun confirm(message: String, action: () -> Unit) {
            AlertDialog.Builder(activity)
                .setMessage(message)
                .setPositiveButton(R.string.delete) { _, _ -> action() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        override fun startVoiceSearch(onResult: (String) -> Unit) = host.startVoiceSearch(onResult)
    }

    /** The history closed: the focus goes back to the ⋮ button of the bar, or to the page if the bar is closed */
    private fun onHistoryScreenClosed() {
        updatePageCovered()
        if (vb.rlActionBar.isVisible) {
            vb.vActionBar.moreButton.requestFocus()
        } else {
            focusCurrentContent()
        }
    }

    /** Under the ⋮ button, its end under the end of the group of the button, as the panels of the bar */
    override fun showMoreMenu() {
        val items = listOf(
            PopupMenuView.Item(R.drawable.ic_history, activity.getString(R.string.history)) { showHistory() },
            PopupMenuView.Item(R.drawable.ic_phone, activity.getString(R.string.sync_phone_sync)) { showPhoneSync() },
            PopupMenuView.Item(R.drawable.ic_settings, activity.getString(R.string.settings)) { showSettings() }
        )
        getOrCreatePopupMenu().show(vb.vActionBar.moreButton, items, alignEnd = true, endAlignTo = vb.vActionBar.functionsGroup,
            gap = activity.resources.getDimensionPixelSize(R.dimen.ds_site_panel_gap),
            width = R.dimen.ds_size_tab_menu_width, activateAnchor = true)
    }

    override fun showFavorites() {
        getOrCreateBookmarksPanel().show(vb.vActionBar.favoritesButton, vb.vActionBar.functionsGroup)
    }

    private val bookmarksCallback = object : BookmarksNavigator.ShellCallback {
        override fun currentPage() = BookmarksNavigator.PageInfo.of(controller.currentTab.value)

        override fun openBookmark(url: String) {
            hideMenuOverlay()
            host.navigate(url)
        }

        override fun openBookmarkInNewTab(url: String) {
            host.openInNewTab(url, controller.tabsStates.size)
        }

        //the home page shows the bookmarks of its folder
        override fun onBookmarksChanged() {
            controller.modelScope.launch { controller.homePageLinks.load() }
        }

        override fun showMessage(icon: Int, message: String) {
            NotificationView.show(vb.rlRoot, icon, message)
        }

        override fun confirm(message: String, action: () -> Unit) {
            AlertDialog.Builder(activity)
                .setMessage(message)
                .setPositiveButton(R.string.delete) { _, _ -> action() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        override fun startVoiceSearch(onResult: (String) -> Unit) = host.startVoiceSearch(onResult)

        override val bookmarkFiles get() = this@TvShell.bookmarkFiles
    }

    private val bookmarkFiles by lazy { DeviceBookmarkFiles(activity) }

    override fun showSettings(category: SettingsNavigator.Category?) {
        popupMenu?.hide()
        val open = {
            getOrCreateSettingsScreen().show(category)
            updatePageCovered()
        }
        val main = host as? MainActivity
        if (main != null) main.runWithWebEngine(open) else open()
    }

    private val settingsCallback by lazy {
        SettingsShellCallback(host) { icon, message -> NotificationView.show(vb.rlRoot, icon, message) }
    }

    /** The settings closed: the focus goes back to the ⋮ button of the bar, or to the page if the bar is closed */
    private fun onSettingsClosed() {
        updatePageCovered()
        if (vb.rlActionBar.isVisible) {
            vb.vActionBar.moreButton.requestFocus()
        } else {
            focusCurrentContent()
        }
    }

    /** A page shows a fullscreen view (a video): tabs sent by a phone wait behind it */
    private var fullscreen = false

    override fun onFullscreenChanged(fullscreen: Boolean) {
        this.fullscreen = fullscreen
        //the view opens: the page has not reported the media of this view yet
        mediaReportedInFullscreen = false
        videoMode.setFullscreen(fullscreen)
        updatePageCovered()
        if (fullscreen) updateFullscreenScreenOn()
    }

    /** The page reported its media since the fullscreen view opened ([PlaybackScreenOn.mediaWhenFullscreenOpens]) */
    private var mediaReportedInFullscreen = false

    /**
     * In the fullscreen view of a page, the window keeps the screen on only while the video of the page plays
     * ([PlaybackScreenOn.forPageFullscreen]); the engine turns it on when the view opens and off when it closes
     * ([TabUiHost]).
     */
    private fun updateFullscreenScreenOn() {
        if (!fullscreen) return
        //until the page reports the media of this view, a cached state that is not fullscreen is not trusted
        val known = if (mediaReportedInFullscreen) media else PlaybackScreenOn.mediaWhenFullscreenOpens(media)
        val keep = PlaybackScreenOn.forPageFullscreen(fullscreen, known, AppContext.provideConfig().keepScreenOn)
        if (keep) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** The remote controls the video of the fullscreen view */
    private val videoMode = VideoModeController(object : VideoModeController.Host {
        private val engine get() = controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine

        override fun hideCursor() {
            engine?.virtualCursor?.getCursorDrawerDelegate()?.hideCursor()
        }

        override fun showCursor() {
            engine?.virtualCursor?.getCursorDrawerDelegate()?.animateAppearing()
        }

        override fun togglePlayback() = controller.togglePlayback()

        override fun seekTo(position: Double) {
            engine?.mediaPlayback?.seekTo(position)
        }

        override fun seekBy(delta: Double) {
            engine?.mediaPlayback?.seekBy(delta)
        }

        override fun renderOsd(osd: VideoModeController.Osd?) = Unit

        override fun onActiveChanged(active: Boolean) = onCursorModesChanged(cursorModes)

        /** Down takes the video of the page to the built-in player, where its stream is known */
        override fun onUpDown(down: Boolean): Boolean {
            if (!down) return false
            return openMediaVideoInPlayer()
        }
    }, showOsd = false)

    /** The video of the page the media keys control plays, when its stream is known ([PageVideosSupport.mediaVideo]) */
    private var mediaVideo: PageVideo? = null

    private fun onMediaVideoChanged(video: PageVideo?) {
        mediaVideo = video
        pageVideoHint.setMediaVideo(video)
        updatePageCovered()
        updatePlayingVideo()
    }

    /** The media of the shown page the keys control */
    private var media: MediaState? = null

    private fun onMediaStateChanged(media: MediaState?) {
        this.media = media
        if (fullscreen) mediaReportedInFullscreen = true
        videoMode.setMedia(media)
        pageVideoHint.setMedia(media)
        updatePlayingVideo()
        updateFullscreenScreenOn()
    }

    /** The row of the Videos panel of the video that plays in the page says so */
    private fun updatePlayingVideo() {
        val playingUrl = mediaVideo?.takeIf { media?.playing == true }?.url
        latestPlayingVideoUrl = playingUrl
        videosPanel?.setPlaying(playingUrl)
    }

    /** The hint plate about a found video that plays in the page */
    private val pageVideoHint = PageVideoHintController(object : PageVideoHintController.Host {
        override val hintsAllowed: Boolean
            get() = AppContext.provideConfig().pageVideoHint

        override fun showHint() = getOrCreatePageVideoHint().appear()

        override fun hideHint(fade: Boolean) {
            pageVideoHintView?.disappear(fade)
        }

        /** Back on the plate: the bar opens with the Videos panel, the focus on the video (Back, OK plays it) */
        override fun openVideos(video: PageVideo) {
            showMenuOverlay {
                getOrCreateVideosPanel().show(vb.vActionBar.videosButton, vb.vActionBar.functionsGroup, focusUrl = video.url)
            }
        }
    })

    private val phoneTypingHint = PhoneTypingHint(object : PhoneTypingHint.Host {
        override var timesShown: Int by AppContext.provideConfig()::phoneTypingHintTimesShown

        override fun isUseful() = PhoneTypingHint.isSupported(activity) && !PhoneTypingHint.isPhoneKeyboard(activity)

        override fun setHintVisible(visible: Boolean) {
            val view = phoneTypingHintView ?: vb.stubPhoneTypingHint.inflate().also { phoneTypingHintView = it }
            view.isVisible = visible
        }
    })

    /** Something covers the page (the hint waits): the bar, a panel, menu or screen, the player, fullscreen */
    private fun isPageCovered(): Boolean {
        if (fullscreen || vb.rlActionBar.isVisible || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return true
        }
        return vb.progressBarGeneric.isVisible ||
            sitePanel?.isVisible == true ||
            tabMenu?.isVisible == true ||
            popupMenu?.isVisible == true ||
            bookmarksPanel?.isVisible == true ||
            downloadsPanel?.isVisible == true ||
            videosPanel?.isVisible == true ||
            cursorMenu?.isVisible == true ||
            downloadsScreen?.isVisible == true ||
            historyScreen?.isVisible == true ||
            syncScreen?.isVisible == true ||
            settingsScreen?.isVisible == true ||
            playerScreen?.isVisible == true
    }

    private fun updatePageCovered() {
        pageVideoHint.setBlocked(isPageCovered())
    }

    /** The video of the fullscreen view goes on in the built-in player, from where it is; false if its stream is not known */
    private fun openMediaVideoInPlayer(): Boolean {
        val video = mediaVideo ?: return false
        val engine = controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine
        val position = engine?.mediaPlayback?.mediaState?.value?.positionAt(SystemClock.elapsedRealtime()) ?: 0.0
        openBuiltInPlayer(video, position)
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (playerScreen?.dispatchPlayerKey(event) == true) return true
        //the Menu key (where it reaches the app) does what Down does in the video mode
        if (event.keyCode == KeyEvent.KEYCODE_MENU && videoMode.isActive && mediaVideo != null) {
            if (event.action == KeyEvent.ACTION_UP) openMediaVideoInPlayer()
            return true
        }
        return videoMode.dispatchKeyEvent(event)
    }

    /** The bookmarks of the TV that phones change, with the backup of before the last change */
    private val bookmarks by lazy {
        LocalBookmarks({ SimpleBrowser.container.data }, BookmarksBackup(activity.filesDir),
            activity.getString(R.string.home_page))
    }

    private val syncSettings by lazy { SyncSettings(activity, AppContext.provideConfig().prefs) }
    private val syncDiscovery by lazy { SyncDiscovery(activity) }

    /** The files phones send go to the downloads */
    private val phoneFiles by lazy {
        PhoneFileReceiver(activity, host, { downloadsModel.downloads }) { message ->
            NotificationView.show(vb.rlRoot, R.drawable.ic_phone, message)
        }
    }

    private val syncServerHost = object : SyncServer.Host {
        override fun openTabs(from: PairedDevice, tabs: List<SyncTab>) = openTabsFromPhone(from, tabs)

        override fun onBookmarksReplaced(from: PairedDevice, changes: BookmarksReplacer.Changes) {
            controller.modelScope.launch { controller.homePageLinks.load() }
            syncScreen?.refresh()
            NotificationView.show(vb.rlRoot, R.drawable.ic_favorites, activity.getString(R.string.sync_bookmarks_updated, from.name))
        }

        override fun onPaired(device: PairedDevice) {
            NotificationView.show(vb.rlRoot, R.drawable.ic_phone, activity.getString(R.string.sync_phone_paired, device.name))
        }

        override fun onForgotten(device: PairedDevice) {
            NotificationView.show(vb.rlRoot, R.drawable.ic_phone, activity.getString(R.string.sync_phone_forgotten, device.name))
        }

        override suspend fun receiveFile(from: PairedDevice, name: String, mimeType: String?, size: Long) =
            phoneFiles.receive(from, name, mimeType, size)
    }

    private var syncServerInstance: SyncServer? = null
    private var activityStarted = false
    private var hasPairedPhones = false
    private var syncPairingOpen = false

    /** Listens for paired phones only when there are paired devices or pairing is open */
    private fun getOrCreateSyncServer(): SyncServer =
        syncServerInstance ?: SyncServer(
            syncSettings,
            { SimpleBrowser.container.data },
            bookmarks,
            syncServerHost,
            discovery = syncDiscovery
        ).also { syncServerInstance = it }

    private fun updateSyncServerRunning() {
        if (activityStarted && (hasPairedPhones || syncPairingOpen)) {
            getOrCreateSyncServer().start()
        } else {
            syncServerInstance?.stop()
        }
    }

    /**
     * The first tab is shown (the screen of the pairing and the bar close), the others wait at the end of
     * the tabs; all of them wait while a video is fullscreen. A page that is open already is not opened
     * again: its tab is shown instead.
     */
    private fun openTabsFromPhone(from: PairedDevice, tabs: List<SyncTab>) {
        if (!controller.loaded) return
        tabs.forEachIndexed { i, tab ->
            val open = controller.tabsStates.firstOrNull { it.url == tab.url }
            if (i == 0 && !fullscreen) {
                syncScreen?.hide()
                settingsScreen?.hide()
                downloadsScreen?.hide()
                historyScreen?.hide()
                if (open != null) {
                    val switchToOpen = {
                        controller.changeTab(open)
                        showPage()
                    }
                    val main = host as? MainActivity
                    if (main != null && !HomePageUrl.isBuiltInHome(open.url, AppContext.provideConfig())) {
                        main.runWithWebEngine(switchToOpen)
                    } else {
                        switchToOpen()
                    }
                } else {
                    host.openInNewTab(tab.url, controller.tabsStates.size)
                }
            } else if (open == null) {
                controller.addBackgroundTab(tab.url, tab.title, controller.tabsStates.size)
            }
        }
        NotificationView.show(vb.rlRoot, R.drawable.ic_phone,
            activity.resources.getQuantityString(R.plurals.sync_tabs_opened, tabs.size, from.name, tabs.size))
    }

    /** Android 17 asks the user before the app talks to devices of the local network */
    private fun showPhoneSync() {
        getOrCreateSyncScreen().show()
        updatePageCovered()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN && ContextCompat.checkSelfPermission(activity,
                Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            activity.launchForResult(ActivityResultContracts.RequestPermission(), Manifest.permission.ACCESS_LOCAL_NETWORK) {}
        }
    }

    private val syncScreenCallback = object : TvSyncScreenView.Callback {
        override val pairingLink get() = getOrCreateSyncServer().pairingLink
        override val phones get() = SimpleBrowser.container.data.pairedDevices.observe(PairedDevice.KIND_PHONE)
        override val canUndoBookmarks: Boolean get() = bookmarks.canRestore

        override fun startPairing() {
            syncPairingOpen = true
            val server = getOrCreateSyncServer()
            server.startPairing()
            updateSyncServerRunning()
        }

        override fun stopPairing() {
            syncPairingOpen = false
            syncServerInstance?.stopPairing()
            updateSyncServerRunning()
        }

        override fun forget(phone: PairedDevice) {
            AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.sync_forget_phone_confirm, phone.name))
                .setPositiveButton(R.string.sync_forget) { _, _ ->
                    lifecycleScope.launch {
                        SimpleBrowser.container.data.pairedDevices.delete(phone)
                        syncServerInstance?.closePairing(phone.pairingId)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        override fun undoBookmarks() {
            AlertDialog.Builder(activity)
                .setMessage(R.string.sync_undo_bookmarks_confirm)
                .setPositiveButton(R.string.sync_restore) { _, _ ->
                    lifecycleScope.launch {
                        if (bookmarks.restore() != null) {
                            controller.homePageLinks.load()
                            NotificationView.show(vb.rlRoot, R.drawable.ic_favorites, activity.getString(R.string.sync_bookmarks_restored))
                        }
                        syncScreen?.refresh()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        /** The focus goes back to the ⋮ button of the bar (its menu opened it), or to the page if the bar is closed */
        override fun onClosed() {
            updatePageCovered()
            if (vb.rlActionBar.isVisible) {
                vb.vActionBar.moreButton.requestFocus()
            } else {
                focusCurrentContent()
            }
        }
    }

    /** A link of a pairing is for a phone */
    override fun handleSyncLink(link: SyncLink?): Boolean {
        NotificationView.show(vb.rlRoot, R.drawable.ic_phone, activity.getString(R.string.sync_link_on_tv))
        return true
    }

    override fun showSitePanel() {
        //a page without a host has no site settings
        if (controller.currentTabState.value.host.isEmpty()) return
        controller.refreshSitePermissions()
        val panel = getOrCreateSitePanel()
        controller.currentTabState.value.let(panel::render)
        panel.show(vb.vActionBar.siteButton)
    }

    private val sitePanelCallback = object : SiteSettingsView.Callback {
        //the page reloads, the panel stays open with the focus on the row
        override fun toggleAdBlock() = host.toggleSiteAdBlock()

        override fun choosePopupBlockLevel() = host.choosePopupBlockLevel()

        override fun chooseSiteView() = host.chooseSiteView()

        override fun clearSiteData() = host.clearSiteData()

        override fun revokePermissions() = host.revokeSitePermissions()
    }

    override fun initiateVoiceSearch() = host.commands.startVoiceSearch()

    override fun search(text: String) = host.search(text)

    override fun toggleIncognitoMode() = host.toggleIncognitoMode()

    //after the listeners: properties are initialized in their order
    init {
        vb.ivMiniatures.visibility = View.INVISIBLE
        vb.rlActionBar.visibility = View.GONE
        vb.progressBar.visibility = View.GONE

        PageKeyboardInsets(vb.rlRoot, vb.flWebViewContainer, WebEngineFactory::handlesKeyboardInsets) { up ->
            //not while the insets are dispatched: the hint changes the views
            uiHandler.post { phoneTypingHint.onPageKeyboard(up) }
        }.install(activity.window)

        vb.vTabs.listener = tabsListener

        vb.vActionBar.callback = this
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                activityStarted = true
                updateSyncServerRunning()
                playerScreen?.onStart()
            }
            override fun onPause(owner: LifecycleOwner) {
                playerScreen?.onPause()
                syncTabOptionsHintFocusListener(attachedAllowed = false)
                pageVideoHint.setBlocked(true)
            }
            override fun onResume(owner: LifecycleOwner) {
                playerScreen?.onResume()
                syncTabOptionsHintFocusListener()
                updatePageCovered()
            }
            override fun onStop(owner: LifecycleOwner) {
                activityStarted = false
                syncServerInstance?.stop()
                playerScreen?.onStop()
            }
            override fun onDestroy(owner: LifecycleOwner) {
                activityStarted = false
                syncTabOptionsHintListener(attachedAllowed = false)
                syncTabOptionsHintFocusListener(attachedAllowed = false)
                uiHandler.removeCallbacksAndMessages(null)
                phoneTypingHint.hide()
                vb.rlActionBar.animate().cancel()
                syncServerInstance?.destroy()
                playerScreen?.close()
            }
        })
        lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    SimpleBrowser.container.data.pairedDevices.observe(PairedDevice.KIND_PHONE).collect { phones ->
                        hasPairedPhones = phones.isNotEmpty()
                        updateSyncServerRunning()
                    }
                }
                launch {
                    downloadsModel.events.collect(::onDownloadEvent)
                }
            }
        }

        //TV screens do not rotate, but large screens may ignore the requested orientation:
        //the thumbnail under the open menu has the height of the screen it was shown on
        vb.flWebViewContainer.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && vb.rlActionBar.isVisible) {
                vb.root.post { fitThumbnailUnderMenu() }
            }
        }
    }

    private fun positionUnderMenu(view: View, targetHeight: Int = vb.flWebViewContainer.height) {
        val barHeight = vb.rlActionBar.height.toFloat()
        if (view.translationY != barHeight) view.translationY = barHeight
        val lp = view.layoutParams
        if (lp.height != targetHeight) {
            lp.height = targetHeight
            view.layoutParams = lp
        }
    }

    private fun fitThumbnailUnderMenu() {
        if (!vb.rlActionBar.isVisible) return
        if (vb.ivMiniatures.isVisible) positionUnderMenu(vb.ivMiniatures)
        if (vb.llMiniaturePlaceholder.isVisible) {
            positionUnderMenu(vb.llMiniaturePlaceholder, (vb.rlRoot.height - vb.rlActionBar.height).coerceAtLeast(0))
        }
    }

    private fun tabByTitleIndex(index: Int) =
            if (index >= 0 && index < controller.tabsStates.size) controller.tabsStates[index] else null

    override fun onUrlInputDone() {
        hideMenuOverlay()
    }

    override fun showBusy(busy: Boolean) {
        vb.progressBarGeneric.visibility = if (busy) View.VISIBLE else View.GONE
        updatePageCovered()
        if (busy) {
            vb.progressBarGeneric.requestFocus()
        }
    }

    override fun onTabViewCreated(tab: BrowserTab) {}

    override fun onTabsLoaded() {
        val currentTab = controller.currentTab.value
        if (currentTab == null || currentTab.url == settingsModel.homePage) {
            showMenuOverlay()
        }
    }

    override fun onNoBackHistory() {
        //no history: back to the menu
        if (vb.rlActionBar.visibility != View.VISIBLE) {
            showMenuOverlay()
        } else {
            hideMenuOverlay()
        }
    }

    override fun showMessage(icon: Int, message: String) {
        NotificationView.show(vb.rlRoot, icon, message)
    }

    override fun showPage() {
        if (vb.rlActionBar.visibility == View.VISIBLE) {
            hideMenuOverlay()
        }
    }

    override fun onDownloadStarted(download: Download) {
        NotificationView.show(vb.rlRoot, R.drawable.ic_downloads,
            activity.getString(R.string.downloading_named_file, download.filename))
    }

    override fun showContextMenu(
        tab: BrowserTab, uiHost: EngineUiHost, cursorDrawer: CursorDrawerDelegate,
        baseUri: String?, linkUri: String?, srcUri: String?,
        title: String?, altText: String?, textContent: String?, x: Int, y: Int
    ) {
        getOrCreateCursorMenu().show(tab, uiHost, cursorDrawer, baseUri, linkUri, srcUri, title, altText, textContent, x, y)
    }

    private var renderedTabIdentity: Int? = null
    private var showingHome = false

    private fun updateContentVisibility(home: Boolean) {
        val changed = home != showingHome
        showingHome = home
        val previewingOtherTab = vb.ivMiniatures.isVisible || vb.llMiniaturePlaceholder.isVisible
        val coveredByPlayer = playerScreen?.isOpen == true
        if (!previewingOtherTab && !coveredByPlayer) {
            if (home) {
                getOrCreateHomeScreen().visibility = View.VISIBLE
            } else {
                homeScreen?.visibility = View.GONE
            }
            vb.flWebViewContainer.visibility = if (home) View.GONE else View.VISIBLE
        }
        if (changed) {
            if (home) {
                getOrCreateHomeScreen().onShown()
                if (!previewingOtherTab && !coveredByPlayer) {
                    homeScreen?.focusDefault()
                }
            } else {
                homeScreen?.onHidden()
            }
        }
    }

    private fun focusCurrentContent() {
        if (showingHome) {
            getOrCreateHomeScreen().focusDefault()
        } else {
            controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.getView()?.requestFocus()
        }
    }

    override fun render(state: CurrentTabState) {
        lastTabState = state
        vb.vActionBar.setNavigationState(state.canGoBack, state.canGoForward, state.loading)

        vb.vActionBar.setSiteState(state.host, state.connection)
        sitePanel?.takeIf { it.isOpen }?.render(state)
        updateContentVisibility(state.isHomePage)

        val tabChanged = state.tabIdentity != renderedTabIdentity
        renderedTabIdentity = state.tabIdentity
        //once per page: the tab and its address without the fragment
        pageVideoHint.setPage(if (state.hasTab && !state.isHomePage && state.url.isNotEmpty())
            "${state.tabIdentity}|${state.url.substringBefore('#')}" else null)
        if (tabChanged) {
            onRenderedTabChanged()
        }
        //the address is not touched while the user edits it or browses the tabs list
        //(then the address of the focused tab is shown)
        if (tabChanged || (!vb.vActionBar.isEditingAddress() &&
                    tabByTitleIndex(vb.vTabs.current) == controller.currentTab.value)) {
            vb.vActionBar.setAddressBoxText(state.url)
        }
    }

    private var tabObserversJob: Job? = null
    private var cursorModes = CursorModes()

    /**
     * Follows the cursor modes and media/video state of the shown tab. The grab and direct navigation
     * modes belong to the page they were turned on for, so they end when another tab is shown.
     */
    private fun onRenderedTabChanged() {
        tabObserversJob?.cancel()
        tabObserversJob = null
        onMediaStateChanged(null)
        onPageVideosChanged(emptyList())
        onMediaVideoChanged(null)
        val tab = controller.currentTab.value
        val engine = tab?.takeIf { it.isWebEngineCreated && !showingHome }?.webEngine
        val media = engine?.mediaPlayback
        val videos = engine?.pageVideosSupport
        val cursor = engine?.virtualCursor
        if (cursor == null) {
            onCursorModesChanged(CursorModes())
        } else {
            if (!cursor.isVirtualCursorMode()) {
                cursor.setVirtualCursorMode(true)
            }
            cursor.getCursorDrawerDelegate()?.let {
                if (it.canHandleBackNavigation()) it.handleBackNavigation()
            }
        }
        if (media == null && videos == null && cursor == null) return
        tabObserversJob = lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                media?.let {
                    launch { it.mediaState.collect { state -> onMediaStateChanged(state) } }
                }
                videos?.let {
                    launch { it.pageVideos.collect { list -> onPageVideosChanged(list) } }
                    launch { it.mediaVideo.collect { video -> onMediaVideoChanged(video) } }
                }
                cursor?.let {
                    launch { it.cursorModes.collect { modes -> onCursorModesChanged(modes) } }
                }
            }
        }
    }

    /** The videos of the shown page other apps can play: the badge of the bar and the panel */
    private fun onPageVideosChanged(videos: List<PageVideo>) {
        latestPageVideos = videos
        vb.vActionBar.setPageVideoCount(videos.size)
        videosPanel?.render(videos)
    }

    private fun onCursorModesChanged(modes: CursorModes) {
        cursorModes = modes
        //in the video mode Back leaves fullscreen, whatever the mode of the hidden cursor
        cursorModesBackCallback.isEnabled = (modes.directNavigation || modes.grab) && !videoMode.isActive
        //in the direct navigation mode a short B press of a game controller goes to the page
        host.backEvents.gameControllersLongPressBForBackNavigation = modes.directNavigation && !videoMode.isActive
    }

    override fun onUiEvent(event: BrowserUiEvent) {
        when (event) {
            is BrowserUiEvent.Progress -> showProgress(event.value)
            is BrowserUiEvent.TabUpdated -> vb.vTabs.onTabUpdated(event.tab)
            is BrowserUiEvent.ThumbnailUpdated -> {
                if (vb.rlActionBar.isVisible && event.tab == controller.currentTab.value) {
                    lifecycleScope.launch { displayThumbnail(event.tab) }
                }
            }
            is BrowserUiEvent.PopupBlocked -> {
                val msg = activity.getString(if (event.newTab) R.string.new_tab_blocked else R.string.popup_dialog_blocked)
                NotificationView.show(vb.rlRoot, R.drawable.ic_block_popups, msg)
            }
            BrowserUiEvent.TabOpenedByPage -> {
                if (vb.rlActionBar.visibility == View.VISIBLE) {
                    hideMenuOverlay()
                }
            }
            BrowserUiEvent.TabClosedByPage -> hideMenuOverlay()
            else -> {}
        }
    }

    private fun showProgress(newProgress: Int) {
        vb.progressBar.visibility = View.VISIBLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            vb.progressBar.setProgress(newProgress, true)
        } else {
            vb.progressBar.progress = newProgress
        }
        uiHandler.removeCallbacks(progressBarHideRunnable)
        if (newProgress == 100) {
            uiHandler.postDelayed(progressBarHideRunnable, 1000)
        } else {
            uiHandler.postDelayed(progressBarHideRunnable, 5000)
        }
    }

    private fun toggleMenu() {
        if (!menuWantedVisible) {
            showMenuOverlay()
        } else {
            hideMenuOverlay()
        }
    }

    /** Lowest priority: Back on the remote opens and closes the bar */
    private val menuBackCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = toggleMenu()
    }

    /** Highest priority: leaves the direct navigation or the grab mode of the cursor */
    private val cursorModesBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val cursor = controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.virtualCursor ?: return
            if (!cursor.isVirtualCursorMode()) {
                cursor.setVirtualCursorMode(true)
            } else {
                cursor.getCursorDrawerDelegate()?.handleBackNavigation()
            }
        }
    }

    override fun registerBackCallbacks(
        dispatcher: OnBackPressedDispatcher,
        fullscreen: OnBackPressedCallback,
        voiceSearch: OnBackPressedCallback
    ) {
        backDispatcher = dispatcher
        fullscreenBackCallback = fullscreen
        voiceSearchBackCallback = voiceSearch
        reregisterBackCallbacks()
    }

    /** Re-registers callbacks in LIFO priority order whenever a lazy screen is inflated */
    private fun reregisterBackCallbacks() {
        val dispatcher = backDispatcher ?: return
        val fullscreen = fullscreenBackCallback ?: return
        val voiceSearch = voiceSearchBackCallback ?: return
        for (callback in registeredBackCallbacks) {
            callback.remove()
        }
        registeredBackCallbacks.clear()
        fun add(callback: OnBackPressedCallback) {
            dispatcher.addCallback(activity, callback)
            registeredBackCallbacks.add(callback)
        }
        //the enabled callback added last goes first
        add(menuBackCallback)
        //Back on the hint plate opens the bar at the Videos panel; it shows only while nothing else is open
        add(pageVideoHint.backCallback)
        sitePanel?.backCallback?.let(::add)
        tabMenu?.backCallback?.let(::add)
        bookmarksPanel?.backCallback?.let(::add)
        downloadsScreen?.backCallback?.let(::add)
        historyScreen?.backCallback?.let(::add)
        syncScreen?.backCallback?.let(::add)
        settingsScreen?.backCallback?.let(::add)
        downloadsPanel?.backCallback?.let(::add)
        videosPanel?.backCallback?.let(::add)
        popupMenu?.backCallback?.let(::add)
        add(fullscreen)
        add(videoMode.backCallback)
        cursorMenu?.backCallback?.let(::add)
        add(cursorModesBackCallback)
        //the built-in player over everything: Back closes it, whatever the cursor of the page under it does
        playerScreen?.backCallback?.let(::add)
        //highest priority: Back cancels the voice input in progress
        add(voiceSearch)
    }

    private fun areAnimatorsEnabled(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

    /**
     * Opens the bar; [onShown] is called when it is in place (a panel opened under its button measures it there),
     * instead of giving the focus to the address. The current tab stays live under the bar; ivMiniatures
     * only covers it when the user previews another tab in the strip.
     */
    private fun showMenuOverlay(onShown: (() -> Unit)? = null): Unit = traceSection("TvShell.showMenuOverlay") {
        menuWantedVisible = true
        vb.ivMiniatures.visibility = View.INVISIBLE
        vb.llMiniaturePlaceholder.visibility = View.INVISIBLE
        if (showingHome) {
            getOrCreateHomeScreen().visibility = View.VISIBLE
        } else {
            homeScreen?.visibility = View.GONE
        }
        vb.flWebViewContainer.visibility = if (showingHome) View.GONE else View.VISIBLE

        vb.vActionBar.cancelEditing()

        vb.rlActionBar.animate().cancel()
        vb.rlActionBar.visibility = View.VISIBLE
        syncTabOptionsHintFocusListener()
        updatePageCovered()

        if (!areAnimatorsEnabled()) {
            vb.rlActionBar.translationY = 0f
            vb.rlActionBar.alpha = 1f
            val finishShow = {
                if (menuWantedVisible && vb.rlActionBar.isVisible) {
                    fitThumbnailUnderMenu()
                    if (onShown != null) onShown() else vb.vActionBar.catchFocus()
                }
            }
            if (vb.rlActionBar.height > 0) finishShow() else vb.rlActionBar.doOnPreDraw { finishShow() }
            return@traceSection
        }

        vb.rlActionBar.alpha = 0f

        val startOverlayAnimation = {
            if (menuWantedVisible && vb.rlActionBar.isVisible) {
                vb.rlActionBar.translationY = -vb.rlActionBar.height.toFloat()
                vb.rlActionBar.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(300)
                        .setInterpolator(overlayInterpolator)
                        .withLayer()
                        .withEndAction {
                            if (menuWantedVisible) {
                                fitThumbnailUnderMenu()
                                if (onShown != null) onShown() else vb.vActionBar.catchFocus()
                            }
                        }
                        .start()
            }
        }
        if (vb.rlActionBar.height > 0) {
            startOverlayAnimation()
        } else {
            vb.rlActionBar.doOnPreDraw { startOverlayAnimation() }
        }
    }

    private suspend fun displayThumbnail(currentTab: BrowserTab?) {
        if (!vb.rlActionBar.isVisible) return
        if (currentTab != null) {
            if (tabByTitleIndex(vb.vTabs.current) != currentTab) return
            if (currentTab == controller.currentTab.value) {
                vb.llMiniaturePlaceholder.visibility = View.INVISIBLE
                vb.ivMiniatures.setImageResource(0)
                vb.ivMiniatures.visibility = View.INVISIBLE
                if (showingHome) {
                    getOrCreateHomeScreen().visibility = View.VISIBLE
                } else {
                    homeScreen?.visibility = View.GONE
                }
                vb.flWebViewContainer.visibility = if (showingHome) View.GONE else View.VISIBLE
                return
            }
            vb.llMiniaturePlaceholder.visibility = View.INVISIBLE
            homeScreen?.visibility = View.GONE
            vb.flWebViewContainer.visibility = View.INVISIBLE
            positionUnderMenu(vb.ivMiniatures)
            vb.ivMiniatures.visibility = View.VISIBLE
            val thumbnail = controller.loadThumbnail(currentTab)
            if (thumbnail != null) {
                vb.ivMiniatures.setImageBitmap(thumbnail)
            } else {
                vb.ivMiniatures.setImageResource(0)
            }
        } else {
            homeScreen?.visibility = View.GONE
            vb.flWebViewContainer.visibility = View.INVISIBLE
            positionUnderMenu(vb.llMiniaturePlaceholder, (vb.rlRoot.height - vb.rlActionBar.height).coerceAtLeast(0))
            vb.llMiniaturePlaceholder.visibility = View.VISIBLE
            vb.ivMiniatures.setImageResource(0)
            vb.ivMiniatures.visibility = View.INVISIBLE
        }
    }

    private fun hideMenuOverlay() {
        if (!menuWantedVisible && !vb.rlActionBar.isVisible) {
            return
        }
        menuWantedVisible = false
        syncTabOptionsHintFocusListener(attachedAllowed = false)
        uiHandler.removeCallbacks(displayThumbnailRunnable)
        sitePanel?.hide()
        tabMenu?.hide()
        popupMenu?.hide()
        bookmarksPanel?.hide()
        downloadsPanel?.hide()
        videosPanel?.hide()
        setTabOptionsHintAnchor(null)
        vb.llTabOptionsHint.visibility = View.GONE
        vb.llMiniaturePlaceholder.visibility = View.INVISIBLE
        vb.ivMiniatures.visibility = View.INVISIBLE
        if (vb.ivMiniatures.drawable != null) {
            vb.ivMiniatures.setImageResource(0)
        }
        returnToCurrentTab()
        if (showingHome) {
            getOrCreateHomeScreen().visibility = View.VISIBLE
        } else {
            homeScreen?.visibility = View.GONE
        }
        vb.flWebViewContainer.visibility = if (showingHome) View.GONE else View.VISIBLE
        focusCurrentContent()

        vb.rlActionBar.animate().cancel()
        if (vb.rlActionBar.height == 0 || !areAnimatorsEnabled()) {
            vb.rlActionBar.visibility = View.GONE
            updatePageCovered()
            return
        }
        vb.rlActionBar.animate()
                .translationY(-vb.rlActionBar.height.toFloat())
                .alpha(0f)
                .setDuration(300)
                .setInterpolator(overlayInterpolator)
                .withLayer()
                .withEndAction {
                    if (!menuWantedVisible) {
                        vb.rlActionBar.visibility = View.GONE
                        updatePageCovered()
                    }
                }
                .start()
    }

    /** Leaving the bar does not switch tabs: the previewed tab becomes the current one again */
    private fun returnToCurrentTab() {
        if (controller.tabsStates.isEmpty()) {
            host.openInNewTab(settingsModel.homePage, 0)
            return
        }
        vb.vTabs.resetPreview()
        vb.vActionBar.setAddressBoxText(controller.currentTabState.value.url)
    }

    /** OK on a tab switches to it */
    private fun syncTabWithTitles() {
        val tab = tabByTitleIndex(vb.vTabs.current)
        if (tab == null) {
            host.openInNewTab(settingsModel.homePage, if (vb.vTabs.current < 0) 0 else controller.tabsStates.size)
        } else if (!tab.selected) {
            val main = host as? MainActivity
            if (main != null && !HomePageUrl.isBuiltInHome(tab.url, AppContext.provideConfig())) {
                main.runWithWebEngine { controller.changeTab(tab) }
            } else {
                controller.changeTab(tab)
            }
        }
    }
}
