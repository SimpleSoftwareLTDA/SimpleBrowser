package com.simplesoftware.browser.browser

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.simplesoftware.browser.BuildConfig
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.activity.main.TabUiHost
import com.simplesoftware.browser.model.HomePageLink
import com.simplesoftware.browser.model.HostConfig
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.model.TabEntity
import com.simplesoftware.browser.singleton.FaviconsPool
import com.simplesoftware.browser.utils.Utils
import com.simplesoftware.browser.utils.activemodel.ActiveModel
import com.simplesoftware.browser.utils.observable.ObservableList
import com.simplesoftware.browser.utils.observable.ObservableValue
import com.simplesoftware.browser.webengine.DownloadRequest
import com.simplesoftware.browser.webengine.EngineUiHost
import com.simplesoftware.browser.webengine.SiteView
import com.simplesoftware.browser.webengine.TabEngineEvents
import com.simplesoftware.browser.webengine.WebEngine
import com.simplesoftware.browser.webengine.WebEngineCallbacks
import com.simplesoftware.browser.webengine.WebEngineFactory
import com.simplesoftware.browser.webengine.mediaPlayback
import com.simplesoftware.browser.webengine.siteView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Browser core: owns the tabs (their list, the current one, their persistence) and
 * performs navigation in them. Knows nothing about the UI that shows the tabs:
 * the UI attaches itself as [TabViewHost].
 */
class BrowserController : ActiveModel() {
    companion object {
        var TAG: String = BrowserController::class.java.simpleName
        /** The engine file loads in tens of milliseconds; a slow storage must not keep the tabs waiting */
        private const val AD_BLOCK_LOAD_TIMEOUT_MS = 1000L
        /** The url of a tab that shows no page */
        const val BLANK_URL = "about:blank"
        /** Minimum interval between trailing blocked-ad counter UI updates during ad bursts */
        internal const val BLOCKED_ADS_PUBLISH_DELAY_MS = 150L
        /** Short settle delay so background persistence does not contend with tab switches or activity pause */
        internal const val DEFERRED_SAVE_DELAY_MS = 1_500L
        /** After the first page of the process, like the first check of the ad-block lists */
        private const val DISK_CLEANUP_DELAY_MS = 30_000L
    }

    /**
     * The UI that shows the current tab: creates engine views and holds them.
     */
    interface TabViewHost {
        val tabsContainer: ViewGroup

        /** Creates the view of the tab's engine; null if the engine can not create it */
        fun createTabView(tab: BrowserTab): View?

        /** What the engine of the tab needs from the UI */
        fun uiHost(tab: BrowserTab): EngineUiHost
    }

    /** Set while an activity shows the tabs */
    var viewHost: TabViewHost? = null
    /**
     * The site view of sites without their own: the activity sets it from the interface it shows
     * (mobile on TV and on phones)
     */
    @Volatile
    var interfaceSiteView = SiteView.MOBILE

    private val _currentTabState = MutableStateFlow(CurrentTabState())
    val currentTabState: StateFlow<CurrentTabState> = _currentTabState.asStateFlow()

    private val uiEventsChannel = Channel<BrowserUiEvent>(Channel.UNLIMITED)
    /** One-time events for the UI; should have a single collector */
    val uiEvents: Flow<BrowserUiEvent> = uiEventsChannel.receiveAsFlow()
    private val mainHandler = Handler(Looper.getMainLooper())

    var loaded = false
    val currentTab = ObservableValue<BrowserTab?>(null)
    val tabsStates = ObservableList<BrowserTab>()
    private val config = AppContext.provideConfig()
    private var incognitoMode = config.incognitoMode
    //all tabs writes go through this queue: they are not cancelled with the model and do not overlap
    private val writes = SimpleBrowser.container.tabWrites
    private val tabFiles = SimpleBrowser.container.tabFiles
    private val data = SimpleBrowser.container.data
    private val hostConfigs = data.hostConfigs
    val homePageLinks = HomePageLinks(config, data.history, data.favorites)
    private val historyLogger = VisitedHistoryLogger(modelScope, data.history)
    private var historyLoaded = false
    private var homePageLinksLoaded = false
    private var pausedTab: BrowserTab? = null
    private var pausedTabUrl: String? = null
    private var activityStopped = false
    private var activityResumed = false
    private var pageSuspendedByOverlay = false
    private val pendingThumbnails = HashMap<BrowserTab, Bitmap>()
    private var suppressPublishDepth = 0
    private var publishPending = false

    private inline fun withCoalescedPublish(block: () -> Unit) {
        suppressPublishDepth++
        try {
            block()
        } finally {
            suppressPublishDepth--
            if (suppressPublishDepth == 0 && publishPending) {
                publishPending = false
                publishState()
            }
        }
    }

    init {
        currentTab.subscribe({ publishState() }, false)
        tabsStates.subscribe({
            //auto-update positions only for tabs whose position actually changed
            val changedTabs = ArrayList<BrowserTab>()
            tabsStates.forEachIndexed { index, webTabState ->
                if (webTabState.position != index) {
                    webTabState.position = index
                    changedTabs.add(webTabState)
                }
            }
            if (changedTabs.isNotEmpty()) {
                writes.enqueue {
                    //ids of new tabs are known only when their inserts (enqueued earlier) are done
                    val positions = HashMap<Long, Int>(changedTabs.size)
                    for (tab in changedTabs) {
                        if (tab.id != 0L) positions[tab.id] = tab.position
                    }
                    if (positions.isNotEmpty()) {
                        data.tabs.updatePositions(positions)
                    }
                }
            }
        }, false)
    }

    fun loadState() = modelScope.launch(Dispatchers.Main) {
        if (loaded) {
            // Reload if the incognito mode changed since the last load.
            if (incognitoMode != config.incognitoMode) {
                incognitoMode = config.incognitoMode
                loaded = false
            } else {
                return@launch
            }
        }
        val loadedTabs = coroutineScope {
            //engines ask for them synchronously as soon as pages start loading
            val siteSettingsJob = launch { hostConfigs.loadSiteSettings() }
            //the ad blocking engine of its file (a build from the lists goes on in the background)
            val adBlockJob = launch { SimpleBrowser.container.adBlock.awaitLoaded(AD_BLOCK_LOAD_TIMEOUT_MS) }
            val tabsDeferred = async {
                //tabs of the previous activity instance may be still saving
                writes.awaitPending()
                val tabs = data.tabs.load(config.incognitoMode).map(BrowserTab::fromEntity)
                val startTab = tabs.firstOrNull { it.selected } ?: tabs.firstOrNull()
                val stateFile = startTab?.takeIf { !HomePageUrl.isBuiltInHome(it.url, config) }?.wvStateFileName
                if (stateFile != null) {
                    withContext(Dispatchers.IO) { tabFiles.prefetchEngineState(stateFile) }
                }
                tabs
            }
            siteSettingsJob.join()
            adBlockJob.join()
            tabsDeferred.await()
        }
        tabsStates.replaceAll(loadedTabs)
        loaded = true
    }

    private fun ensureHomePageLinksLoaded() {
        if (homePageLinksLoaded) return
        homePageLinksLoaded = true
        modelScope.launch { homePageLinks.load() }
    }

    private fun ensureHistoryLoaded() {
        if (historyLoaded) return
        historyLoaded = true
        modelScope.launch {
            initHistory()
            //let the first page load before touching the disk again
            delay(DISK_CLEANUP_DELAY_MS)
            pruneOrphanTabFiles()
            withContext(Dispatchers.IO) { FaviconsPool.trimDiskCache() }
        }
    }

    /** Deletes files of tabs that no longer exist, in either mode (left by a crash or an interrupted write) */
    private suspend fun pruneOrphanTabFiles() {
        try {
            writes.awaitPending()
            val saved = data.tabs.load(false) + data.tabs.load(true)
            val stateFiles = HashSet<String>()
            val thumbnails = HashSet<String>()
            for (tab in saved) {
                tab.wvStateFileName?.let(stateFiles::add)
                tab.thumbnailHash?.let(thumbnails::add)
            }
            for (tab in tabsStates) {
                tab.wvStateFileName?.let(stateFiles::add)
                tab.thumbnailHash?.let(thumbnails::add)
            }
            val removed = withContext(Dispatchers.IO) { tabFiles.pruneOrphans(stateFiles, thumbnails) }
            if (removed > 0) Log.i(TAG, "Pruned $removed orphan tab files")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to prune orphan tab files", e)
        }
    }

    private suspend fun initHistory() {
        Log.d(TAG, "initHistory")
        try {
            //its title changes when the page shown again gets one; do not overwrite a visit recorded while loading
            val last = data.history.last(1).firstOrNull()?.also { it.saved = true }
            if (historyLogger.lastHistoryItem == null) {
                historyLogger.lastHistoryItem = last
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
        }
        data.history.trim()
    }

    /**
     * Stores the tab: its database row and, if [withFiles], its engine state and changed thumbnail.
     * When [defer] is true, the write waits briefly so it does not compete with foreground page loads.
     */
    fun saveTab(tab: BrowserTab, withFiles: Boolean = true, defer: Boolean = false): Job {
        //the tab as it is now: it may change (or drop its state and thumbnail) before the write runs
        val snapshot = tab.toEntity()
        val files = if (withFiles) {
            TabFilesSnapshot(
                state = tab.savedState,
                //an engine that was never created has no new state
                enginePrefix = if (tab.isWebEngineCreated) tab.webEngine.stateFilePrefix else null,
                thumbnail = tab.takeChangedThumbnail()
            )
        } else {
            null
        }
        files?.thumbnail?.let { pendingThumbnails[tab] = it }
        return writes.enqueue(delayMs = if (defer) DEFERRED_SAVE_DELAY_MS else 0L) {
            writeTab(tab, snapshot, files)
        }
    }

    private class TabFilesSnapshot(val state: Any?, val enginePrefix: String?, val thumbnail: Bitmap?)

    /**
     * Writes the [snapshot] of the tab with its id and file names, which are known only here:
     * the earlier writes of the tab give them. The write queue runs on the main thread, so the tab
     * is read and changed here, between the background writes of the files and of the database.
     */
    private suspend fun writeTab(tab: BrowserTab, snapshot: TabEntity, files: TabFilesSnapshot?) {
        if (files != null) {
            val oldStateFile = tab.wvStateFileName
            val oldThumbnail = tab.thumbnailHash
            val (stateFile, thumbnailName) = withContext(Dispatchers.IO) {
                val stateFile = files.enginePrefix?.let { tabFiles.writeEngineState(files.state, it, oldStateFile) }
                    ?: oldStateFile
                val thumbnailName = files.thumbnail?.let { tabFiles.writeThumbnail(it, oldThumbnail) } ?: oldThumbnail
                stateFile to thumbnailName
            }
            tab.wvStateFileName = stateFile
            tab.thumbnailHash = thumbnailName
            if (files.thumbnail != null && pendingThumbnails[tab] === files.thumbnail) {
                pendingThumbnails.remove(tab)
            }
        }

        val entity = snapshot.copy(id = tab.id, wvStateFileName = tab.wvStateFileName, thumbnailHash = tab.thumbnailHash)
        tab.id = data.tabs.save(entity)
    }

    /** Removes the tab, its engine, its row and its files without selecting another tab */
    fun onCloseTab(tab: BrowserTab) = removeTabs(listOf(tab))

    private fun removeTabs(tabs: List<BrowserTab>) {
        for (tab in tabs) {
            pendingThumbnails.remove(tab)
            if (pausedTab === tab) {
                pausedTab = null
                pausedTabUrl = null
            }
            if (tab.isWebEngineCreated) {
                tab.webEngine.onDetachFromWindow(completely = true, destroyTab = true)
            }
        }
        tabsStates.removeAll(tabs.toSet())
        writes.enqueue {
            val filesToRemove = ArrayList<Pair<String?, String?>>(tabs.size)
            for (tab in tabs) {
                //the id and the file names are final here: earlier writes of the tab are done
                filesToRemove.add(tab.wvStateFileName to tab.thumbnailHash)
                if (tab.id != 0L) {
                    data.tabs.delete(tab.id)
                }
            }
            if (filesToRemove.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    for ((stateFile, thumbnailName) in filesToRemove) {
                        tabFiles.removeFiles(stateFile, thumbnailName)
                    }
                }
            }
        }
    }

    fun onCloseAllTabs(): Job {
        val tabsClone = ArrayList(tabsStates)
        pendingThumbnails.clear()
        pausedTab = null
        pausedTabUrl = null
        for (tab in tabsClone) {
            if (tab.isWebEngineCreated) {
                tab.webEngine.onDetachFromWindow(completely = true, destroyTab = true)
            }
        }
        tabsStates.clear()
        return writes.enqueue { deleteTabs(tabsClone) }
    }

    private suspend fun deleteTabs(tabsClone: List<BrowserTab>) {
        val files = tabsClone.map { it.wvStateFileName to it.thumbnailHash }
        data.tabs.deleteAll(config.incognitoMode)
        withContext(Dispatchers.IO) {
            files.forEach { (stateFile, thumbnailName) -> tabFiles.removeFiles(stateFile, thumbnailName) }
        }
    }

    override fun onClear() {
        mainHandler.removeCallbacksAndMessages(null)
        blockedAdsPublishScheduled = false
        blockedAdsDirty = false
    }

    fun onDetachActivity(host: TabViewHost) {
        if (viewHost !== host) return
        for (tab in tabsStates) {
            if (tab.isWebEngineCreated) {
                tab.webEngine.onDetachFromWindow(completely = true, destroyTab = false)
            }
        }
        viewHost = null
    }

    fun onActivityStart() {
        activityStopped = false
    }

    fun onActivityStop() {
        activityStopped = true
    }

    /**
     * Suspends or resumes the active page engine while an opaque fullscreen overlay (such as the
     * built-in player) covers it. Resuming only takes effect while the activity is resumed.
     */
    fun setPageSuspendedByOverlay(suspended: Boolean) {
        if (pageSuspendedByOverlay == suspended) return
        pageSuspendedByOverlay = suspended
        val tab = currentTab.value ?: return
        if (HomePageUrl.isBuiltInHomeUrl(tab.url) || !tab.isWebEngineCreated) return
        if (suspended) {
            tab.webEngine.onPause()
        } else if (activityResumed && tab.webEngine.getView() != null) {
            tab.webEngine.onResume()
        }
    }

    fun onActivityResume() {
        pausedTab = null
        pausedTabUrl = null
        activityStopped = false
        activityResumed = true
        val tab = currentTab.value ?: return
        if (HomePageUrl.isBuiltInHomeUrl(tab.url) || !tab.isWebEngineCreated) return
        if (tab.webEngine.getView() == null) {
            // The engine view was dropped while paused (for example, the OS killed the renderer):
            // recreate and restore it cleanly instead of calling onResume() on a missing view.
            val wasLoading = tab.loading
            tab.loading = false
            changeTab(tab)
            if (tab.webEngine.getView() != null) {
                if (pageSuspendedByOverlay && !HomePageUrl.isBuiltInHomeUrl(tab.url) && tab.isWebEngineCreated) {
                    tab.webEngine.onPause()
                }
                publishState()
            } else if (wasLoading) {
                publishState()
            }
        } else if (!pageSuspendedByOverlay) {
            tab.webEngine.onResume()
        }
    }

    fun onActivityPause() {
        activityResumed = false
        currentTab.value?.apply {
            if (HomePageUrl.isBuiltInHomeUrl(url) || !isWebEngineCreated) {
                saveTab(this@apply, withFiles = false, defer = !activityStopped)
                return@apply
            }
            webEngine.onPause()
            // Preserve the last valid savedState if the view was already dropped (e.g. renderer killed while paused).
            val hasView = webEngine.getView() != null
            if (hasView) {
                onPause()
                pausedTab = this
                pausedTabUrl = url
            }
            saveTab(this@apply, withFiles = hasView, defer = !activityStopped)
        }
    }

    /**
     * Loads the saved thumbnail of the tab if it has none in memory (falling back to any
     * bitmap still awaiting a deferred disk write).
     */
    suspend fun loadThumbnail(tab: BrowserTab): Bitmap? {
        tab.thumbnail?.let { return it }
        pendingThumbnails[tab]?.let { return it }
        val name = tab.thumbnailHash ?: return null
        val thumbnail = withContext(Dispatchers.IO) { tabFiles.loadThumbnail(name) }
        if (tab.thumbnail == null) {
            tab.thumbnail = thumbnail
        }
        return tab.thumbnail
    }

    fun trimMemory(level: Int = ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        tabFiles.clearPrefetchedStates()
        val releaseWebViews = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (releaseWebViews) {
            FaviconsPool.clear()
        } else {
            FaviconsPool.evictBitmaps()
        }
        for (tab in tabsStates) {
            if (!tab.selected) {
                tab.trimMemory(releaseWebView = releaseWebViews, releaseThumbnail = true)
            }
        }
    }

    /**
     * Opens the tab that was selected last time, or a new tab with the home page if there are no tabs.
     */
    fun selectStartTab() {
        if (tabsStates.isEmpty()) {
            openInNewTab(config.homePage, 0, navigateImmediately = true)
            tabFiles.clearPrefetchedStates()
            return
        }
        //no selected tab may happen in some error states
        changeTab(tabsStates.firstOrNull { it.selected } ?: tabsStates[0])
        tabFiles.clearPrefetchedStates()
    }

    /**
     * @return the new tab or null if its engine view can not be created
     */
    fun openInNewTab(url: String, index: Int, navigateImmediately: Boolean): BrowserTab? {
        if (BuildConfig.DEBUG) Log.d(TAG, "openInNewTab: url: $url, index: $index, navigateImmediately: $navigateImmediately")
        val host = viewHost ?: return null
        val isHome = HomePageUrl.isBuiltInHome(url, config)
        val tab = BrowserTab(url = url, incognito = config.incognitoMode)
        if (!isHome) {
            host.createTabView(tab) ?: return null
        }
        tabsStates.add(index, tab)
        changeTab(tab)
        if (navigateImmediately && !isHome) {
            navigate(url)
        }
        return tab
    }

    /**
     * Adds a tab at [index] without showing it: its page loads when it is shown, like a restored tab.
     */
    fun addBackgroundTab(url: String, title: String, index: Int): BrowserTab {
        val tab = BrowserTab(url = url, title = title, incognito = config.incognitoMode)
        tabsStates.add(index.coerceIn(0, tabsStates.size), tab)
        saveTab(tab, withFiles = false)
        return tab
    }

    /**
     * Opens a new tab right after the current one (at the end if there is no current tab).
     */
    fun openInNewTabAfterCurrent(url: String, navigateImmediately: Boolean): BrowserTab? {
        var index = tabsStates.indexOf(currentTab.value)
        index = if (index == -1) tabsStates.size else index + 1
        return openInNewTab(url, index, navigateImmediately)
    }

    /**
     * Opens an empty tab right after the current one for a window the page has opened.
     * @return the engine view of the new tab
     */
    fun openWindowTab(): View? {
        val host = viewHost ?: return null
        val tab = BrowserTab(incognito = config.incognitoMode)
        val webView = host.createTabView(tab) ?: return null
        val currentTab = currentTab.value ?: return null
        val index = tabsStates.indexOf(currentTab) + 1
        tabsStates.add(index, tab)
        changeTab(tab)
        return webView
    }

    /**
     * Closes the tab. If it was the current one, the tab that takes its place (the next one, or the previous
     * one if it was the last) becomes current. Closing the only tab opens a new one with the home page.
     */
    fun closeTab(tab: BrowserTab) {
        val position = tabsStates.indexOf(tab)
        if (position == -1) return
        withCoalescedPublish {
            val wasCurrent = currentTab.value == tab
            if (wasCurrent) {
                currentTab.value = null
            }
            when {
                tabsStates.size == 1 -> openInNewTab(config.homePage, 0, navigateImmediately = true)

                !wasCurrent -> {}

                position < tabsStates.size - 1 -> changeTab(tabsStates[position + 1])

                else -> changeTab(tabsStates[position - 1])
            }
            onCloseTab(tab)
        }
    }

    /**
     * Closes all tabs but [tab], which becomes the current one.
     */
    fun closeOtherTabs(tab: BrowserTab) {
        if (tab !in tabsStates) return
        changeTab(tab)
        removeTabs(tabsStates.filter { it != tab })
    }

    /**
     * Moves the tab by [offset] places (negative to the start).
     * @return false if the tab can not move that far
     */
    fun moveTab(tab: BrowserTab, offset: Int): Boolean {
        val from = tabsStates.indexOf(tab)
        if (from == -1) return false
        val to = from + offset
        if (offset == 0 || to < 0 || to >= tabsStates.size) return false
        tabsStates.move(from, to)
        return true
    }

    fun findTabBySession(internalRepresentation: Any): BrowserTab? =
        tabsStates.firstOrNull { it.webEngine.isSameSession(internalRepresentation) }

    /**
     * Loads the url in the current tab or in a new tab if there is no current one.
     */
    fun navigate(url: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, "navigate: $url")
        val tab = currentTab.value
        if (tab != null) {
            if (HomePageUrl.isBuiltInHome(url, config)) {
                val fromLiveWebPage = tab.isWebEngineCreated && !HomePageUrl.isBuiltInHomeUrl(tab.url)
                showHome(tab, backToEngine = fromLiveWebPage, forwardToEngine = false)
                saveTab(tab, withFiles = false, defer = !activityStopped)
                return
            }
            val host = viewHost ?: return
            val wasHome = HomePageUrl.isBuiltInHome(tab.url, config)
            if (wasHome) {
                tab.homeBehindEngine = if (tab.engineBackFromHome) false else (!tab.isWebEngineCreated || tab.homeBehindEngine)
                tab.engineBackFromHome = false
                tab.engineForwardFromHome = false
            }
            if (!ensureEngineAttached(tab, host, applyView = false)) return
            tab.certificateErrorHost = null
            tab.url = url
            publishState()
            applySiteView(tab)
            tab.webEngine.loadUrl(HomePageUrl.resolve(url, config))
        } else {
            openInNewTab(url, 0, navigateImmediately = true)
        }
    }

    private fun ensureEngineAttached(tab: BrowserTab, host: TabViewHost, applyView: Boolean = true): Boolean {
        val created = !tab.isWebEngineCreated || tab.webEngine.getView() == null
        if (created) {
            host.createTabView(tab) ?: return false
        }
        val wasDetached = created || tab.webEngine.getView()?.parent == null || HomePageUrl.isBuiltInHomeUrl(tab.url)
        if (wasDetached) {
            if (applyView) applySiteView(tab)
            tab.webEngine.onAttachToWindow(engineCallback(tab, host), host.tabsContainer)
            tab.webEngine.setNetworkAvailable(Utils.isNetworkConnected(AppContext.get()))
        }
        return true
    }

    private fun showHome(tab: BrowserTab, backToEngine: Boolean, forwardToEngine: Boolean) {
        val hasEnginePage = tab.isWebEngineCreated &&
            !tab.webEngine.url.isNullOrEmpty() &&
            !HomePageUrl.isBuiltInHomeUrl(tab.webEngine.url!!)
        if (tab.isWebEngineCreated) {
            tab.webEngine.stopLoading()
            tab.webEngine.mediaPlayback?.pausePlayback()
            tab.webEngine.onPause()
        }
        tab.engineBackFromHome = backToEngine && hasEnginePage
        tab.engineForwardFromHome = forwardToEngine && hasEnginePage
        tab.url = Config.HOME_PAGE_URL
        tab.pageUrl = Config.HOME_PAGE_URL
        tab.title = AppContext.get().getString(R.string.home_page)
        tab.loading = false
        tab.blockedAds = 0
        tab.blockedPopups = 0
        tab.certificateErrorHost = null
        ensureHomePageLinksLoaded()
        publishState()
    }

    private fun leaveHomeToEngine(tab: BrowserTab): Boolean {
        val host = viewHost ?: return false
        if (!tab.isWebEngineCreated) return false
        val targetUrl = tab.webEngine.url?.takeIf { it.isNotEmpty() && !HomePageUrl.isBuiltInHomeUrl(it) } ?: return false
        if (!ensureEngineAttached(tab, host)) return false
        tab.engineBackFromHome = false
        tab.engineForwardFromHome = false
        tab.url = targetUrl
        tab.pageUrl = targetUrl
        tab.webEngine.onResume()
        publishState()
        saveTab(tab, withFiles = false, defer = !activityStopped)
        return true
    }

    /**
     * @return false if the current tab has no history to go back
     */
    fun goBack(): Boolean {
        val tab = currentTab.value ?: return false
        if (HomePageUrl.isBuiltInHomeUrl(tab.url)) {
            return tab.engineBackFromHome && leaveHomeToEngine(tab)
        }
        if (tab.isWebEngineCreated && tab.webEngine.canGoBack()) {
            tab.webEngine.goBack()
            return true
        }
        if (tab.homeBehindEngine) {
            showHome(tab, backToEngine = false, forwardToEngine = true)
            saveTab(tab, withFiles = false, defer = !activityStopped)
            return true
        }
        return false
    }

    fun goForward() {
        val tab = currentTab.value ?: return
        if (HomePageUrl.isBuiltInHomeUrl(tab.url)) {
            if (tab.engineForwardFromHome) {
                leaveHomeToEngine(tab)
            }
            return
        }
        if (tab.isWebEngineCreated && tab.webEngine.canGoForward()) {
            tab.webEngine.goForward()
        }
    }

    fun reload() {
        val tab = currentTab.value ?: return
        if (HomePageUrl.isBuiltInHomeUrl(tab.url)) {
            modelScope.launch { homePageLinks.load() }
            return
        }
        tab.webEngine.reload()
    }

    fun stopLoading() {
        val tab = currentTab.value ?: return
        if (HomePageUrl.isBuiltInHomeUrl(tab.url)) return
        tab.webEngine.stopLoading()
        //not every engine reports the stopped page as finished
        tab.loading = false
        publishState()
    }

    private fun currentWebEngine(): WebEngine? =
        currentTab.value?.takeIf { it.isWebEngineCreated && !HomePageUrl.isBuiltInHomeUrl(it.url) }?.webEngine

    fun togglePlayback() {
        currentWebEngine()?.togglePlayback()
    }

    fun stopPlayback() {
        currentWebEngine()?.stopPlayback()
    }

    fun rewind() {
        currentWebEngine()?.rewind()
    }

    fun fastForward() {
        currentWebEngine()?.fastForward()
    }

    /**
     * Whether ads are blocked on the tab's current host: its own setting or the global one.
     * Can be called from any thread.
     */
    fun isAdBlockEnabled(tab: BrowserTab): Boolean {
        val host = hostNameOf(tab) ?: return config.adBlockEnabled
        return hostConfigs.adBlockSetting(host) ?: config.adBlockEnabled
    }

    /**
     * Turns ads blocking on or off for the tab's current host and reloads the tab.
     * A host keeps its own setting only while it differs from the global one.
     * @return the write of the setting; null if the tab's url has no host
     */
    fun setSiteAdBlock(tab: BrowserTab, enabled: Boolean): Job? {
        val host = hostNameOf(tab) ?: return null
        val setting = if (enabled == config.adBlockEnabled) null else enabled
        //the in-memory setting changes right away (the scope dispatches immediately on the main thread),
        //the write is not cancelled with the model
        val write = SimpleBrowser.container.appScope.launch { hostConfigs.setAdBlock(host, setting) }
        if (tab.isWebEngineCreated && tab == currentTab.value) {
            tab.webEngine.reload()
        }
        publishState()
        return write
    }

    /**
     * The view pages of the [url]'s host load in: its own setting or the default.
     * Can be called from any thread.
     */
    fun siteViewOf(url: String): SiteView {
        val host = hostNameOf(url) ?: return defaultSiteView
        return hostConfigs.siteViewSetting(host) ?: defaultSiteView
    }

    /** The site view of sites without their own: the setting, or the one of the interface */
    val defaultSiteView: SiteView get() = config.defaultSiteView ?: interfaceSiteView

    /** The setting "allow autoplay" changed: the tabs whose engine exists follow it now */
    fun onAutoplaySettingChanged() {
        val allow = config.allowAutoplayMedia
        for (tab in tabsStates) {
            if (tab.isWebEngineCreated) {
                tab.webEngine.setAllowAutoplayMedia(allow)
            }
        }
    }

    /**
     * Tabs get the new default view or User-Agent (settings of all sites); the current tab loads again if its view
     * changed
     */
    fun onSiteViewSettingsChanged() {
        for (tab in tabsStates) {
            if (applySiteView(tab) && tab == currentTab.value) {
                tab.webEngine.reload()
            }
        }
        publishState()
    }

    /**
     * Sets the site view of the tab's current host and reloads the tab if its view changes.
     * A host keeps its own setting only while it differs from the default one.
     * @return the write of the setting; null if the tab's url has no host
     */
    fun setSiteView(tab: BrowserTab, view: SiteView): Job? {
        val host = hostNameOf(tab) ?: return null
        val setting = if (view == defaultSiteView) null else view
        //the in-memory setting changes right away, the write is not cancelled with the model
        val write = SimpleBrowser.container.appScope.launch { hostConfigs.setSiteView(host, setting) }
        if (applySiteView(tab) && tab == currentTab.value) {
            tab.webEngine.reload()
        }
        publishState()
        return write
    }

    /**
     * Gives the engine of the tab the view of its host and the User-Agent of the user (it takes effect with the
     * next load).
     * @return true if the view changed
     */
    private fun applySiteView(tab: BrowserTab): Boolean {
        if (!tab.isWebEngineCreated) return false
        val siteView = tab.webEngine.siteView ?: return false
        val view = siteViewOf(tab.url)
        val userAgent = config.userAgent
        if (siteView.view == view && siteView.userAgentOverride == userAgent) return false
        siteView.view = view
        siteView.userAgentOverride = userAgent
        return true
    }

    /**
     * Removes the cookies, the stored data, the cache and session-scoped permissions of the tab's site
     * (its settings and history stay) and reloads the tab.
     */
    suspend fun clearSiteData(tab: BrowserTab) {
        val host = hostNameOf(tab) ?: return
        WebEngineFactory.clearSiteData(AppContext.get(), host)
        publishState()
        if (tab == currentTab.value && tab.isWebEngineCreated) {
            tab.webEngine.reload()
        }
    }

    /** Revokes session-scoped permissions (microphone, camera) granted to the tab's site and reloads it */
    fun revokeSitePermissions(tab: BrowserTab) {
        val host = hostNameOf(tab) ?: return
        WebEngineFactory.revokeSitePermissions(host)
        publishState()
        if (tab == currentTab.value && tab.isWebEngineCreated) {
            tab.webEngine.reload()
        }
    }

    /** Re-reads engine state such as session-scoped site permissions before showing site settings */
    fun refreshSitePermissions() {
        publishState()
    }

    fun changeTab(newTab: BrowserTab) {
        val host = viewHost ?: return
        val newTabIsHome = HomePageUrl.isBuiltInHome(newTab.url, config)
        if (currentTab.value == newTab && (newTabIsHome || (newTab.isWebEngineCreated && newTab.webEngine.getView() != null))) return
        withCoalescedPublish {
            val switched = currentTab.value != newTab
            if (switched) {
                pageSuspendedByOverlay = false
                tabsStates.forEach {
                    it.selected = false
                }
                currentTab.value?.apply {
                    //its engine will not report the end of the loading
                    loading = false
                    if (isWebEngineCreated) {
                        webEngine.onDetachFromWindow(completely = false, destroyTab = false)
                    }
                    val alreadyPaused = pausedTab === this && pausedTabUrl == url && savedState != null
                    pausedTab = null
                    pausedTabUrl = null
                    if (!alreadyPaused && isWebEngineCreated && !HomePageUrl.isBuiltInHomeUrl(url)) {
                        onPause()
                    }
                    saveTab(this@apply, withFiles = !alreadyPaused && isWebEngineCreated && !HomePageUrl.isBuiltInHomeUrl(url), defer = !activityStopped)
                }

                newTab.selected = true
                currentTab.value = newTab
            }
            if (newTabIsHome) {
                showHome(newTab, backToEngine = newTab.engineBackFromHome, forwardToEngine = newTab.engineForwardFromHome)
                if (switched) {
                    saveTab(newTab, withFiles = false, defer = !activityStopped)
                }
                return@withCoalescedPublish
            }
            var wv = if (newTab.isWebEngineCreated) newTab.webEngine.getView() else null
            var needReloadUrl = false
            val needsRestore = wv == null
            if (wv == null) {
                wv = host.createTabView(newTab)
                if (wv == null) {
                    return@withCoalescedPublish
                }
            }
            //before the page is restored or loaded; a shown page whose view changed meanwhile loads again
            val siteViewChanged = applySiteView(newTab)
            val asyncStateFile = if (needsRestore && !tabFiles.hasReadyState(newTab)) {
                newTab.wvStateFileName?.takeIf { tabFiles.matchesEnginePrefix(it, newTab.webEngine.stateFilePrefix) }
            } else {
                null
            }
            if (needsRestore && asyncStateFile == null) {
                needReloadUrl = !tabFiles.restoreEngineState(newTab)
                if (!needReloadUrl) newTab.pageUrl = newTab.url
            }
            newTab.webEngine.onAttachToWindow(engineCallback(newTab, host), host.tabsContainer)
            if (asyncStateFile != null) {
                restoreEngineStateAsync(newTab, asyncStateFile)
            } else if (needReloadUrl) {
                newTab.webEngine.loadUrl(HomePageUrl.resolve(newTab.url, config))
            } else if (siteViewChanged && !needsRestore) {
                newTab.webEngine.reload()
            }
            newTab.webEngine.setNetworkAvailable(Utils.isNetworkConnected(AppContext.get()))
            if (switched) {
                //the selection (and a new tab) is kept even if the process is killed without a pause;
                //its files did not change: the engine state was just restored from them
                saveTab(newTab, withFiles = false, defer = !activityStopped)
                //the site settings of a page that is not loaded again
                refreshHostConfigIfUncached(newTab)
            }
        }
    }

    private fun restoreEngineStateAsync(tab: BrowserTab, stateFileName: String) {
        modelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                tabFiles.readEngineState(stateFileName)
            }
            if (currentTab.value !== tab || !tab.isWebEngineCreated || tab.webEngine.getView() == null) return@launch
            val restored = loaded != null && tabFiles.applyEngineState(tab, stateFileName, loaded.first, loaded.second)
            if (restored) {
                tab.pageUrl = tab.url
                publishState()
            } else {
                tab.webEngine.loadUrl(HomePageUrl.resolve(tab.url, config))
            }
        }
    }

    private fun refreshHostConfigIfUncached(tab: BrowserTab) {
        val host = hostNameOf(tab) ?: return
        if (hostConfigs.isCached(host)) return
        modelScope.launch {
            val loadedConfig = hostConfigs.find(host)
            val popup = loadedConfig?.popupBlockLevel ?: HostConfig.DEFAULT_BLOCK_POPUPS_VALUE
            if (currentTab.value === tab && popup != HostConfig.DEFAULT_BLOCK_POPUPS_VALUE) {
                publishState()
            }
        }
    }

    /**
     * Null for urls without a host (about:home and the like) and for the built-in home page, which is
     * not a site; asked for every request, so it does not log
     */
    private fun hostNameOf(tab: BrowserTab): String? = hostNameOf(tab.url)

    private fun hostNameOf(url: String): String? =
        if (url.startsWith(Config.HOME_PAGE_URL)) null else url.toUri().host?.takeIf { it.isNotEmpty() }

    /**
     * The config of the tab's current host as it is known now, without the database: it is loaded
     * when a page starts loading ([loadHostConfig]), until then it is null (the defaults apply).
     */
    fun findHostConfig(tab: BrowserTab): HostConfig? {
        val currentHostName = hostNameOf(tab) ?: return null
        return hostConfigs.cached(currentHostName)
    }

    suspend fun loadHostConfig(tab: BrowserTab): HostConfig? {
        val currentHostName = hostNameOf(tab) ?: return null
        return hostConfigs.find(currentHostName)
    }

    suspend fun changePopupBlockingLevel(newLevel: Int, tab: BrowserTab) {
        val currentHostName = hostNameOf(tab) ?: return
        hostConfigs.setPopupBlockLevel(currentHostName, newLevel)
        publishState()
    }

    private fun engineCallback(tab: BrowserTab, host: TabViewHost): WebEngineCallbacks {
        val policies = TabPolicies(tab, this)
        val uiHost = host.uiHost(tab)
        val tabUiHost = object : EngineUiHost by uiHost {
            override fun onDownloadRequested(request: DownloadRequest) {
                onDownloadOfTab(tab)
                uiHost.onDownloadRequested(request)
            }
        }
        return WebEngineCallbacks(TabEvents(tab, policies), policies, tabUiHost)
    }

    /**
     * A navigation that became a download leaves the page as it was: the tab gets back the url of the page it
     * shows, or about:blank if it showed none yet (a tab opened for a download link). Else it would keep the
     * link and download it again whenever it is restored or reloaded.
     */
    private fun onDownloadOfTab(tab: BrowserTab) {
        if (tab.url == tab.pageUrl) return
        tab.url = tab.pageUrl ?: BLANK_URL
        if (tab == currentTab.value) publishState()
        saveTab(tab, withFiles = false)
    }

    private fun sendUiEvent(event: BrowserUiEvent) {
        uiEventsChannel.trySend(event)
    }

    private var blockedAdsPublishScheduled = false
    private var blockedAdsDirty = false
    private val flushBlockedAdsRunnable = Runnable { flushBlockedAds() }

    private fun scheduleBlockedAdsPublish(tab: BrowserTab) {
        if (blockedAdsPublishScheduled) {
            blockedAdsDirty = true
            return
        }
        // Leading update without IPC, then coalesce bursts over BLOCKED_ADS_PUBLISH_DELAY_MS
        updateBlockedAdsCount(tab)
        blockedAdsPublishScheduled = true
        blockedAdsDirty = false
        mainHandler.postDelayed(flushBlockedAdsRunnable, BLOCKED_ADS_PUBLISH_DELAY_MS)
    }

    private fun flushBlockedAds() {
        blockedAdsPublishScheduled = false
        if (blockedAdsDirty) {
            blockedAdsDirty = false
            val tab = currentTab.value ?: return
            updateBlockedAdsCount(tab)
        }
    }

    private fun updateBlockedAdsCount(tab: BrowserTab) {
        val current = _currentTabState.value
        if (current.tabIdentity == System.identityHashCode(tab) && current.blockedAds != tab.blockedAds) {
            _currentTabState.value = current.copy(blockedAds = tab.blockedAds)
        }
    }

    /**
     * Updates [currentTabState] from the current tab. Can be called from any thread.
     */
    private fun publishState() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { publishState() }
            return
        }
        if (suppressPublishDepth > 0) {
            publishPending = true
            return
        }
        if (blockedAdsPublishScheduled) {
            mainHandler.removeCallbacks(flushBlockedAdsRunnable)
            blockedAdsPublishScheduled = false
            blockedAdsDirty = false
        }
        val tab = currentTab.value
        if (tab == null) {
            _currentTabState.value = CurrentTabState()
            return
        }
        val url = tab.url
        val isHome = HomePageUrl.isBuiltInHomeUrl(url)
        val hasEngine = tab.isWebEngineCreated
        val uri = if (isHome) null else url.toUri()
        val host = if (isHome || url.startsWith(Config.HOME_PAGE_URL)) null else uri?.host?.takeIf { it.isNotEmpty() }
        val adBlockEnabled = host?.let { hostConfigs.adBlockSetting(it) } ?: config.adBlockEnabled
        val popupBlockLevel = host?.let { hostConfigs.cached(it)?.popupBlockLevel }
            ?: HostConfig.DEFAULT_BLOCK_POPUPS_VALUE
        val siteViewSetting = host?.let { hostConfigs.siteViewSetting(it) }
        val connection = if (host == null || uri == null) {
            SiteConnection.NONE
        } else {
            when {
                host == tab.certificateErrorHost -> SiteConnection.CERTIFICATE_ERROR
                uri.scheme.equals("https", ignoreCase = true) -> SiteConnection.SECURE
                uri.scheme.equals("http", ignoreCase = true) -> SiteConnection.HTTP
                else -> SiteConnection.NONE
            }
        }
        val sitePermissions = if (isHome || host == null) emptySet() else WebEngineFactory.sitePermissionsOf(host)
        _currentTabState.value = CurrentTabState(
            tabIdentity = System.identityHashCode(tab),
            hasTab = true,
            url = url,
            host = host ?: "",
            title = tab.title,
            loading = if (isHome) false else tab.loading,
            canGoBack = if (isHome) tab.engineBackFromHome else (hasEngine && tab.webEngine.canGoBack()) || tab.homeBehindEngine,
            canGoForward = if (isHome) tab.engineForwardFromHome else hasEngine && tab.webEngine.canGoForward(),
            adBlockEnabled = adBlockEnabled,
            blockedAds = tab.blockedAds,
            blockedPopups = tab.blockedPopups,
            popupBlockLevel = popupBlockLevel,
            connection = connection,
            siteViewAvailable = !isHome && hasEngine && tab.webEngine.siteView != null,
            siteView = siteViewSetting ?: defaultSiteView,
            siteViewIsDefault = siteViewSetting == null,
            siteDataClearable = WebEngineFactory.supportsSiteDataClearing(),
            sitePermissions = sitePermissions,
            isHomePage = isHome
        )
    }

    private fun needsLocalNetworkPermission(url: String): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            Utils.isLocalNetworkUrl(url) &&
            ContextCompat.checkSelfPermission(AppContext.get(), Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                PackageManager.PERMISSION_GRANTED

    /**
     * What the engine of the [tab] reports. The engine calls it only while the tab is the current one.
     */
    private inner class TabEvents(val tab: BrowserTab, val policies: TabPolicies) : TabEngineEvents {
        /** The page is being loaded again in the view of its host */
        private var siteViewCorrected = false

        override fun onOpenInNewTabRequested(url: String, navigateImmediately: Boolean): WebEngine? {
            val newTab = openInNewTabAfterCurrent(url, navigateImmediately) ?: return null
            sendUiEvent(BrowserUiEvent.TabOpenedByPage)
            return newTab.webEngine
        }

        override fun onProgressChanged(newProgress: Int) {
            sendUiEvent(BrowserUiEvent.Progress(newProgress))
            //also catches up with a page that was loading when the tab was shown
            val loading = newProgress < 100
            if (tab.loading != loading) {
                tab.loading = loading
                publishState()
            }
        }

        override fun onReceivedTitle(title: String) {
            if (tab.title == title) return
            tab.title = title
            sendUiEvent(BrowserUiEvent.TabUpdated(tab))
            if (!config.incognitoMode) {
                //the address of the page now: tab.url is not changed by redirects and history.pushState
                historyLogger.onTitleUpdated(tab.webEngine.url ?: tab.url, title)
            }
            publishState()
        }

        override fun onReceivedIcon(icon: Bitmap) {
            val url = tab.url
            val host = hostNameOf(url)
            modelScope.launch {
                val before = host?.let { FaviconsPool.cachedBitmap(it) }
                var shownBitmap: Bitmap? = null
                //shown at once, then again only if the page gave a different/bigger icon
                FaviconsPool.onEngineIcon(url, icon) {
                    shownBitmap = host?.let { FaviconsPool.cachedBitmap(it) }
                    sendUiEvent(BrowserUiEvent.TabUpdated(tab))
                }
                val after = host?.let { FaviconsPool.cachedBitmap(it) }
                if (after != null && after !== shownBitmap && after !== before) {
                    sendUiEvent(BrowserUiEvent.TabUpdated(tab))
                }
            }
        }

        override fun shouldOverrideUrlLoading(url: String, hasGesture: Boolean, isMainFrame: Boolean): Boolean {
            if (HomePageUrl.isBuiltInHome(url, config)) {
                val fromLiveWebPage = tab.isWebEngineCreated && !HomePageUrl.isBuiltInHomeUrl(tab.url)
                showHome(tab, backToEngine = fromLiveWebPage, forwardToEngine = false)
                saveTab(tab, withFiles = false, defer = !activityStopped)
                return true
            }
            when (UrlRouter.route(url, ::needsLocalNetworkPermission)) {
                UrlRouter.UrlRoute.BLOCK -> return true
                UrlRouter.UrlRoute.LOAD -> return false
                UrlRouter.UrlRoute.REQUEST_LOCAL_NETWORK_PERMISSION -> {
                    sendUiEvent(BrowserUiEvent.LocalNetworkPermissionNeeded)
                    return true
                }
                UrlRouter.UrlRoute.OPEN_INTENT_URI -> {
                    if (!hasGesture) return true
                    val intent = TabUiHost.parseSafeExternalIntent(url, AppContext.get()) ?: return true
                    if (intent.resolveActivity(AppContext.get().packageManager) != null) {
                        sendUiEvent(BrowserUiEvent.AskToOpenInExternalApp(url, intent))
                    } else {
                        sendUiEvent(BrowserUiEvent.NoAppToOpenUrl)
                    }
                    return true
                }
                UrlRouter.UrlRoute.OPEN_IN_EXTERNAL_APP -> {}
            }

            //try to handle intent for non-network urls by external apps
            try {
                val intent = Intent(Intent.ACTION_VIEW, url.toUri())
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                if (intent.resolveActivity(AppContext.get().packageManager) != null) {
                    sendUiEvent(BrowserUiEvent.AskToOpenInExternalApp(url, intent))
                } else {
                    Log.d(TAG, "shouldOverrideUrlLoading: no activity to handle intent")
                    sendUiEvent(BrowserUiEvent.NoAppToOpenUrl)
                }
            } catch (e: Exception) {
                Log.e(TAG, "shouldOverrideUrlLoading: ", e)
            }
            return true
        }

        private fun updateUrl(url: String?) {
            val engineUrl = tab.webEngine.url
            if (engineUrl != null) {
                tab.url = engineUrl
            } else if (url != null) {
                tab.url = url
            }
            tab.pageUrl = tab.url
        }

        override fun onPageStarted(url: String?) {
            if (url != null && HomePageUrl.isBuiltInHome(url, config)) {
                showHome(tab, backToEngine = tab.engineBackFromHome, forwardToEngine = tab.engineForwardFromHome)
                saveTab(tab, withFiles = false, defer = !activityStopped)
                return
            }
            updateUrl(url)
            //a certificate error stays with its host (pages without a host, like the warning, keep it too)
            val host = hostNameOf(tab)
            if (host != null && host != tab.certificateErrorHost) tab.certificateErrorHost = null
            tab.blockedAds = 0
            tab.blockedPopups = 0
            tab.loading = true
            //a page that came in the view of another host (going back, a redirect) loads again in its own,
            //once: hosts redirecting to each other by the view must not reload forever
            if (!siteViewCorrected && applySiteView(tab)) {
                siteViewCorrected = true
                tab.webEngine.reload()
            } else {
                siteViewCorrected = false
            }
            publishState()
            if (!config.incognitoMode) ensureHistoryLoaded()
            //for the popup blocking of this page
            refreshHostConfigIfUncached(tab)
        }

        override fun onPageFinished(url: String?) {
            tab.loading = false
            if (currentTab.value == null) {
                return
            }
            updateUrl(url)
            publishState()

            //keep only the thumbnail of this tab in memory; skip synchronous software readback while video is playing,
            //the activity is not resumed, or an opaque overlay covers the page
            tabsStates.onEach { if (it != tab) it.thumbnail = null }
            val playingVideo = tab.webEngine.mediaPlayback?.mediaState?.value?.playing == true
            if (!playingVideo && activityResumed && !pageSuspendedByOverlay) {
                modelScope.launch {
                    if (!activityResumed || pageSuspendedByOverlay || currentTab.value !== tab) return@launch
                    val newThumbnail = tab.webEngine.renderThumbnail(tab.thumbnail)
                    if (newThumbnail != null) {
                        tab.updateThumbnail(newThumbnail)
                        sendUiEvent(BrowserUiEvent.ThumbnailUpdated(tab))
                    }
                }
            }
        }

        override fun onPageCertificateError(url: String?) {
            tab.certificateErrorHost = url?.toUri()?.host?.takeIf { it.isNotEmpty() } ?: hostNameOf(tab)
            publishState()
        }

        override fun onEngineViewLost() {
            //only the current tab gets the callbacks; the others get a new view when they are shown
            val host = viewHost ?: return
            if (currentTab.value != tab) return
            tab.loading = false
            if (host.createTabView(tab) == null) return
            applySiteView(tab)
            tab.webEngine.onAttachToWindow(engineCallback(tab, host), host.tabsContainer)
            if (pageSuspendedByOverlay) {
                tab.webEngine.onPause()
            }
            tab.webEngine.setNetworkAvailable(Utils.isNetworkConnected(AppContext.get()))
            publishState()
        }

        override fun onBlockedAd(uri: String) {
            //the engine may still report requests blocked before the setting changed
            if (!policies.isAdBlockingEnabled()) return
            tab.blockedAds++
            scheduleBlockedAdsPublish(tab)
        }

        override fun onBlockedAds(count: Int) {
            if (count <= 0 || !policies.isAdBlockingEnabled()) return
            tab.blockedAds += count
            scheduleBlockedAdsPublish(tab)
        }

        override fun onBlockedDialog(newTab: Boolean) {
            tab.blockedPopups++
            publishState()
            sendUiEvent(BrowserUiEvent.PopupBlocked(newTab))
        }

        override fun onCreateWindow(dialog: Boolean, userGesture: Boolean): View? {
            if (policies.shouldBlockNewWindow(dialog, userGesture)) {
                onBlockedDialog(!dialog)
                return null
            }
            return openWindowTab()
        }

        override fun closeWindow(internalRepresentation: Any) {
            val tabToClose = findTabBySession(internalRepresentation) ?: return
            closeTab(tabToClose)
            sendUiEvent(BrowserUiEvent.TabClosedByPage)
        }

        override fun onVisited(url: String) {
            if (!config.incognitoMode) {
                ensureHistoryLoaded()
                //the title of the tab may still be the one of the previous page
                historyLogger.logVisited(url) {
                    //asked later: the tab may be closed by then (its engine released)
                    if (tab.isWebEngineCreated && !tab.loading && tab.webEngine.url == url) tab.title else null
                }
            }
        }
    }
}
