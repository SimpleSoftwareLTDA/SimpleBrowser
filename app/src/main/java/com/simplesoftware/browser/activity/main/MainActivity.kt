package com.simplesoftware.browser.activity.main

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.simplesoftware.browser.BuildConfig
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.channels.HomeChannels
import com.simplesoftware.browser.activity.IncognitoModeMainActivity
import com.simplesoftware.browser.browser.BrowserCommands
import com.simplesoftware.browser.browser.BrowserController
import com.simplesoftware.browser.browser.BrowserUiEvent
import com.simplesoftware.browser.browser.DownloadItem
import com.simplesoftware.browser.browser.DownloadsModel
import com.simplesoftware.browser.browser.HomePageUrl
import com.simplesoftware.browser.browser.UrlInputResolver
import com.simplesoftware.browser.model.HostConfig
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.singleton.shortcuts.ShortcutMgr
import com.simplesoftware.browser.sync.SyncLink
import com.simplesoftware.browser.utils.BackNavigationEventsAdapter
import com.simplesoftware.browser.utils.Utils
import com.simplesoftware.browser.utils.VoiceSearchHelper
import com.simplesoftware.browser.utils.traceSection
import com.simplesoftware.browser.utils.launchForResult
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.utils.sameDay
import com.simplesoftware.browser.webengine.DownloadRequest
import com.simplesoftware.browser.webengine.MediaCommand
import com.simplesoftware.browser.webengine.SitePermission
import com.simplesoftware.browser.webengine.SiteView
import com.simplesoftware.browser.webengine.WebEngineFactory
import com.simplesoftware.browser.webengine.EngineUiHost
import com.simplesoftware.browser.widgets.cursor.CursorDrawerDelegate
import com.simplesoftware.browser.stats.UsageEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Calendar

/**
 * The browser screen. It owns what does not depend on the look of the screen (the browser core,
 * intents, navigation, incognito, downloads, keys and Back) and leaves the look to a [BrowserShell].
 */
open class MainActivity : AppCompatActivity(), BrowserShell.Host {
    companion object {
        private val TAG = MainActivity::class.java.simpleName
        /** Open the downloads (the notification of the download service) */
        const val KEY_SHOW_DOWNLOADS = "show_downloads"
        /** With [KEY_SHOW_DOWNLOADS]: the download to focus */
        const val KEY_DOWNLOAD_ID = "download_id"
        /** A tile of the tabs channel of the TV home screen: the tab to show (its url is the data) */
        private const val EXTRA_TAB_ID = "channel_tab_id"
        /**
         * A tile of the bookmarks channel: a tab that shows the url already (engines may add a slash at its end)
         * is shown instead of a new one
         */
        private const val EXTRA_REUSE_TAB = "channel_reuse_tab"
        internal const val EXTRA_OPEN_IN_SAME_TAB = "com.simplesoftware.browser.EXTRA_OPEN_IN_SAME_TAB"
        private const val EXTRA_INTERNAL_INTENT_TOKEN = "com.simplesoftware.browser.EXTRA_INTERNAL_INTENT_TOKEN"
        private val INTERNAL_SAME_TAB_TOKEN: String by lazy {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            bytes.joinToString("") { "%02x".format(it) }
        }

        /** Marks an internal intent as allowed to replace the currently open tab */
        internal fun markOpenInSameTab(intent: Intent): Intent = intent
            .putExtra(EXTRA_OPEN_IN_SAME_TAB, true)
            .putExtra(EXTRA_INTERNAL_INTENT_TOKEN, INTERNAL_SAME_TAB_TOKEN)

        private fun isTrustedSameTabIntent(intent: Intent): Boolean {
            if (!intent.getBooleanExtra(EXTRA_OPEN_IN_SAME_TAB, false)) return false
            val provided = intent.getStringExtra(EXTRA_INTERNAL_INTENT_TOKEN) ?: return false
            return MessageDigest.isEqual(
                INTERNAL_SAME_TAB_TOKEN.toByteArray(Charsets.US_ASCII),
                provided.toByteArray(Charsets.US_ASCII),
            )
        }

        fun showDownloadsIntent(context: Context, focusId: Long? = null): Intent =
            Intent(context, MainActivity::class.java).putExtra(KEY_SHOW_DOWNLOADS, true).apply {
                if (focusId != null) putExtra(KEY_DOWNLOAD_ID, focusId)
            }

        fun channelBookmarkIntent(context: Context, url: String): Intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(url), context, MainActivity::class.java).putExtra(EXTRA_REUSE_TAB, true)

        fun channelTabIntent(context: Context, tabId: Long, url: String): Intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(url), context, MainActivity::class.java).putExtra(EXTRA_TAB_ID, tabId)

        /**
         * Whether an intent may open the [url]. Any app can send an intent, past the filters of the manifest too: a
         * `javascript:` address would run in the page that is open, as the site of that page. The text is parsed
         * again, as the engine will read it: another app can send a [Uri] of any kind.
         */
        internal fun isWebUrl(url: String): Boolean {
            val scheme = Uri.parse(url).scheme
            return scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)
        }

        /**
         * The intent that starts the browser activity of the other mode (incognito or not) in this process.
         * [source] (an intent that came to the activity of the wrong mode: a link to open, a sync link) goes
         * there whole, so it is handled as if it had come there.
         */
        internal fun switchModeIntent(context: Context, incognitoMode: Boolean, source: Intent?): Intent {
            val activityClass = if (incognitoMode) IncognitoModeMainActivity::class.java
            else MainActivity::class.java
            val intent = Intent(context, activityClass)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (source != null) {
                intent.action = source.action
                //setData and setType clear each other
                intent.setDataAndType(source.data, source.type)
                source.extras?.let { intent.putExtras(it) }
            }
            return intent
        }
    }

    private lateinit var uiMode: UiMode
    private lateinit var shell: BrowserShell
    override lateinit var controller: BrowserController
    override lateinit var settingsModel: SettingsModel
    private var autoUpdateModel: AutoUpdateModel? = null
    private lateinit var uiHandler: Handler
    private var webEngineInitialized = false
    private var webEngineInitJob: Job? = null
    private var pausedControllerForSwitch = false
    private val connectivityManager by lazy {
        applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    private var networkCallbackRegistered = false
    private var isFullscreen: Boolean = false
        set(value) {
            field = value
            fullscreenBackCallback.isEnabled = value
        }
    protected val config = AppContext.provideConfig()
    private val voiceSearchHelper = VoiceSearchHelper(this) { icon, message -> shell.showMessage(icon, message) }
    private val downloadLauncher = DownloadLauncher(this,
        onFolderUnavailable = { shell.showMessage(R.drawable.ic_warning, getString(R.string.download_folder_unavailable)) }
    ) { shell.onDownloadStarted(it) }
    var openUrlInExternalAppDialog: AlertDialog? = null
    private var usageNoticeDialog: AlertDialog? = null
    private var tabsLoaded = false
    /** Url to open that arrived before the tabs were loaded */
    private var pendingIntent: Intent? = null
    /** Another activity is taking the screen for the other mode */
    private var switchingMode = false

    override val activity: AppCompatActivity get() = this

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        SimpleBrowser.ensureBrowserStarted()

        val incognitoMode = config.incognitoMode
        Log.d(TAG, "onCreate incognitoMode: $incognitoMode")
        if (incognitoMode xor (this is IncognitoModeMainActivity)) {
            switchMode(incognitoMode, intent)
            return
        }
        AppSettingsStore.rememberStartupValues(config)
        settingsModel = ActiveModelsRepository.get(SettingsModel::class, this)
        controller = ActiveModelsRepository.get(BrowserController::class, this)
        if (BuildConfig.BUILT_IN_AUTO_UPDATE) {
            autoUpdateModel = ActiveModelsRepository.get(AutoUpdateModel::class, this)
        }
        uiHandler = Handler(Looper.getMainLooper())
        uiMode = UiModeSelector.select(this, config.interfaceMode)
        shell = when (uiMode) {
            UiMode.TV -> TvShell(this)
            UiMode.PHONE -> PhoneShell(this)
        }
        requestedOrientation = shell.screenOrientation
        setContentView(shell.root)
        controller.viewHost = tabViewHost
        controller.interfaceSiteView = SiteView.MOBILE

        config.theme.subscribe(this.lifecycle, false) {
            when (it) {
                Config.Theme.BLACK -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                Config.Theme.WHITE -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
                else -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
            if (webEngineInitialized) {
                WebEngineFactory.onThemeSettingUpdated(it)
            }
        }

        settingsModel.keepScreenOn.subscribe(this.lifecycle) {
            if (it) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    controller.currentTabState.collect { shell.render(it) }
                }
                launch {
                    ActiveModelsRepository.get(DownloadsModel::class, this@MainActivity).inProgress
                        .collect { downloadLauncher.onDownloadsInProgress(it) }
                }
                launch {
                    controller.uiEvents.collect { onBrowserUiEvent(it) }
                }
            }
        }

        onBackPressedDispatcher.addCallback(onBackPressedCallback)
        shell.registerBackCallbacks(screenBackDispatcher, fullscreenBackCallback, voiceSearchHelper.backCallback)

        loadState()
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onNetworkStateChanged()
        override fun onLost(network: Network) = onNetworkStateChanged()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            onNetworkStateChanged()

        //called on a ConnectivityManager thread, often with no actual changes
        private fun onNetworkStateChanged() {
            val connected = Utils.isNetworkConnected(applicationContext)
            if (connected == networkConnected) return
            networkConnected = connected
            uiHandler.post { controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.setNetworkAvailable(connected) }
        }
    }

    @Volatile
    private var networkConnected: Boolean? = null

    private fun updateNetworkAvailability() {
        val connected = Utils.isNetworkConnected(applicationContext)
        if (connected == networkConnected) return
        networkConnected = connected
        controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.setNetworkAvailable(connected)
    }

    override fun closeWindow() {
        Log.d(TAG, "closeWindow")
        lifecycleScope.launch {
            if (config.incognitoMode) {
                toggleIncognitoMode(false).join()
            }
            finish()
        }
    }

    override val downloadCommands = object : DownloadsNavigator.Commands {
        /** Repeated and resumed downloads get the cookies and the user agent of the current tab */
        private val engine get() = controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine

        override fun pause(id: Long) = downloadLauncher.pause(id)

        override fun resume(item: DownloadItem) = downloadLauncher.resume(item, engine?.getCookies(item.url))

        override fun cancel(id: Long) = downloadLauncher.cancel(id)

        override fun downloadAgain(item: DownloadItem) {
            val engine = engine
            downloadLauncher.downloadAgain(item, engine?.userAgentString, engine?.getCookies(item.url))
        }

        override suspend fun remove(ids: List<Long>) = SimpleBrowser.container.data.downloads.delete(ids)

        override fun onScreenShown(shown: Boolean) = downloadLauncher.onScreenShown(shown)
    }

    /** Opens the settings of the shell at the [category] (the update dialog opens About) */
    fun showSettings(category: SettingsNavigator.Category? = null) = runWithWebEngine {
        shell.showSettings(category)
    }

    override fun toggleSiteAdBlock() {
        val tab = controller.currentTab.value ?: return
        controller.setSiteAdBlock(tab, !controller.currentTabState.value.adBlockEnabled)
    }

    override fun choosePopupBlockLevel() {
        lifecycleScope.launch {
            val tab = controller.currentTab.value ?: return@launch
            val currentHostConfig = controller.loadHostConfig(tab)
            val currentBlockPopupsLevelValue = currentHostConfig?.popupBlockLevel ?: HostConfig.DEFAULT_BLOCK_POPUPS_VALUE
            val hostName = currentHostConfig?.hostName ?: controller.currentTabState.value.host
            AlertDialog.Builder(this@MainActivity)
                .setTitle(getString(R.string.block_popups_s, hostName))
                .setSingleChoiceItems(R.array.popup_blocking_level, currentBlockPopupsLevelValue) { dialog, itemId ->
                    lifecycleScope.launch {
                        controller.changePopupBlockingLevel(itemId, tab)
                        dialog.dismiss()
                    }
                }
                .show()
        }
    }

    override fun chooseSiteView() {
        val tab = controller.currentTab.value ?: return
        val state = controller.currentTabState.value
        if (state.host.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.site_view_s, state.host))
            .setSingleChoiceItems(R.array.site_views, siteViewPosition(state.siteView)) { dialog, position ->
                controller.setSiteView(tab, SITE_VIEWS[position])
                dialog.dismiss()
            }
            .show()
    }

    override fun clearSiteData() {
        val tab = controller.currentTab.value ?: return
        val host = controller.currentTabState.value.host
        if (host.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.clear_site_data_title, host))
            .setMessage(R.string.clear_site_data_message)
            .setPositiveButton(R.string.clear) { _, _ ->
                lifecycleScope.launch {
                    try {
                        controller.clearSiteData(tab)
                    } catch (e: Exception) {
                        Log.e(TAG, "clearSiteData", e)
                        Utils.showToast(this@MainActivity, R.string.clear_site_data_failed)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun revokeSitePermissions() {
        val tab = controller.currentTab.value ?: return
        val state = controller.currentTabState.value
        if (state.host.isEmpty() || state.sitePermissions.isEmpty()) return
        val labels = buildList {
            if (SitePermission.MICROPHONE in state.sitePermissions) add(getString(R.string.microphone))
            if (SitePermission.CAMERA in state.sitePermissions) add(getString(R.string.camera))
            if (SitePermission.LOCATION in state.sitePermissions) add(getString(R.string.location))
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.site_permissions_reset_title, state.host))
            .setMessage(getString(R.string.site_permissions_reset_message, labels.joinToString(", ")))
            .setPositiveButton(R.string.reset) { _, _ ->
                controller.revokeSitePermissions(tab)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun startVoiceSearch(onResult: (String) -> Unit) = voiceSearchHelper.recognize(onText = onResult)

    override fun startVoiceDictation(onResult: (String) -> Unit) = voiceSearchHelper.dictate(onResult)

    override fun download(request: DownloadRequest) = downloadLauncher.download(request)

    override suspend fun receiveDownload(request: DownloadRequest) = downloadLauncher.receive(request)

    override fun copyToClipboard(url: String) = TabUiHost.copyToClipboard(this, url)

    override val commands: BrowserCommands = object : BrowserCommands {
        override fun goBack() {
            if (controller.goBack()) {
                return
            }
            shell.onNoBackHistory()
        }

        override fun goForward() = controller.goForward()

        override fun goHome() = navigate(settingsModel.homePage)

        override fun reload() = controller.reload()

        override fun startVoiceSearch() = initiateVoiceSearch()

        override fun togglePlayback() {
            if (!shell.onMediaCommand(MediaCommand.TOGGLE)) controller.togglePlayback()
        }

        override fun stopPlayback() {
            if (!shell.onMediaCommand(MediaCommand.STOP)) controller.stopPlayback()
        }

        override fun rewind() {
            if (!shell.onMediaCommand(MediaCommand.REWIND)) controller.rewind()
        }

        override fun fastForward() {
            if (!shell.onMediaCommand(MediaCommand.FAST_FORWARD)) controller.fastForward()
        }
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
        //a long press of B held while the activity closes must not go back in it later
        backNavigationEventsAdapter.consumeCurrentPress()
        if (::uiHandler.isInitialized) {
            uiHandler.removeCallbacksAndMessages(null)
        }
        openUrlInExternalAppDialog?.dismiss()
        openUrlInExternalAppDialog = null
        usageNoticeDialog?.dismiss()
        usageNoticeDialog = null
        //properties stay uninitialized when this activity only forwarded to the other mode
        if (::controller.isInitialized) {
            controller.onDetachActivity(tabViewHost)
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::controller.isInitialized) return
        if (intent.getBooleanExtra(KEY_SHOW_DOWNLOADS, false)) {
            shell.showAllDownloads(intent.getLongExtra(KEY_DOWNLOAD_ID, 0L).takeIf { it > 0L })
        }
        if (intent.data != null) {
            if (tabsLoaded) {
                val url = intent.data.toString()
                if (SyncLink.isSyncUrl(url) || webEngineInitialized) {
                    handleIntent(intent)
                } else {
                    runWithWebEngine { handleIntent(intent) }
                }
            } else {
                //the web engine is not initialized and the saved tabs are not loaded yet
                pendingIntent = intent
            }
        }
    }

    protected open fun onModeReady() {}

    private fun needsWebEngineForStartup(intent: Intent): Boolean {
        val data = intent.data
        if (data != null && !SyncLink.isSyncUrl(data.toString())) return true
        val startTab = controller.tabsStates.firstOrNull { it.selected } ?: controller.tabsStates.firstOrNull()
        val url = startTab?.url ?: settingsModel.homePage
        return !HomePageUrl.isBuiltInHome(url, config)
    }

    internal suspend fun ensureWebEngineInitialized() {
        if (webEngineInitialized) return
        val existing = webEngineInitJob
        if (existing != null && !existing.isCancelled) {
            existing.join()
            return
        }
        val job = lifecycleScope.launch(Dispatchers.Main) {
            try {
                WebEngineFactory.awaitEngineReady()
                WebEngineFactory.warmUp(this@MainActivity)
                WebEngineFactory.initialize(this@MainActivity, shell.tabsContainer)
                webEngineInitialized = true
            } finally {
                if (!webEngineInitialized) webEngineInitJob = null
            }
        }
        webEngineInitJob = job
        job.join()
    }

    internal fun runWithWebEngine(action: () -> Unit) {
        if (webEngineInitialized) {
            action()
        } else {
            lifecycleScope.launch(Dispatchers.Main) {
                ensureWebEngineInitialized()
                if (isActive && !isFinishing && !isDestroyed) action()
            }
        }
    }

    private fun loadState() = lifecycleScope.launch(Dispatchers.Main) {
        Log.d(TAG, "loadState")
        WebEngineFactory.awaitEngineReady()
        if (config.incognitoMode && !WebEngineFactory.supportsIncognito()) {
            //this WebView can not keep incognito data apart in the one process of the app
            dropUnsupportedIncognito()
            switchMode(false, intent)
            return@launch
        }
        onModeReady()
        shell.showBusy(true)
        val stateJob = controller.loadState()
        val intentNeedsEngine = intent.data != null && !SyncLink.isSyncUrl(intent.data.toString())
        if (intentNeedsEngine) {
            ensureWebEngineInitialized()
            stateJob.join()
        } else {
            stateJob.join()
            if (isActive && needsWebEngineForStartup(intent)) {
                ensureWebEngineInitialized()
            }
        }

        if (!isActive) {
            return@launch
        }

        shell.showBusy(false)

        if (intent.data == null) {
            controller.selectStartTab()
        } else {
            handleIntent(intent)
        }
        tabsLoaded = true
        pendingIntent?.let {
            pendingIntent = null
            val pendingUrl = it.data?.toString()
            if (pendingUrl != null && !SyncLink.isSyncUrl(pendingUrl) && !webEngineInitialized) {
                ensureWebEngineInitialized()
            }
            handleIntent(it)
        }

        shell.onTabsLoaded()
        if (intent.getBooleanExtra(KEY_SHOW_DOWNLOADS, false)) {
            shell.showAllDownloads(intent.getLongExtra(KEY_DOWNLOAD_ID, 0L).takeIf { it > 0L })
        } else if (SimpleBrowser.consumeUpdatedFromVersionCode() != null) {
            shell.showMessage(R.drawable.ic_info, getString(R.string.updated_to_version_toast, BuildConfig.VERSION_NAME))
        }
        val usageStats = SimpleBrowser.container.usageStats
        if (!config.incognitoMode && usageStats.noticeNeeded) {
            //an update is looked for the next time: one dialog at the first start is enough
            usageNoticeDialog = showUsageNoticeDialog(this@MainActivity, usageStats)
            return@launch
        }
        autoUpdateModel?.let { updateModel ->
            if (updateModel.needAutoCheckUpdates &&
                updateModel.updateChecker.versionCheckResult == null &&
                !updateModel.lastUpdateNotificationTime.sameDay(Calendar.getInstance())) {
                updateModel.checkUpdate(false) {
                    if (updateModel.updateChecker.hasUpdate()) {
                        updateModel.showUpdateDialogIfNeeded(this@MainActivity)
                    }
                }
            }
        }
    }

    private fun handleIntent(intent: Intent): Unit = traceSection("MainActivity.handleIntent") {
        if (BuildConfig.DEBUG) Log.d(TAG, "handleIntent: " + intent.data?.buildUpon()?.fragment(null)?.build())
        val url = intent.data.toString()
        if (SyncLink.isSyncUrl(url) && shell.handleSyncLink(SyncLink.parse(url))) {
            if (controller.currentTab.value == null) controller.selectStartTab()
            return@traceSection
        }
        //a tile of a home screen channel: the tab that is there already
        val tabId = intent.getLongExtra(EXTRA_TAB_ID, 0L)
        val reuseUrl = if (intent.getBooleanExtra(EXTRA_REUSE_TAB, false)) url else null
        controller.tabsStates.firstOrNull {
            (tabId != 0L && it.id == tabId) || (reuseUrl != null && it.url.trimEnd('/') == reuseUrl.trimEnd('/'))
        }?.let {
            controller.changeTab(it)
            shell.showPage()
            return@traceSection
        }
        if (!isWebUrl(url)) {
            Log.w(TAG, "handleIntent: not a web address")
            if (controller.currentTab.value == null) controller.selectStartTab()
            return@traceSection
        }
        if (isTrustedSameTabIntent(intent) && controller.tabsStates.isNotEmpty()) {
            if (controller.currentTab.value == null) {
                controller.changeTab(controller.tabsStates[0])
            }
            navigate(url)
            return@traceSection
        }

        openInNewTab(url, controller.tabsStates.size)
    }

    override fun openInNewTab(url: String, index: Int): BrowserTab? {
        if (!HomePageUrl.isBuiltInHome(url, config) && !webEngineInitialized) {
            runWithWebEngine {
                val tab = controller.openInNewTab(url, index, navigateImmediately = true) ?: return@runWithWebEngine
                shell.showPage()
            }
            return null
        }
        val tab = controller.openInNewTab(url, index, navigateImmediately = true) ?: return null
        shell.showPage()
        return tab
    }

    private val tabViewHost = object : BrowserController.TabViewHost {
        override val tabsContainer: ViewGroup
            get() = shell.tabsContainer

        override fun createTabView(tab: BrowserTab): View? = createWebView(tab)

        override fun uiHost(tab: BrowserTab): EngineUiHost = TabUiHost(this@MainActivity, tab, controller,
            downloadLauncher, tabUiScreen)
    }

    private val tabUiScreen = object : TabUiHost.Screen {
        override val tabsContainer: ViewGroup
            get() = shell.tabsContainer

        override fun startVoiceSearch() = commands.startVoiceSearch()

        override fun openInNewTabAfterCurrent(url: String) = this@MainActivity.openInNewTabAfterCurrent(url)

        override fun showContextMenu(
            tab: BrowserTab, uiHost: EngineUiHost, cursorDrawer: CursorDrawerDelegate,
            baseUri: String?, linkUri: String?, srcUri: String?,
            title: String?, altText: String?, textContent: String?, x: Int, y: Int
        ) {
            shell.showContextMenu(tab, uiHost, cursorDrawer, baseUri, linkUri, srcUri, title, altText, textContent, x, y)
        }

        override fun onFullscreenChanged(fullscreen: Boolean) {
            isFullscreen = fullscreen
            shell.onFullscreenChanged(fullscreen)
            if (!fullscreen) {
                //the engine view may leave fullscreen by itself on BACK down (WebView does)
                backNavigationEventsAdapter.consumeCurrentPress()
            }
        }

        override fun onPageScrolled(scrollY: Int, dy: Int) = shell.onPageScrolled(scrollY, dy)
    }

    private fun openInNewTabAfterCurrent(url: String) {
        if (!HomePageUrl.isBuiltInHome(url, config) && !webEngineInitialized) {
            runWithWebEngine {
                controller.openInNewTabAfterCurrent(url, navigateImmediately = true) ?: return@runWithWebEngine
                shell.showPage()
            }
            return
        }
        controller.openInNewTabAfterCurrent(url, navigateImmediately = true) ?: return
        shell.showPage()
    }

    private fun onBrowserUiEvent(event: BrowserUiEvent) {
        when (event) {
            BrowserUiEvent.LocalNetworkPermissionNeeded -> requestLocalNetworkPermission()
            is BrowserUiEvent.OpenInExternalApp -> TabUiHost.openInExternalApp(this, event.url)
            is BrowserUiEvent.AskToOpenInExternalApp -> askUserAndOpenInExternalApp(event.url, event.intent)
            BrowserUiEvent.NoAppToOpenUrl ->
                Utils.showToast(applicationContext, getString(R.string.err_no_app_to_handle_url))
            else -> shell.onUiEvent(event)
        }
    }

    private fun requestLocalNetworkPermission() {
        launchForResult(ActivityResultContracts.RequestPermission(), Manifest.permission.ACCESS_LOCAL_NETWORK) { granted ->
            if (granted) {
                val currentTab = controller.currentTab.value
                if (currentTab != null) {
                    navigate(currentTab.url)
                }
            } else {
                Utils.showToast(this, R.string.local_network_access_denied)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(tab: BrowserTab): View? {
        val webView: View
        try {
            webView = tab.webEngine.getOrCreateView(this)
        } catch (e: Throwable) {
            e.printStackTrace()

            WebEngineFactory.onViewCreationFailed(this, e)
            return null
        }

        shell.onTabViewCreated(tab)

        return webView
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::controller.isInitialized) {
            controller.trimMemory(level)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::controller.isInitialized) return
        updateNetworkAvailability()
        if (!networkCallbackRegistered) {
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
        downloadLauncher.onActivityStarted()
        controller.onActivityStart()
        SimpleBrowser.container.usageStats.record(UsageEvent.APP_OPENED)
    }

    override fun onStop() {
        if (networkCallbackRegistered) {
            connectivityManager.unregisterNetworkCallback(networkCallback)
            networkCallbackRegistered = false
        }
        super.onStop()
        if (!::controller.isInitialized) return
        controller.onActivityStop()
        downloadLauncher.onActivityStopped()
        //the home screen shows now: its channels get what changed (the tabs once their files are written)
        val container = SimpleBrowser.container
        container.appScope.launch {
            container.tabWrites.awaitPending()
            HomeChannels.sync(applicationContext)
        }
    }

    override fun onResume() {
        super.onResume()
        pausedControllerForSwitch = false
        if (!::controller.isInitialized) return
        controller.onActivityResume()
    }

    override fun onPause() {
        if (::controller.isInitialized && !pausedControllerForSwitch) {
            controller.onActivityPause()
        }
        super.onPause()
    }

    override fun navigate(url: String) {
        if (!HomePageUrl.isBuiltInHome(url, config) && !webEngineInitialized) {
            runWithWebEngine { navigate(url) }
            return
        }
        if (controller.currentTab.value == null) {
            //opening a new tab also shows it
            openInNewTab(url, 0)
        } else {
            controller.navigate(url)
        }
    }

    override fun search(text: String) {
        val url = UrlInputResolver.resolve(text, config.searchEngineURL.value)
        if (url == null) {
            Utils.showToast(this, R.string.error)
            return
        }
        navigate(url)
    }

    override fun toggleIncognitoMode() {
        toggleIncognitoMode(true)
    }

    private fun toggleIncognitoMode(andSwitchMode: Boolean) = lifecycleScope.launch(Dispatchers.Main) {
        Log.d(TAG, "toggleIncognitoMode andSwitchMode: $andSwitchMode")
        val becomingIncognitoMode = !config.incognitoMode
        if (becomingIncognitoMode && !WebEngineFactory.supportsIncognito()) {
            Utils.showToast(this@MainActivity, R.string.incognito_needs_newer_webview)
            return@launch
        }
        shell.showBusy(true)
        if (!becomingIncognitoMode) {
            controller.onCloseAllTabs().join()
            controller.currentTab.value = null
            WebEngineFactory.clearIncognitoData(this@MainActivity)
            WebEngineFactory.onBrowsingModeChanged()
        }
        shell.showBusy(false)
        config.incognitoMode = becomingIncognitoMode
        if (andSwitchMode) {
            if (becomingIncognitoMode) {
                pausedControllerForSwitch = true
                controller.onActivityPause()
            }
            switchMode(becomingIncognitoMode)
        }
    }

    /** Leaves a leftover incognito session that this WebView can no longer keep apart */
    private fun dropUnsupportedIncognito() {
        config.incognitoMode = false
        val container = SimpleBrowser.container
        container.tabWrites.enqueue {
            val tabs = container.data.tabs.load(incognito = true)
            container.data.tabs.deleteAll(incognito = true)
            withContext(Dispatchers.IO) {
                for (tab in tabs) container.tabFiles.removeFiles(tab.wvStateFileName, tab.thumbnailHash)
            }
        }
    }

    /** [intentToForward]: the intent of this activity, when it came to the wrong mode; null on a toggle */
    private fun switchMode(incognitoMode: Boolean, intentToForward: Intent? = null) {
        if (switchingMode) return
        switchingMode = true
        Log.d(TAG, "switchMode incognitoMode: $incognitoMode")
        val intent = switchModeIntent(applicationContext, incognitoMode, intentToForward)
        SimpleBrowser.container.appScope.launch {
            SimpleBrowser.container.tabWrites.awaitPending()
            ActiveModelsRepository.releaseAll()
            WebEngineFactory.onBrowsingModeChanged()
            if (!isDestroyed) {
                startActivity(intent)
            }
            if (!isFinishing) {
                finish()
            }
        }
    }

    val onBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            backNavigationEventsAdapter.dispatchSystemBackNavigationEvent()
        }
    }

    private val backNavigationEventsAdapter = BackNavigationEventsAdapter(
        onEmulatedBackEvent = {
            Log.d(TAG, "onBackNavigation")
            if (!hideSoftwareKeyboardIfVisible()) {
                screenBackDispatcher.onBackPressed()
            }
        }
    )

    override val backEvents: BackNavigationEventsAdapter get() = backNavigationEventsAdapter

    /**
     * Back of this screen: each overlay has its callback here and enables it while it is shown.
     * Only [backNavigationEventsAdapter] (key, system and game controller back) feeds it;
     * the activity's own dispatcher has one always enabled callback that goes to the adapter.
     * The shell adds its callbacks ([BrowserShell.registerBackCallbacks]).
     */
    private val screenBackDispatcher = OnBackPressedDispatcher()

    private val fullscreenBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            controller.currentTab.value?.takeIf { it.isWebEngineCreated }?.webEngine?.hideFullscreenView()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val localCallback = window.callback
        window.callback = object : Window.Callback by localCallback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                backNavigationEventsAdapter.dispatchKeyEvent(event)

                val keyCode = if (event.keyCode != 0) event.keyCode else event.scanCode
                val keyCodeBackNavigation = keyCode == KeyEvent.KEYCODE_ESCAPE ||
                        keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_BACK
                if (keyCodeBackNavigation && isFullscreen) {
                    //the back callbacks decide (the video mode may take Back), not the fullscreen view of the engine
                    return true
                }
                if (!keyCodeBackNavigation && ::shell.isInitialized && shell.dispatchKeyEvent(event)) {
                    return true
                }
                if (!keyCodeBackNavigation &&
                    ShortcutMgr.getInstance(this@MainActivity).handle(event, commands)) {
                    return true
                }

                return localCallback.dispatchKeyEvent(event)
            }

            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
                if (backNavigationEventsAdapter.dispatchGenericMotionEvent(event)) {
                    return true
                }
                return localCallback.dispatchGenericMotionEvent(event)
            }
        }
    }

    /**
     * When the IME is visible, the first back press should only dismiss it; this mirrors standard
     * Android behavior and avoids navigating away while the user is typing.
     *
     * @return true if the IME was visible and a hide was requested.
     */
    private fun hideSoftwareKeyboardIfVisible(): Boolean {
        val root = window.decorView.rootView
        val insets = ViewCompat.getRootWindowInsets(root) ?: return false
        if (!insets.isVisible(WindowInsetsCompat.Type.ime())) {
            return false
        }
        val view = currentFocus ?: root
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
        return true
    }

    private fun initiateVoiceSearch() {
        shell.showPage()
        voiceSearchHelper.initiateVoiceSearch(object : VoiceSearchHelper.Callback {
            override fun onResult(text: String?) {
                if (text == null) {
                    voiceSearchHelper.showCanNotRecognize()
                    return
                }
                SimpleBrowser.container.usageStats.record(UsageEvent.VOICE_SEARCH_USED)
                search(text)
                shell.showPage()
            }
        })
    }

    private fun askUserAndOpenInExternalApp(url: String, intent: Intent) {
        if (openUrlInExternalAppDialog != null) {
            return
        }
        openUrlInExternalAppDialog = AlertDialog.Builder(this)
            .setTitle(R.string.site_asks_to_open_unknown_url)
            .setMessage(getString(R.string.site_asks_to_open_unknown_url_message) + "\n\n" + url)
            .setPositiveButton(R.string.yes) { _, _ ->
                try {
                    startActivity(intent)
                } catch (e: Exception) {
                    e.printStackTrace()
                    Toast.makeText(this@MainActivity, R.string.external_app_open_error, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.no, null)
            .setOnDismissListener {
                openUrlInExternalAppDialog = null
            }
            .show()
    }
}
