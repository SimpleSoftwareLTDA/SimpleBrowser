package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.PermissionRequest
import android.webkit.WebView
import androidx.appcompat.app.AlertDialog
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.BuildConfig
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.UiMode
import com.simplesoftware.browser.activity.main.UiModeSelector
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.net.AppProxy
import com.simplesoftware.browser.net.ProxySettings
import com.simplesoftware.browser.utils.Utils
import com.simplesoftware.browser.webengine.DownloadRequest
import com.simplesoftware.browser.webengine.EngineSpecificSetting
import com.simplesoftware.browser.webengine.LoadErrorKind
import com.simplesoftware.browser.webengine.WebEngine
import com.simplesoftware.browser.webengine.WebEngineFactory
import com.simplesoftware.browser.webengine.WebEngineProvider
import com.simplesoftware.browser.webengine.WebEngineProviderCallback
import com.simplesoftware.browser.webengine.WebEngineCallbacks
import com.simplesoftware.browser.webengine.VirtualCursorSupport
import com.simplesoftware.browser.webengine.SitePermission
import com.simplesoftware.browser.webengine.SiteView
import com.simplesoftware.browser.webengine.SiteViewSupport
import com.simplesoftware.browser.webengine.CursorModes
import com.simplesoftware.browser.webengine.MediaPlaybackSupport
import com.simplesoftware.browser.webengine.MediaCommand
import com.simplesoftware.browser.webengine.MediaState
import com.simplesoftware.browser.webengine.PageVideo
import com.simplesoftware.browser.webengine.PageVideosSupport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.simplesoftware.browser.widgets.cursor.CursorDrawerDelegate
import com.simplesoftware.browser.widgets.cursor.CursorLayout
import com.simplesoftware.browser.widgets.cursor.PointerMode


class WebViewWebEngine(val tab: BrowserTab) : WebEngine, VirtualCursorSupport, SiteViewSupport,
    MediaPlaybackSupport, PageVideosSupport, CursorDrawerDelegate.Callback {
    private var webView: WebViewEx? = null
    internal var callback: WebEngineCallbacks? = null
    /** The cursor surface around [webView] and the fullscreen view, created and dropped together with [webView] */
    private var cursorLayout: CursorLayout? = null
    private val _cursorModes = MutableStateFlow(CursorModes())
    override val cursorModes: StateFlow<CursorModes> = _cursorModes.asStateFlow()
    private var fullScreenView: View? = null
    private var fullScreenViewParent: ViewGroup? = null
    private val _mediaState = MutableStateFlow<MediaState?>(null)
    override val mediaState: StateFlow<MediaState?> = _mediaState.asStateFlow()
    private val _pageVideos = MutableStateFlow<List<PageVideo>>(emptyList())
    override val pageVideos: StateFlow<List<PageVideo>> = _pageVideos.asStateFlow()
    private val _mediaVideo = MutableStateFlow<PageVideo?>(null)
    override val mediaVideo: StateFlow<PageVideo?> = _mediaVideo.asStateFlow()
    private val jsInterface = AndroidJSInterface(this)
    /** The page whose renderer died while the tab was shown: the next view shows the page of the crash for it */
    private var lostPage: LostPage? = null
    /** Whether [onPause] ran without a subsequent [onResume]; guards against false crash screens on OS kills. */
    private var paused = false

    private class LostPage(val url: String, val crashed: Boolean)

    override fun getWebEngineName(): String = "WebView"

    /** Where the pages of the tab keep their data: the default profile, or the incognito one */
    private val profile = WebViewProfiles.profileName(tab.incognito)

    override fun getCookies(url: String): String? = WebViewProfiles.cookieManager(profile).getCookie(url)

    override fun cookieReader(): (url: String) -> String? = WebViewProfiles.cookieManager(profile).let { manager -> { manager.getCookie(it) } }

    override fun isSameSession(internalRepresentation: Any): Boolean {
        return internalRepresentation == webView
    }

    override val url: String?
        get() = webView?.url

    override val userAgentString: String?
        get() = webView?.settings?.userAgentString

    /** The view of the host, as the core sets it */
    private var hostView = SiteView.MOBILE
    /** The view the WebView has: the one of the host, except on pages that need the mobile view */
    private var appliedView = SiteView.MOBILE
    /** The User-Agent of the user the WebView has: none on pages that need the mobile view */
    private var appliedUserAgent: String? = null
    /** The view was corrected when a page started, so the page loaded again */
    private var siteViewCorrected = false

    override var view: SiteView
        get() = hostView
        set(value) {
            hostView = value
            applySiteView(webView?.url)
        }

    override var userAgentOverride: String? = null
        set(value) {
            field = value
            applySiteView(webView?.url)
        }

    /**
     * Gives the WebView the view for [url]. Pages that need the mobile view get the system User-Agent, also
     * when the user chose another one.
     * @return true if the view changed
     */
    private fun applySiteView(url: String?): Boolean {
        val mobilePage = MobileViewPages.matches(url)
        val view = if (mobilePage) SiteView.MOBILE else hostView
        val userAgent = if (mobilePage) null else userAgentOverride
        if (view == appliedView && userAgent == appliedUserAgent) return false
        appliedView = view
        appliedUserAgent = userAgent
        webView?.setSiteView(view, userAgent)
        applyPointerMode()
        return true
    }

    /** The cursor is a mouse for pages in a wide view (desktop, tablet), a finger in the mobile one */
    private fun applyPointerMode() {
        cursorLayout?.cursorDrawerDelegate?.pointerMode = if (appliedView.wide) PointerMode.MOUSE else PointerMode.TOUCH
    }

    override fun saveState(): Any {
        val bundle = Bundle()
        webView?.saveState(bundle)
        return bundle
    }

    override fun restoreState(savedInstanceState: Any) {
        if (savedInstanceState is Bundle) {
            webView?.restoreState(savedInstanceState)
        } else {
            throw IllegalArgumentException("savedInstanceState must be Bundle")
        }
    }

    override fun stateFromBytes(bytes: ByteArray): Any? =
        Utils.bytesToBundle(bytes)

    override fun loadUrl(url: String) {
        if (callback?.shouldOverrideUrlLoading(url) == true) {
            return
        }
        applySiteView(url)
        webView?.loadUrl(url)
    }

    override fun canGoForward(): Boolean {
        return webView?.canGoForward() ?: false
    }

    override fun goForward() {
        webView?.goForward()
    }

    override fun zoomIn() {
        webView?.zoomIn()
    }

    override fun zoomOut() {
        webView?.zoomOut()
    }

    override fun zoomBy(zoomBy: Float) {
        webView?.zoomBy(zoomBy)
    }

    override fun evaluateJavascript(script: String) {
        webView?.evaluateJavascript(script, null)
    }

    override fun setNetworkAvailable(connected: Boolean) {
        webView?.setNetworkAvailable(connected)
    }

    override fun getView(): View? {
        return webView
    }

    @Throws(Exception::class)
    override fun getOrCreateView(activityContext: Context): View {
        if (webView == null) {
            val webView = WebViewEx(activityContext, webViewCallback, jsInterface, profile)
            if (appliedView != SiteView.MOBILE || appliedUserAgent != null) webView.setSiteView(appliedView, appliedUserAgent)
            val useVirtualCursor = UiModeSelector.select(activityContext, AppContext.provideConfig().interfaceMode) == UiMode.TV
            if (useVirtualCursor) {
                cursorLayout = CursorLayout(activityContext).apply {
                    addView(webView)
                    cursorDrawerDelegate.callback = this@WebViewWebEngine
                }
                applyPointerMode()
                //a new cursor surface starts in the cursor mode
                _cursorModes.value = CursorModes()
            } else {
                cursorLayout = null
                webView.setVirtualCursorMode(false)
                _cursorModes.value = CursorModes(directNavigation = true)
            }
            this.webView = webView
            lostPage?.let {
                lostPage = null
                webView.showLoadErrorPage(LoadErrorKind.CRASHED, it.url,
                    if (it.crashed) "RENDER_PROCESS_CRASHED" else "RENDER_PROCESS_KILLED")
            }
        }
        return webView!!
    }

    override fun canGoBack(): Boolean {
        return webView?.canGoBack() ?: false
    }

    override fun goBack() {
        webView?.goBack()
    }

    override fun reload() {
        webView?.reload()
    }

    override fun stopLoading() {
        webView?.stopLoading()
    }

    override fun onResume() {
        paused = false
        webView?.onResume()
    }

    override fun onPause() {
        paused = true
        webView?.onPause()
    }

    override fun hideFullscreenView() {
        webView?.hideCustomView()
    }

    override fun togglePlayback() {
        webView?.mediaCommand(MediaCommand.TOGGLE)
    }

    override fun setAllowAutoplayMedia(allow: Boolean) {
        webView?.settings?.mediaPlaybackRequiresUserGesture = !allow
    }

    override fun stopPlayback() {
        webView?.mediaCommand(MediaCommand.STOP)
    }

    override fun rewind() {
        webView?.mediaCommand(MediaCommand.REWIND)
    }

    override fun fastForward() {
        webView?.mediaCommand(MediaCommand.FAST_FORWARD)
    }

    override fun seekTo(position: Double) {
        webView?.seekMediaTo(position)
    }

    override fun seekBy(delta: Double) {
        webView?.seekMediaBy(delta)
    }

    override fun pausePlayback() {
        webView?.mediaCommand(MediaCommand.PAUSE)
    }

    override suspend fun renderThumbnail(bitmap: Bitmap?): Bitmap? {
        return webView?.renderThumbnail(bitmap)
    }

    override fun onAttachToWindow(callback: WebEngineCallbacks, parent: ViewGroup) {
        this.callback = callback
        val content: View = cursorLayout ?: webView ?: throw IllegalStateException("WebView is null")
        (content.parent as? ViewGroup)?.removeView(content)
        parent.removeAllViews()
        parent.addView(content)
        onResume()
        takeFocusIfWindowHasNone(content)
    }

    /**
     * On some TVs no view of the window has focus right after startup, and the first D-pad press is spent
     * only giving focus to the page. The page takes the focus when the window has none; when another view
     * (the menu, a dialog, the URL bar) holds it, that view keeps it.
     */
    private fun takeFocusIfWindowHasNone(content: View) {
        val webView = webView ?: return
        if (!content.isAttachedToWindow) return
        if (content.rootView.findFocus() != null) return
        webView.requestFocus()
    }

    override fun onDetachFromWindow(completely: Boolean, destroyTab: Boolean) {
        onPause()
        (cursorLayout ?: webView)?.let { (it.parent as? ViewGroup)?.removeView(it) }
        callback = null
        if (completely) {
            dropView(destroyView = true, clearHistory = destroyTab)
        }
    }

    override fun trimMemory() {
        val webView = webView
        if (webView != null && !webView.isAttachedToWindow) {
            dropView(destroyView = true, clearHistory = false)
        }
    }

    /** Forgets the view and its cursor surface (taking them out of the window); a new one is created when needed */
    private fun dropView(destroyView: Boolean = true, clearHistory: Boolean = false) {
        val oldWebView = webView
        val oldFullScreen = fullScreenView
        val oldFullScreenParent = fullScreenViewParent
        if (oldFullScreen != null) {
            (oldFullScreenParent ?: oldFullScreen.parent as? ViewGroup)?.removeView(oldFullScreen)
        }
        fullScreenView = null
        fullScreenViewParent = null
        val oldCursorLayout = cursorLayout
        if (oldCursorLayout != null) {
            (oldCursorLayout.parent as? ViewGroup)?.removeView(oldCursorLayout)
            oldCursorLayout.removeAllViews()
        } else if (oldWebView != null) {
            (oldWebView.parent as? ViewGroup)?.removeView(oldWebView)
        }
        webView = null
        cursorLayout = null
        _mediaState.value = null
        _pageVideos.value = emptyList()
        _mediaVideo.value = null
        if (destroyView && oldWebView != null) {
            oldWebView.teardown(clearHistory = clearHistory)
            oldWebView.destroy()
        }
    }

    override fun onLongPress(x: Int, y: Int) {
        webView?.let {
            // the cursor position is in pixels of the cursor surface; the WebView fills that surface
            val script = Scripts.longPressScript(x, y, it.width, it.height)
            it.evaluateJavascript(script) { href ->
                val linkUrl = if (href == "null") null else href
                //the page URL is not known yet before the first load: pass null, as the touch long press does
                //(`Uri?.toString()` would turn it into the text "null")
                webViewCallback.onContextMenu(
                    it.currentOriginalUrl?.toString(),
                    linkUrl, x, y
                )
            }
        }
    }

    override fun isVirtualCursorMode(): Boolean {
        return cursorLayout?.cursorEnabled ?: false
    }

    override fun setVirtualCursorMode(enabled: Boolean) {
        val cursorLayout = cursorLayout ?: return
        cursorLayout.cursorEnabled = enabled
        if (enabled) {
            cursorLayout.cursorDrawerDelegate.animateAppearing()
        }
        webView?.setVirtualCursorMode(enabled)
        _cursorModes.update { it.copy(directNavigation = !enabled) }
    }

    override fun onGrabModeChanged(grabMode: Boolean) {
        _cursorModes.update { it.copy(grab = grabMode) }
    }

    override fun getCursorDrawerDelegate(): CursorDrawerDelegate? {
        return cursorLayout?.cursorDrawerDelegate
    }

    internal val webViewCallback = object : WebViewEx.Callback {
        override fun getActivity(): Activity? {
            return callback?.getActivity()
        }

        override fun isCurrentTab(): Boolean =
            callback != null && webView?.let { it.isAttachedToWindow && it.isShown } == true

        override fun onOpenInNewTabRequested(url: String) {
            callback?.onOpenInNewTabRequested(url, true)
        }

        override fun onDownloadRequested(url: String) {
            callback?.onDownloadRequested(DownloadRequest.forLink(url, tab.url, userAgentString, getCookies(url)))
        }

        override fun onThumbnailError() {
        }

        override fun onShowCustomView(view: View) {
            callback?.onPrepareForFullscreen()
            webView?.visibility = View.GONE
            val container = cursorLayout ?: (webView?.parent as? ViewGroup)
            container?.addView(view)
            fullScreenViewParent = container
            fullScreenView = view
        }

        override fun onHideCustomView() {
            fullScreenView?.let { fs ->
                (fullScreenViewParent ?: cursorLayout ?: (fs.parent as? ViewGroup))?.removeView(fs)
                fullScreenView = null
            }
            fullScreenViewParent = null
            webView?.visibility = View.VISIBLE
            callback?.onExitFullscreen()
        }

        override fun onRenderProcessGone(didCrash: Boolean) {
            val webView = webView ?: return
            val url = webView.url ?: tab.url
            val hadFullscreen = fullScreenView != null
            dropView(destroyView = true)
            if (hadFullscreen) {
                callback?.onExitFullscreen()
            }
            // A background tab gets a new view, restored from its saved state, when it is shown.
            val callback = callback ?: return
            this@WebViewWebEngine.callback = null
            // If Android killed the renderer while paused (memory pressure / app freezer), leave the view
            // dropped so BrowserController.onActivityResume restores the tab instead of showing a crash page.
            if (!didCrash && paused) {
                return
            }
            lostPage = LostPage(url, didCrash)
            callback.onEngineViewLost()
        }

        override fun onProgressChanged(newProgress: Int) {
            callback?.onProgressChanged(newProgress)
        }

        override fun onReceivedTitle(title: String) {
            callback?.onReceivedTitle(title)
        }

        override fun requestPermissions(array: Array<String>, geo: Boolean) {
            callback?.requestPermissions(array) { results ->
                // no results (the request was cancelled) deny: the page waits for an answer
                val grantResults = IntArray(array.size) {
                    if (results[array[it]] == true) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
                }
                webView?.onPermissionsResult(array, grantResults, geo)
            }
        }

        override fun onShowFileChooser(intent: Intent): Boolean {
            return callback?.pickFile(intent) { resultCode, data ->
                webView?.onFilePicked(resultCode, data)
            } ?: false
        }

        override fun onReceivedIcon(icon: Bitmap) {
            callback?.onReceivedIcon(icon)
        }

        override fun shouldOverrideUrlLoading(url: String, hasGesture: Boolean, isMainFrame: Boolean): Boolean {
            return callback?.shouldOverrideUrlLoading(url, hasGesture, isMainFrame) ?: false
        }

        override fun switchSiteView(url: String): Boolean {
            hostView = callback?.siteViewOf(url) ?: return false
            return applySiteView(url)
        }

        override fun onPageStarted(url: String?) {
            //a page that came in the wrong view (a redirect to or from a page that needs the mobile view, going
            //back) loads again in its own, once
            if (!siteViewCorrected && applySiteView(url)) {
                siteViewCorrected = true
                webView?.reload()
            } else {
                siteViewCorrected = false
            }
            callback?.onPageStarted(url)
        }

        override fun onScrolled(scrollY: Int, dy: Int) {
            callback?.onPageScrolled(scrollY, dy)
        }

        override fun onPageFinished(url: String?) {
            callback?.onPageFinished(url)
        }

        override fun onPageCertificateError(url: String?) {
            callback?.onPageCertificateError(url)
        }

        override fun isDialogsBlockingEnabled(): Boolean {
            return callback?.isDialogsBlockingEnabled() ?: false
        }

        override fun onBlockedAd(url: Uri) {
            callback?.onBlockedAd(if (BuildConfig.DEBUG) url.toString() else "")
        }

        override fun onBlockedAds(count: Int) {
            if (count > 0) {
                callback?.onBlockedAds(count)
            }
        }

        override fun onBlockedDialog(newTab: Boolean) {
            callback?.onBlockedDialog(newTab)
        }

        override fun onCreateWindow(dialog: Boolean, userGesture: Boolean): WebViewEx? {
            return callback?.onCreateWindow(dialog, userGesture) as? WebViewEx
        }

        override fun closeWindow(window: WebView) {
            callback?.closeWindow(window)
        }

        override fun onDownloadStart(url: String, userAgent: String, contentDisposition: String, mimetype: String?, contentLength: Long) {
            callback?.onDownloadRequested(DownloadRequest(url = url, referer = tab.url, userAgent = userAgent, cookies = getCookies(url),
                mimeType = mimetype, contentDisposition = contentDisposition, size = contentLength))
        }

        override fun onCopyTextToClipboardRequested(url: String) {
            callback?.onCopyTextToClipboardRequested(url)
        }

        override fun onShareUrlRequested(url: String) {
            callback?.onShareUrlRequested(url)
        }

        override fun onOpenInExternalAppRequested(url: String) {
            callback?.onOpenInExternalAppRequested(url)
        }

        override fun onVisited(url: String) {
            callback?.onVisited(url)
        }

        override fun onMediaStateChanged(state: MediaState?) {
            _mediaState.value = state
        }

        override fun onPageVideosChanged(videos: List<PageVideo>) {
            _pageVideos.value = videos
        }

        override fun onMediaVideoChanged(video: PageVideo?) {
            _mediaVideo.value = video
        }

        override fun onContextMenu(baseUrl: String?, href: String?, x: Int, y: Int) {
            val cb = callback ?: return
            val drawer = cursorLayout?.cursorDrawerDelegate
            if (drawer != null) {
                cb.onContextMenu(
                    drawer,
                    baseUri = baseUrl,
                    linkUri = href,
                    srcUri = null,
                    title = null,
                    altText = null,
                    textContent = null,
                    x = x,
                    y = y
                )
            } else {
                // On phone UI there is no CursorLayout; delegate directly to link actions
                val view = webView ?: return
                val action = {
                    callback?.suggestActionsForLink(
                        baseUri = baseUrl,
                        linkUri = href,
                        srcUri = null,
                        title = null,
                        altText = null,
                        textContent = null,
                        x = x,
                        y = y
                    )
                    Unit
                }
                if (view.isAttachedToWindow) {
                    view.post { action() }
                } else {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { action() }
                }
            }
        }
    }

    companion object {
        /** From version 139 WebView shrinks the visual viewport by the insets of the keyboard it gets */
        internal fun handlesKeyboardInsets(webViewVersion: String?): Boolean =
            (webViewVersion?.substringBefore('.')?.toIntOrNull() ?: 0) >= 139

        init {
            WebEngineFactory.registerProvider(WebEngineProvider("WebView", object : WebEngineProviderCallback {
                override suspend fun initialize(context: Context, webViewContainer: ViewGroup) {
                    //before any WebView of the tabs is created
                    WebViewProfiles.prepare()
                    //before any WebView of the tabs loads a page
                    AppProxy.settings?.let { WebViewProxy.apply(it) }
                }

                override suspend fun applyProxy(proxy: ProxySettings?) {
                    WebViewProxy.apply(proxy)
                }

                override fun createWebEngine(tab: BrowserTab): WebEngine {
                    return WebViewWebEngine(tab)
                }

                override suspend fun clearCache(ctx: Context) {
                    clearWebViewCache(ctx)
                }

                override fun onThemeSettingUpdated(value: Config.Theme) {
                }

                override fun getWebEngineVersionString(): String {
                    val webViewPackage = WebViewCompat.getCurrentWebViewPackage(AppContext.get())
                    return (webViewPackage?.packageName ?: "unknown") + ":" + (webViewPackage?.versionName ?: "unknown")
                }

                override fun handlesKeyboardInsets(): Boolean = handlesKeyboardInsets(
                    WebViewCompat.getCurrentWebViewPackage(AppContext.get())?.versionName)

                override fun supportsIncognito(): Boolean = WebViewProfiles.isSupported

                override fun warmUp(context: Context) {
                    WebViewStartup.default.start(context)
                }

                override suspend fun awaitEngineReady() {
                    WebViewProfiles.awaitLegacyCleanup()
                }

                override suspend fun clearIncognitoData(context: Context) {
                    WebViewProfiles.clearIncognito(context)
                }

                override fun onBrowsingModeChanged() {
                    WebViewPagePermissions.clearGrants()
                    WebViewGeoPermissions.clearGrants()
                }

                override fun supportsSiteDataClearing(): Boolean = true

                override suspend fun clearSiteData(context: Context, host: String) {
                    WebViewSiteData.clear(context, host)
                }

                override fun sitePermissionsOf(host: String): Set<SitePermission> {
                    val permissions = WebViewPagePermissions.grantedResourcesForHost(host).mapNotNullTo(HashSet()) { resource ->
                        when (resource) {
                            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> SitePermission.MICROPHONE
                            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> SitePermission.CAMERA
                            else -> null
                        }
                    }
                    if (WebViewGeoPermissions.grantedForHost(host).isNotEmpty()) {
                        permissions.add(SitePermission.LOCATION)
                    }
                    return permissions
                }

                override fun revokeSitePermissions(host: String) {
                    WebViewPagePermissions.clearGrantsForHost(host)
                    val clearedGeoOrigins = WebViewGeoPermissions.clearGrantsForHost(host)
                    if (clearedGeoOrigins.isNotEmpty()) {
                        val geoPermissions = WebViewProfiles.geolocationPermissions()
                        for (origin in clearedGeoOrigins) {
                            geoPermissions.clear(origin)
                        }
                    }
                }

                override fun onViewCreationFailed(activity: Activity, error: Throwable) {
                    showWebViewNotAvailableDialog(activity)
                }

                override fun supportsSetting(setting: EngineSpecificSetting): Boolean = when (setting) {
                    //the same features WebViewEx uses for it
                    EngineSpecificSetting.ALGORITHMIC_DARKENING -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WebViewEx.supportsAlgorithmicDarkening()
                    } else {
                        WebViewEx.supportsForceDark()
                    }
                    //WebView has no blocking of trackers of its own
                    EngineSpecificSetting.TRACKING_PROTECTION -> false
                    EngineSpecificSetting.PROXY -> WebViewProxy.isSupported()
                }
            }))
        }

        private fun showWebViewNotAvailableDialog(activity: Activity) {
            val dialogBuilder = AlertDialog.Builder(activity)
                .setTitle(R.string.error)
                .setCancelable(false)
                .setMessage(R.string.err_webview_can_not_link)
                .setNegativeButton(R.string.exit) { _, _ -> activity.finish() }

            val appPackageName = "com.google.android.webview"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$appPackageName"))
            val activities = activity.packageManager.queryIntentActivities(intent, 0)
            if (activities.size > 0) {
                dialogBuilder.setPositiveButton(R.string.find_in_apps_store) { _, _ ->
                    try {
                        activity.startActivity(intent)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                    activity.finish()
                }
            }
            dialogBuilder.show()
        }
    }
}

/**
 * Clears the app WebView cache without leaking the temporary [WebView] or an Activity context.
 */
internal fun clearWebViewCache(
    context: Context,
    createWebView: (Context) -> WebView = { WebViewProfiles.cacheView(it) },
) {
    val tempWebView = createWebView(context.applicationContext)
    try {
        tempWebView.clearCache(true)
    } finally {
        tempWebView.stopLoading()
        tempWebView.destroy()
    }
}

/**
 * Triggers asynchronous WebView initialization off the main thread once per process.
 */
internal class WebViewStartup(
    private val starter: (Context, WebViewStartUpConfig, WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException>) -> Unit =
        WebViewCompat::startUpWebView,
    private val executorProvider: () -> Executor = { defaultExecutor }
) {
    private val started = AtomicBoolean(false)

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext ?: context
        val config = WebViewStartUpConfig.Builder(executorProvider())
            .setShouldRunUiThreadStartUpTasks(false)
            .build()
        try {
            starter(appContext, config, object : WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> {
                override fun onResult(result: WebViewStartUpResult) {
                    if (BuildConfig.DEBUG) {
                        val blocking = result.uiThreadBlockingStartUpLocations?.size ?: 0
                        Log.d(
                            TAG,
                            "WebView async startup complete (uiThreadBlockingLocations=$blocking, " +
                                "totalUiMs=${result.totalTimeInUiThreadMillis}, " +
                                "maxUiTaskMs=${result.maxTimePerTaskInUiThreadMillis})"
                        )
                    }
                }

                override fun onError(error: WebViewStartupException) {
                    Log.w(TAG, "WebView async startup failed", error)
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "WebView async startup unavailable", t)
        }
    }

    companion object {
        private const val TAG = "WebViewStartup"
        val default = WebViewStartup()
        private val defaultExecutor: Executor by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "WebViewStartup").apply { isDaemon = true }
            }
        }
    }
}