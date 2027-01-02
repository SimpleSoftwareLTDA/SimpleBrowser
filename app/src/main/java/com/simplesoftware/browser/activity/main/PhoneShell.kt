package com.simplesoftware.browser.activity.main

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.model.PairedDevice
import com.simplesoftware.browser.sync.BookmarksBackup
import com.simplesoftware.browser.sync.BookmarksReplacer
import com.simplesoftware.browser.sync.LocalBookmarks
import com.simplesoftware.browser.sync.SyncClient
import com.simplesoftware.browser.sync.SyncDiscovery
import com.simplesoftware.browser.sync.SyncLink
import com.simplesoftware.browser.sync.SyncRequests
import com.simplesoftware.browser.sync.SyncSettings
import com.simplesoftware.browser.sync.SyncTab
import com.simplesoftware.browser.utils.launchForResult
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.simplesoftware.browser.R
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.activity.main.view.ClearDownloadsDialog
import com.simplesoftware.browser.activity.main.view.HomeScreenView
import com.simplesoftware.browser.activity.main.view.PhoneActionsSheet
import com.simplesoftware.browser.activity.main.view.PhoneBar
import com.simplesoftware.browser.activity.main.view.PhoneBookmarksView
import com.simplesoftware.browser.activity.main.view.PhoneDownloadsView
import com.simplesoftware.browser.activity.main.view.PhoneHistoryView
import com.simplesoftware.browser.activity.main.view.PhoneMenuSheet
import com.simplesoftware.browser.activity.main.view.PhoneSettingsView
import com.simplesoftware.browser.activity.main.view.PhoneSiteSheet
import com.simplesoftware.browser.activity.main.view.PhoneSyncView
import com.simplesoftware.browser.activity.main.view.PhoneTabSwitcher
import com.simplesoftware.browser.activity.main.view.ScrollAwayBar
import com.simplesoftware.browser.activity.main.view.SiteSettingsView
import com.simplesoftware.browser.browser.BrowserUiEvent
import com.simplesoftware.browser.browser.CurrentTabState
import com.simplesoftware.browser.browser.DownloadEvent
import com.simplesoftware.browser.browser.DownloadsModel
import com.simplesoftware.browser.browser.HomePageUrl
import com.simplesoftware.browser.databinding.ActivityMainPhoneBinding
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.model.Download
import com.simplesoftware.browser.utils.DownloadFileActions
import com.simplesoftware.browser.utils.SystemBars
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.webengine.EngineUiHost
import com.simplesoftware.browser.webengine.virtualCursor
import com.simplesoftware.browser.widgets.NotificationView
import com.simplesoftware.browser.widgets.cursor.CursorDrawerDelegate
import kotlinx.coroutines.launch

/**
 * The phone look: touch only (no virtual cursor), the page between the system bars, any orientation.
 */
class PhoneShell(private val host: BrowserShell.Host) : BrowserShell {
    private val activity = host.activity
    private val controller = host.controller
    private val vb = ActivityMainPhoneBinding.inflate(activity.layoutInflater)

    override val root: View get() = vb.root
    override val tabsContainer: ViewGroup get() = vb.flWebViewContainer
    override val screenOrientation: Int get() = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    /** A fullscreen view (a video) fills the whole window, without the bar */
    private var fullscreen = false
    /** The bar slides away while the page scrolls down */
    private val scrollAwayBar = ScrollAwayBar(vb.vPhoneBar, vb.flWebViewContainer)
    /** The page and its loading state shown last: a new page or a new load shows the bar */
    private var renderedUrl: String? = null
    private var renderedLoading = false
    private var showingHome = false

    private var menuSheet: PhoneMenuSheet? = null
    private var siteSheet: PhoneSiteSheet? = null
    private var tabSwitcher: PhoneTabSwitcher? = null
    private var bookmarks: PhoneBookmarksView? = null
    private var actionsSheet: PhoneActionsSheet? = null
    private var downloads: PhoneDownloadsView? = null
    private var history: PhoneHistoryView? = null
    private var sync: PhoneSyncView? = null
    private var settings: PhoneSettingsView? = null
    private var homeScreen: HomeScreenView? = null
    private var lastTabState: CurrentTabState? = null

    private var lastBarsLeft = 0
    private var lastBarsTop = 0
    private var lastBarsRight = 0
    private var lastBarsBottom = 0
    private var lastKeyboardBottom = 0
    private var hasInsets = false

    private var backDispatcher: OnBackPressedDispatcher? = null
    private var fullscreenBackCallback: OnBackPressedCallback? = null
    private var voiceSearchBackCallback: OnBackPressedCallback? = null
    private val registeredBackCallbacks = mutableListOf<OnBackPressedCallback>()

    init {
        //the window is drawn edge to edge: the content keeps out of the system bars and the keyboard,
        //the menu sheet out of the navigation bar (its scrim covers the bars), the tab switcher out of both;
        //a fullscreen view covers the whole window
        activity.enableEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(vb.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            lastBarsLeft = bars.left
            lastBarsTop = bars.top
            lastBarsRight = bars.right
            lastBarsBottom = bars.bottom
            lastKeyboardBottom = keyboard.bottom
            hasInsets = true
            if (fullscreen) {
                vb.rlRoot.setPadding(0, 0, 0, 0)
            } else {
                vb.rlRoot.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            }
            menuSheet?.setInsets(bars.left, bars.right, bars.bottom)
            siteSheet?.setInsets(bars.left, bars.right, bars.bottom)
            tabSwitcher?.setInsets(bars.left, bars.top, bars.right, bars.bottom)
            bookmarks?.setInsets(bars.left, bars.top, bars.right, bars.bottom, keyboard.bottom)
            downloads?.setInsets(bars.left, bars.top, bars.right, bars.bottom)
            history?.setInsets(bars.left, bars.top, bars.right, bars.bottom, keyboard.bottom)
            sync?.setInsets(bars.left, bars.top, bars.right, bars.bottom)
            settings?.setInsets(bars.left, bars.top, bars.right, bars.bottom, keyboard.bottom)
            actionsSheet?.setInsets(bars.left, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        SystemBars.matchIconsToTheme(activity.window)
        //the page changes its size and scroll position when the screen rotates
        vb.root.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) scrollAwayBar.show(animate = false)
        }
    }

    private fun getOrCreateHomeScreen(): HomeScreenView =
        homeScreen ?: (vb.stubHomeScreen.inflate() as HomeScreenView).also { view ->
            view.attach(activity, controller, host.settingsModel, compact = true, callback = homeScreenCallback)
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

    private fun getOrCreateActionsSheet(): PhoneActionsSheet = actionsSheet ?: (vb.stubActionsSheet.inflate() as PhoneActionsSheet).also { view ->
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsRight, lastBarsBottom)
        actionsSheet = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateMenuSheet(): PhoneMenuSheet = menuSheet ?: (vb.stubMenuSheet.inflate() as PhoneMenuSheet).also { view ->
        view.callback = menuCallback
        view.siteSettings.callback = siteSettingsCallback
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsRight, lastBarsBottom)
        menuSheet = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateSiteSheet(): PhoneSiteSheet = siteSheet ?: (vb.stubSiteSheet.inflate() as PhoneSiteSheet).also { view ->
        view.siteSettings.callback = siteSettingsCallback
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsRight, lastBarsBottom)
        siteSheet = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateTabSwitcher(): PhoneTabSwitcher = tabSwitcher ?: (vb.stubTabSwitcher.inflate() as PhoneTabSwitcher).also { view ->
        view.bind(controller)
        view.callback = tabSwitcherCallback
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsTop, lastBarsRight, lastBarsBottom)
        tabSwitcher = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateBookmarks(): PhoneBookmarksView = bookmarks ?: (vb.stubBookmarks.inflate() as PhoneBookmarksView).also { view ->
        view.attach(activity.lifecycleScope, getOrCreateActionsSheet(), bookmarksCallback)
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsTop, lastBarsRight, lastBarsBottom, lastKeyboardBottom)
        bookmarks = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateDownloads(): PhoneDownloadsView = downloads ?: (vb.stubDownloads.inflate() as PhoneDownloadsView).also { view ->
        view.attach(activity.lifecycleScope, getOrCreateActionsSheet(), downloadsCallback)
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsTop, lastBarsRight, lastBarsBottom)
        downloads = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateHistory(): PhoneHistoryView = history ?: (vb.stubHistory.inflate() as PhoneHistoryView).also { view ->
        view.attach(activity.lifecycleScope, getOrCreateActionsSheet(), historyCallback)
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsTop, lastBarsRight, lastBarsBottom, lastKeyboardBottom)
        history = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateSync(): PhoneSyncView = sync ?: (vb.stubSync.inflate() as PhoneSyncView).also { view ->
        view.attach(syncNavigator)
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsTop, lastBarsRight, lastBarsBottom)
        sync = view
        reregisterBackCallbacks()
    }

    private fun getOrCreateSettings(): PhoneSettingsView = settings ?: (vb.stubSettings.inflate() as PhoneSettingsView).also { view ->
        view.attach(activity.lifecycleScope, getOrCreateActionsSheet(), settingsCallback)
        if (hasInsets) view.setInsets(lastBarsLeft, lastBarsTop, lastBarsRight, lastBarsBottom, lastKeyboardBottom)
        settings = view
        reregisterBackCallbacks()
    }

    private val barCallback = object : PhoneBar.Callback {
        override fun navigateBack() {
            controller.goBack()
        }

        override fun reloadOrStop() {
            if (controller.currentTabState.value.loading) controller.stopLoading() else controller.reload()
        }

        override fun showSiteSettings() = showSiteSheet()

        override fun showTabs() {
            vb.vPhoneBar.stopEditing()
            menuSheet?.hide()
            getOrCreateTabSwitcher().show()
        }

        override fun showMenu() = showMenuSheet()

        override fun search(text: String) = host.search(text)

        override fun startVoiceSearch() = host.commands.startVoiceSearch()

        override fun onEditingChanged(editing: Boolean) {
            editingBackCallback.isEnabled = editing
            if (editing) scrollAwayBar.show()
        }
    }

    /** Ends the editing of the address (a first Back hides the keyboard) */
    private val editingBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = vb.vPhoneBar.stopEditing()
    }

    private val menuCallback = object : PhoneMenuSheet.Callback {
        override fun goForward() = controller.goForward()

        override fun openNewTab() {
            host.openInNewTab(host.settingsModel.homePage, controller.tabsStates.size)
        }

        override fun toggleIncognitoMode() = host.toggleIncognitoMode()

        override fun bookmarkPage() {
            activity.lifecycleScope.launch {
                val page = BookmarksNavigator.PageInfo.of(controller.currentTab.value) ?: return@launch
                val bookmark = SimpleBrowser.container.data.favorites.findByUrl(page.url)
                val view = getOrCreateBookmarks()
                if (bookmark != null) view.showForm(bookmark) else view.addPage(page)
            }
        }

        override fun showHistory() = getOrCreateHistory().show()

        override fun showBookmarks() = getOrCreateBookmarks().show()

        override fun showDownloads() = getOrCreateDownloads().show()

        override fun showSendToTv() = getOrCreateSync().show()

        override fun showSettings() = this@PhoneShell.showSettings(null)
    }

    override fun showSettings(category: SettingsNavigator.Category?) {
        vb.vPhoneBar.stopEditing()
        menuSheet?.hide()
        val open = { getOrCreateSettings().show(category) }
        val main = host as? MainActivity
        if (main != null) main.runWithWebEngine(open) else open()
    }

    private val settingsCallback by lazy {
        SettingsShellCallback(host) { icon, message ->
            NotificationView.show(settings?.takeIf { it.isOpen } ?: vb.rlRoot, icon, message)
        }
    }

    private fun showSiteSheet() {
        if (controller.currentTabState.value.host.isEmpty()) return
        controller.refreshSitePermissions()
        vb.vPhoneBar.stopEditing()
        menuSheet?.hide()
        val sheet = getOrCreateSiteSheet()
        controller.currentTabState.value.let(sheet::render)
        sheet.show()
    }

    /** The Bookmark button of the sheet is selected on a page that is bookmarked */
    private fun showMenuSheet() {
        val sheet = getOrCreateMenuSheet()
        lastTabState?.let(sheet::render)
        sheet.setBookmarked(false)
        sheet.show()
        val page = BookmarksNavigator.PageInfo.of(controller.currentTab.value) ?: return
        activity.lifecycleScope.launch {
            sheet.setBookmarked(SimpleBrowser.container.data.favorites.findByUrl(page.url) != null)
        }
    }

    private val bookmarksCallback = object : BookmarksNavigator.ShellCallback {
        override fun currentPage() = BookmarksNavigator.PageInfo.of(controller.currentTab.value)

        override fun openBookmark(url: String) = host.navigate(url)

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

        override val bookmarkFiles get() = this@PhoneShell.bookmarkFiles
    }

    private val bookmarkFiles by lazy { DeviceBookmarkFiles(activity) }

    private val historyCallback = object : HistoryNavigator.ShellCallback {
        override fun open(url: String) = host.navigate(url)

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

    /** The switcher stays open when tabs are closed, it closes when a tab is chosen or opened */
    private val tabSwitcherCallback = object : PhoneTabSwitcher.Callback {
        override fun selectTab(tab: BrowserTab) {
            val main = host as? MainActivity
            if (main != null && !HomePageUrl.isBuiltInHome(tab.url, AppContext.provideConfig())) {
                main.runWithWebEngine {
                    controller.changeTab(tab)
                    tabSwitcher?.hide()
                }
            } else {
                controller.changeTab(tab)
                tabSwitcher?.hide()
            }
        }

        override fun closeTab(tab: BrowserTab) = controller.closeTab(tab)

        /** Leaves one tab with the home page */
        override fun closeAllTabs() {
            val tab = host.openInNewTab(host.settingsModel.homePage, controller.tabsStates.size) ?: return
            controller.closeOtherTabs(tab)
        }

        override fun openNewTab() {
            host.openInNewTab(host.settingsModel.homePage, controller.tabsStates.size)
        }

        override fun toggleIncognitoMode() = host.toggleIncognitoMode()
    }

    private val downloadsModel = ActiveModelsRepository.get(DownloadsModel::class, activity)
    private val downloadDevice by lazy { DeviceDownloads(activity) }

    private val downloadsCallback = object : DownloadsNavigator.ShellCallback {
        override val downloads get() = downloadsModel.downloads
        override val downloadCommands get() = host.downloadCommands
        override val downloadDevice get() = this@PhoneShell.downloadDevice

        override fun showMessage(icon: Int, message: String) {
            NotificationView.show(vb.rlRoot, icon, message)
        }

        override fun confirmClearAll(request: DownloadsNavigator.ClearAllRequest, onConfirm: (Boolean) -> Unit) =
            ClearDownloadsDialog.show(activity, request, onConfirm)
    }

    private val syncSettings by lazy { SyncSettings(activity, AppContext.provideConfig().prefs) }
    private val syncDiscovery by lazy { SyncDiscovery(activity) }
    private val syncClient by lazy { SyncClient(syncSettings, { SimpleBrowser.container.data.pairedDevices }, syncDiscovery::find) }

    /** Callbacks waiting for the answer of the user about the local network */
    private var localNetworkCallbacks: MutableList<() -> Unit>? = null

    private val syncHost = object : PhoneSyncNavigator.Host {
        override fun render(screen: PhoneSyncNavigator.Screen, busy: PhoneSyncNavigator.Busy?) {
            sync?.render(screen, busy)
        }

        override fun showMessage(message: String) {
            NotificationView.show(sync?.takeIf { it.isOpen } ?: vb.rlRoot, R.drawable.ic_tv, message)
        }

        override fun ensureLocalNetworkAccess(onGranted: () -> Unit) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN || ContextCompat.checkSelfPermission(activity,
                    Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) {
                onGranted()
                return
            }
            localNetworkCallbacks?.let {
                it += onGranted
                return
            }
            val callbacks = mutableListOf(onGranted)
            localNetworkCallbacks = callbacks
            activity.launchForResult(ActivityResultContracts.RequestPermission(), Manifest.permission.ACCESS_LOCAL_NETWORK) { granted ->
                localNetworkCallbacks = null
                if (granted) {
                    callbacks.forEach { it() }
                } else {
                    showMessage(activity.getString(R.string.sync_local_network_needed))
                }
            }
        }

        override fun confirmBookmarks(title: String, changes: BookmarksReplacer.Changes, onConfirm: () -> Unit) {
            var message = activity.getString(R.string.sync_bookmarks_preview, changes.added, changes.updated, changes.removed)
            if (changes.removedTitles.isNotEmpty()) {
                message += "\n\n" + activity.getString(R.string.sync_bookmarks_will_be_deleted) + "\n" +
                    changes.removedTitles.joinToString("\n") { "• $it" }
            }
            AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.sync_update) { _, _ -> onConfirm() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        //the home page shows the bookmarks of its folder
        override fun onBookmarksChanged() {
            controller.modelScope.launch { controller.homePageLinks.load() }
        }

        override fun confirmForget(tv: PairedDevice, onConfirm: () -> Unit) {
            AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.sync_forget_tv_confirm, tv.name))
                .setPositiveButton(R.string.sync_forget) { _, _ -> onConfirm() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        override fun confirmPairing(link: SyncLink, replacingName: String?, onConfirm: () -> Unit, onCancel: () -> Unit) {
            val name = link.tvName.ifBlank { link.tvId }
            val addresses = link.addresses.joinToString(", ")
            val message = if (replacingName != null) {
                activity.getString(R.string.sync_pair_confirm_replace_message, name, addresses, link.port, replacingName)
            } else {
                activity.getString(R.string.sync_pair_confirm_message, name, addresses, link.port)
            }
            var decided = false
            AlertDialog.Builder(activity)
                .setTitle(R.string.sync_pair_confirm_title)
                .setMessage(message)
                .setPositiveButton(R.string.sync_pair_confirm_button) { _, _ ->
                    if (!decided) {
                        decided = true
                        onConfirm()
                    }
                }
                .setNegativeButton(R.string.cancel) { _, _ ->
                    if (!decided) {
                        decided = true
                        onCancel()
                    }
                }
                .setOnCancelListener {
                    if (!decided) {
                        decided = true
                        onCancel()
                    }
                }
                .show()
        }

        /** The tabs with web pages */
        override fun tabs(): Pair<List<SyncTab>, Int> {
            val tabs = controller.tabsStates.filter { SyncRequests.isAllowedUrl(it.url) }
            return tabs.map { SyncTab(it.url, it.title) } to tabs.indexOf(controller.currentTab.value)
        }

        override fun pickFiles(onPicked: (List<Uri>) -> Unit) {
            try {
                activity.launchForResult(ActivityResultContracts.OpenMultipleDocuments(), arrayOf("*/*")) { uris ->
                    if (uris.isNotEmpty()) onPicked(uris)
                }
            } catch (e: ActivityNotFoundException) {
                showMessage(activity.getString(R.string.sync_no_file_picker))
            }
        }

        override fun keepScreenOn(on: Boolean) {
            //the setting keeps it on anyway
            if (on) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else if (!host.settingsModel.keepScreenOn.value) {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        override fun close() {
            sync?.hide()
        }
    }

    private val syncNavigator by lazy {
        PhoneSyncNavigator(activity, syncClient, SimpleBrowser.container.data.pairedDevices,
            SimpleBrowser.container.data.favorites,
            LocalBookmarks({ SimpleBrowser.container.data }, BookmarksBackup(activity.filesDir), activity.getString(R.string.home_page)),
            activity.lifecycleScope, syncHost)
    }

    /** The link of the QR code of a TV: pairs with it */
    override fun handleSyncLink(link: SyncLink?): Boolean {
        if (link != null && syncSettings.isUsedPairingLink(link)) return true
        showPage()
        getOrCreateSync().show()
        if (link == null) {
            syncHost.showMessage(activity.getString(R.string.sync_pairing_failed))
        } else {
            syncNavigator.pair(link) { syncSettings.markPairingLinkUsed(link) }
        }
        return true
    }

    /** The snackbar tells when a download ends, with the action OK would do on its row */
    private fun onDownloadEvent(event: DownloadEvent) {
        if (downloads?.isOpen == true) return
        val item = event.item
        when (event) {
            is DownloadEvent.Completed -> {
                val apk = DownloadFileActions.canInstall(item.toDownload())
                vb.vSnackbar.show(R.drawable.ic_check, activity.getString(R.string.download_complete), item.filename,
                    activity.getString(if (apk) R.string.install else R.string.open)) {
                    if (apk) downloadDevice.install(item) else downloadDevice.open(item)
                }
            }
            is DownloadEvent.Failed -> vb.vSnackbar.show(R.drawable.ic_error,
                activity.getString(R.string.download_failed_named, item.filename), null,
                activity.getString(R.string.show)) { getOrCreateDownloads().show(item.id) }
        }
    }

    /**
     * The site settings of the site sheet and of the menu sheet keep the sheet open: changing ad blocking
     * or the site view reloads the page under it. The site header of the menu sheet opens the site sheet.
     */
    private val siteSettingsCallback = object : SiteSettingsView.Callback {
        override fun toggleAdBlock() = host.toggleSiteAdBlock()

        override fun choosePopupBlockLevel() = host.choosePopupBlockLevel()

        override fun chooseSiteView() = host.chooseSiteView()

        override fun clearSiteData() = host.clearSiteData()

        override fun revokePermissions() = host.revokeSitePermissions()

        override fun openSiteSettings() = showSiteSheet()
    }

    //after the callbacks: properties are initialized in their order
    init {
        vb.vPhoneBar.callback = barCallback
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                downloadsModel.events.collect(::onDownloadEvent)
            }
        }
        controller.tabsStates.subscribe(activity, observer = { vb.vPhoneBar.setTabCount(it.size) })
    }

    /** Lowest priority: back in the page, or out of the app (to the launcher) when it has no history */
    private val pageBackCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (!controller.goBack()) {
                onNoBackHistory()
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
        add(pageBackCallback)
        add(editingBackCallback)
        menuSheet?.backCallback?.let(::add)
        siteSheet?.backCallback?.let(::add)
        tabSwitcher?.backCallback?.let(::add)
        bookmarks?.backCallback?.let(::add)
        downloads?.backCallback?.let(::add)
        history?.backCallback?.let(::add)
        sync?.backCallback?.let(::add)
        settings?.backCallback?.let(::add)
        actionsSheet?.backCallback?.let(::add)
        add(fullscreen)
        //highest priority: Back cancels the voice input in progress
        add(voiceSearch)
    }

    /** Videos are mostly wide: fullscreen turns the screen to landscape (either way, whatever the rotation lock) */
    override fun onFullscreenChanged(fullscreen: Boolean) {
        this.fullscreen = fullscreen
        if (fullscreen) {
            vb.vPhoneBar.stopEditing()
            menuSheet?.hide()
            siteSheet?.hide()
            tabSwitcher?.hide()
            actionsSheet?.hide()
            bookmarks?.hide()
            downloads?.hide()
            history?.hide()
            sync?.hide()
            settings?.hide()
            vb.vSnackbar.hide()
            scrollAwayBar.show(animate = false)
        }
        vb.vPhoneBar.visibility = if (fullscreen) View.GONE else View.VISIBLE
        activity.requestedOrientation =
            if (fullscreen) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else screenOrientation
        ViewCompat.requestApplyInsets(vb.root)
    }

    override fun showBusy(busy: Boolean) {
        vb.progressBarGeneric.visibility = if (busy) View.VISIBLE else View.GONE
    }

    override fun onTabsLoaded() {}

    /** Touch only: the page gets the touches, the virtual cursor is never shown */
    override fun onTabViewCreated(tab: BrowserTab) {
        tab.webEngine.virtualCursor?.setVirtualCursorMode(false)
    }

    override fun render(state: CurrentTabState) {
        lastTabState = state
        val homeChanged = state.isHomePage != showingHome
        showingHome = state.isHomePage
        if (state.isHomePage) {
            getOrCreateHomeScreen().visibility = View.VISIBLE
        } else {
            homeScreen?.visibility = View.GONE
        }
        vb.flWebViewContainer.visibility = if (state.isHomePage) View.GONE else View.VISIBLE
        if (homeChanged) {
            if (state.isHomePage) {
                scrollAwayBar.show(animate = false)
                getOrCreateHomeScreen().onShown()
            } else {
                homeScreen?.onHidden()
            }
        }
        //another tab or page, or the page starts loading
        if (state.url != renderedUrl || (state.loading && !renderedLoading)) {
            scrollAwayBar.show()
        }
        renderedUrl = state.url
        renderedLoading = state.loading
        vb.vPhoneBar.render(state)
        menuSheet?.takeIf { it.isOpen }?.render(state)
        siteSheet?.takeIf { it.isOpen }?.render(state)
    }

    /**
     * Only scrolling by the user moves the bar: the page also scrolls by itself (when it is laid out
     * again after a rotation, restores its position or jumps to an anchor)
     */
    override fun onPageScrolled(scrollY: Int, dy: Int) {
        if (fullscreen || editingBackCallback.isEnabled || !vb.flWebViewContainer.isTouchedRecently) return
        scrollAwayBar.onPageScrolled(scrollY, dy)
    }

    override fun onUiEvent(event: BrowserUiEvent) {
        when (event) {
            is BrowserUiEvent.Progress -> {
                vb.progressBar.visibility = if (event.value < 100) View.VISIBLE else View.GONE
                vb.progressBar.progress = event.value
            }
            is BrowserUiEvent.PopupBlocked -> {
                val msg = activity.getString(if (event.newTab) R.string.new_tab_blocked else R.string.popup_dialog_blocked)
                NotificationView.show(vb.rlRoot, R.drawable.ic_block_popups, msg)
            }
            else -> {}
        }
    }

    /** Phones have the system Back and Home: no history leaves the app without closing it */
    override fun onNoBackHistory() {
        activity.moveTaskToBack(true)
    }

    override fun showMessage(icon: Int, message: String) {
        NotificationView.show(vb.rlRoot, icon, message)
    }

    override fun showPage() {
        sync?.hide()
        settings?.hide()
        vb.vPhoneBar.stopEditing()
        menuSheet?.hide()
        siteSheet?.hide()
        tabSwitcher?.hide()
        actionsSheet?.hide()
        bookmarks?.hide()
        downloads?.hide()
        history?.hide()
    }

    override fun onDownloadStarted(download: Download) {
        vb.vSnackbar.show(R.drawable.ic_downloads, activity.getString(R.string.downloading_named_file, download.filename),
            null, activity.getString(R.string.show)) { getOrCreateDownloads().show(download.id) }
    }

    override fun showAllDownloads(focusId: Long?) {
        menuSheet?.hide()
        getOrCreateDownloads().show(focusId)
    }

    /** A long press on a link: the actions for the link (there is no cursor menu) */
    override fun showContextMenu(
        tab: BrowserTab, uiHost: EngineUiHost, cursorDrawer: CursorDrawerDelegate,
        baseUri: String?, linkUri: String?, srcUri: String?,
        title: String?, altText: String?, textContent: String?, x: Int, y: Int
    ) {
        uiHost.suggestActionsForLink(baseUri, linkUri, srcUri, title, altText, textContent, x, y)
    }
}
