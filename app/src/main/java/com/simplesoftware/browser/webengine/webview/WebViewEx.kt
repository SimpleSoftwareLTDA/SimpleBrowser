package com.simplesoftware.browser.webengine.webview

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import com.simplesoftware.browser.BuildConfig
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.media.MediaDrm
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.TextUtils
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebBackForwardList
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.activity.main.UiMode
import com.simplesoftware.browser.activity.main.UiModeSelector
import com.simplesoftware.browser.net.AppProxy
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.webengine.MediaCommand
import com.simplesoftware.browser.webengine.SiteView
import com.simplesoftware.browser.webengine.WebEngineFactory
import com.simplesoftware.browser.webengine.MediaState
import com.simplesoftware.browser.webengine.PageVideo
import com.simplesoftware.browser.R
import com.simplesoftware.browser.utils.DPADNavigationEventsAdapter
import com.simplesoftware.browser.webengine.ErrorPageTemplate
import com.simplesoftware.browser.webengine.LoadErrorKind
import com.simplesoftware.browser.webengine.LoadErrorPage
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger


/**
 * Copyright (c) 2016 Fedir Tsapana.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
/** [profile]: the WebView profile of the pages of this view ([WebViewProfiles]), null for the default one */
open class WebViewEx(
    context: Context,
    val callback: Callback,
    val jsInterface: AndroidJSInterface,
    val profile: String? = WebViewProfiles.profileNameOfShown(),
) : WebView(context) {
    companion object {
        val TAG = WebViewEx::class.java.simpleName
        const val WEB_VIEW_TAG = "Simple Browser WebView"
        const val INTERNAL_SCHEME = "internal://"
        const val INTERNAL_SCHEME_WARNING_DOMAIN = "warning"
        const val INTERNAL_SCHEME_WARNING_DOMAIN_TYPE_CERT = "certificate"
        val WIDEVINE_UUID = UUID(-0x121074568629b532L,-0x5c37d8232ae2de13L)
        private val EMPTY_BYTES = ByteArray(0)
        private const val MAX_THUMBNAIL_WIDTH = 960
        private const val MAX_THUMBNAIL_HEIGHT = 540
        @Volatile
        private var genericInjectsBase: String? = null
        @Volatile
        private var genericInjectsPhone: String? = null
        @Volatile
        private var webrtcProxyGuardScript: String? = null
        @Volatile
        private var certificateWarningTemplate: String? = null
        @Volatile
        private var documentStartSupported: Boolean? = null
        @Volatile
        private var webMessageListenerSupported: Boolean? = null
        @Volatile
        private var algorithmicDarkeningSupported: Boolean? = null
        @Volatile
        private var forceDarkSupported: Boolean? = null
        @Volatile
        private var lastWebContentsDebuggingEnabled: Boolean = false

        private fun supportsDocumentStartScript(): Boolean =
            documentStartSupported ?: WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                .also { documentStartSupported = it }

        private fun supportsWebMessageListener(): Boolean =
            webMessageListenerSupported ?: WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                .also { webMessageListenerSupported = it }

        internal fun supportsAlgorithmicDarkening(): Boolean =
            algorithmicDarkeningSupported ?: WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
                .also { algorithmicDarkeningSupported = it }

        internal fun supportsForceDark(): Boolean =
            forceDarkSupported ?: WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)
                .also { forceDarkSupported = it }

        private fun isNonNetworkScheme(scheme: String?): Boolean =
            scheme != null && (
                scheme.equals("data", ignoreCase = true) ||
                scheme.equals("blob", ignoreCase = true) ||
                scheme.equals("about", ignoreCase = true) ||
                scheme.equals("javascript", ignoreCase = true) ||
                scheme.equals("file", ignoreCase = true) ||
                scheme.equals("content", ignoreCase = true)
            )

        /** Compares two SSL certificates by their DER-encoded X.509 bytes rather than their string summary. */
        internal fun certificatesEqual(a: SslCertificate?, b: SslCertificate?): Boolean {
            if (a == null || b == null) return false
            val bytesA = encodedCertificate(a) ?: return false
            val bytesB = encodedCertificate(b) ?: return false
            return bytesA.isNotEmpty() && bytesA.contentEquals(bytesB)
        }

        private fun encodedCertificate(certificate: SslCertificate): ByteArray? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                certificate.x509Certificate?.encoded
            } else {
                SslCertificate.saveState(certificate)?.getByteArray("x509-certificate")
            }
        } catch (_: Exception) {
            null
        }
    }

    //first of all: WebView takes a profile only before anything else is done with the view
    private val profileAssigned = true.also { WebViewProfiles.assign(this, profile) }
    private var virtualCursorMode: Boolean = true
    private var webChromeClient_: WebChromeClient
    private var fullscreenViewCallback: WebChromeClient.CustomViewCallback? = null
    private var pickFileCallback: ValueCallback<Array<Uri>>? = null
    private var httpAuthDialog: AlertDialog? = null
    private var webrtcGuardScript: ScriptHandler? = null
    var lastSSLError: SslError? = null
    internal val certificateExceptions = CertificateExceptions()
    @Volatile
    var currentOriginalUrl: Uri? = null
    /** Whether the current page load targeted the configured proxy host (blocks proxy auth auto-proceed) */
    @Volatile
    private var pageRequestedProxyHost = false
    /**
     * The page the requests come from, for ad blocking: the page that started, or the main frame request of the
     * navigation in progress (requests of the new page can come before [WebViewClient.onPageStarted] reaches
     * the main thread). Written on the threads of WebView too.
     */
    @Volatile
    private var requestPageUrl: Uri? = null
    /** The error page of the main frame load that failed: written over the error page of WebView when it loads */
    private var pendingErrorPage: PendingErrorPage? = null
    /** The url and the threat type of the last Safe Browsing hit of the main frame, for its error page */
    private var safeBrowsingThreat: Pair<String, Int>? = null
    /** True while replaceDocumentScript is replacing WebView's default error page with ours */
    private var replacingErrorPage = false
    private val blockedAdPending = AtomicBoolean(false)
    private val blockedAdCount = AtomicInteger(0)
    private val blockedAdUrls: ConcurrentLinkedQueue<Uri>? = if (BuildConfig.DEBUG) ConcurrentLinkedQueue() else null
    private val flushBlockedAdsRunnable = Runnable { flushBlockedAds() }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val config = AppContext.provideConfig()
    private val isTvUi = UiModeSelector.select(context, config.interfaceMode) == UiMode.TV
    private val documentStart = supportsDocumentStartScript()
    private val siteViewUserAgent = SiteViewUserAgent(this, documentStart)
    private val mediaControls = WebViewMediaControls(
        this,
        { callback.onMediaStateChanged(it) },
        { callback.onPageVideosChanged(it) },
        { callback.onMediaVideoChanged(it) },
        detectPageVideos = isTvUi,
        allFrames = documentStart && supportsWebMessageListener(),
    )
    private val blobDownloads = WebViewBlobDownloads(
        webView = this,
        supported = supportsWebMessageListener(),
        getActivity = { callback.getActivity() },
        isCurrentTab = { callback.isCurrentTab() },
        onConfirmed = { request -> jsInterface.dispatchBlobDownload(request) },
    )
    private val elementHiding = WebViewElementHiding(
        this,
        topUrl = { requestPageUrl ?: currentOriginalUrl },
        documentStart = documentStart,
        isEnabled = { WebEngineFactory.adBlocker != null && config.adBlockEnabled },
    )
    private val pagePermissions = WebViewPagePermissions(object : WebViewPagePermissions.Host {
        override fun hasAndroidPermission(permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        override fun requestAndroidPermissions(permissions: Array<String>) {
            callback.requestPermissions(permissions, false)
        }

        override fun showDialog(origin: String, resources: Array<String>, onAnswer: (Boolean) -> Unit): (() -> Unit)? {
            val activity = callback.getActivity() ?: return null
            if (activity.isFinishing || activity.isDestroyed) return null
            val labels = resources.map { resource ->
                when (resource) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> activity.getString(R.string.microphone)
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> activity.getString(R.string.camera)
                    else -> resource
                }
            }
            val displayOrigin = origin.ifBlank { activity.getString(R.string.web_perm_unknown_site) }
            val dialog = AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.web_perm_site_request_confirmation,
                    displayOrigin, TextUtils.join("\n", labels)))
                .setCancelable(false)
                .setNegativeButton(R.string.deny) { _, _ -> onAnswer(false) }
                .setPositiveButton(R.string.allow) { _, _ -> onAnswer(true) }
                .create()
            dialog.show()
            return dialog::dismiss
        }
    })
    private val geoPermissions = WebViewGeoPermissions(object : WebViewGeoPermissions.Host {
        override fun hasAndroidPermission(permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        override fun requestAndroidPermissions(permissions: Array<String>) {
            callback.requestPermissions(permissions, true)
        }

        override fun showDialog(origin: String, onAnswer: (Boolean) -> Unit): (() -> Unit)? {
            val activity = callback.getActivity() ?: return null
            if (activity.isFinishing || activity.isDestroyed) return null
            val displayOrigin = origin.ifBlank { activity.getString(R.string.web_perm_unknown_site) }
            val dialog = AlertDialog.Builder(activity)
                .setMessage(activity.getString(R.string.web_perm_site_request_confirmation,
                    displayOrigin, activity.getString(R.string.location)))
                .setCancelable(false)
                .setNegativeButton(R.string.deny) { _, _ -> onAnswer(false) }
                .setPositiveButton(R.string.allow) { _, _ -> onAnswer(true) }
                .create()
            dialog.show()
            return dialog::dismiss
        }
    })

    interface Callback {
        fun getActivity(): Activity?
        fun isCurrentTab(): Boolean = true
        fun onOpenInNewTabRequested(url: String)
        fun onDownloadRequested(url: String)
        fun onThumbnailError()
        fun onShowCustomView(view: View)
        fun onHideCustomView()
        fun onProgressChanged(newProgress: Int)
        fun onReceivedTitle(title: String)
        fun onShowFileChooser(intent: Intent): Boolean
        fun onReceivedIcon(icon: Bitmap)
        fun requestPermissions(array: Array<String>, geo: Boolean)
        fun shouldOverrideUrlLoading(url: String, hasGesture: Boolean = true, isMainFrame: Boolean = true): Boolean
        /**
         * The page goes to [url]: gives the view the site view of its host.
         * @return true if the view changed (the navigation starts again with it)
         */
        fun switchSiteView(url: String): Boolean
        fun onPageStarted(url: String?)
        fun onScrolled(scrollY: Int, dy: Int)
        fun onPageFinished(url: String?)
        fun onPageCertificateError(url: String?)
        fun isDialogsBlockingEnabled(): Boolean
        fun onBlockedAd(url: Uri)
        fun onBlockedAds(count: Int) {
            repeat(count) { onBlockedAd(Uri.EMPTY) }
        }
        fun onBlockedDialog(newTab: Boolean)
        fun onCreateWindow(dialog: Boolean, userGesture: Boolean): WebViewEx?
        fun closeWindow(window: WebView)
        fun onDownloadStart(url: String, userAgent: String, contentDisposition: String, mimetype: String?, contentLength: Long)
        fun onCopyTextToClipboardRequested(url: String)
        fun onShareUrlRequested(url: String)
        fun onOpenInExternalAppRequested(url: String)
        fun onVisited(url: String)
        fun onContextMenu(baseUrl: String?, href: String?, x: Int, y: Int)
        /** The media the keys of the remote control changed (null: the page has none) */
        fun onMediaStateChanged(state: MediaState?)
        /** The videos of the page that other apps can play changed */
        fun onPageVideosChanged(videos: List<PageVideo>)
        /** The video of the page the media the keys control plays changed (null: none is known) */
        fun onMediaVideoChanged(video: PageVideo?)
        /** The renderer process of the view died ([didCrash], or the system killed it): the view can not be used */
        fun onRenderProcessGone(didCrash: Boolean)
    }

    init {
        with(settings) {
            //Safe Browsing is always on (the default of WebView), whether ads of the site are blocked or not
            javaScriptEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            domStorageEnabled = true
            // Defaults to true on Android 7.0-10 (minSdk 24..29); file:///android_asset/ still loads
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = !config.allowAutoplayMedia
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setNeedInitialFocus(false)
            //a browser does not control the content it renders: the compatibility mode lets WebView apply
            //its own compatibility policy for mixed content, which depends on the WebView version
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

            val debugEnabled = config.webEngineDebug
            if (debugEnabled != lastWebContentsDebuggingEnabled) {
                setWebContentsDebuggingEnabled(debugEnabled)
                lastWebContentsDebuggingEnabled = debugEnabled
            }

            val allowDarkening = config.webviewUseAlgorithmicDarkeningWithDarkUiMode
            val uiNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    if (supportsAlgorithmicDarkening()) {
                        if (uiNightMode == Configuration.UI_MODE_NIGHT_YES && allowDarkening) {
                            WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, true)
                        } else {
                            WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, false)
                        }
                    }
                } else {
                    if (supportsForceDark()) {
                        @Suppress("DEPRECATION")
                        if (uiNightMode == Configuration.UI_MODE_NIGHT_YES && allowDarkening) {
                            WebSettingsCompat.setForceDark(this, WebSettingsCompat.FORCE_DARK_ON)
                        } else {
                            WebSettingsCompat.setForceDark(this, WebSettingsCompat.FORCE_DARK_OFF)
                        }
                    }
                }
            } catch (_: UnsupportedOperationException) {
            }
        }

        setOnLongClickListener { v ->
            //the virtual cursor reports its long presses itself
            if (virtualCursorMode) return@setOnLongClickListener true
            //a long touch on a link or an image: its actions; on anything else the page handles it (selects text)
            val result = hitTestResult
            val target = when (result.type) {
                HitTestResult.SRC_ANCHOR_TYPE, HitTestResult.SRC_IMAGE_ANCHOR_TYPE, HitTestResult.IMAGE_TYPE -> result.extra
                else -> null
            } ?: return@setOnLongClickListener false
            callback.onContextMenu(currentOriginalUrl?.toString(), target, lastTouchDown.x.toInt(), lastTouchDown.y.toInt())
            true
        }

        webChromeClient_ = object : WebChromeClient() {
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                return if (callback.isDialogsBlockingEnabled()) {
                    callback.onBlockedDialog(false)
                    result.cancel()
                    true
                } else super.onJsAlert(view, url, message, result)
            }

            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                return if (callback.isDialogsBlockingEnabled()) {
                    callback.onBlockedDialog(false)
                    result.cancel()
                    true
                } else super.onJsConfirm(view, url, message, result)
            }

            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String, result: JsPromptResult): Boolean {
                return if (callback.isDialogsBlockingEnabled()) {
                    callback.onBlockedDialog(false)
                    result.cancel()
                    true
                } else super.onJsPrompt(view, url, message, defaultValue, result)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                this@WebViewEx.callback.onShowCustomView(view)
                fullscreenViewCallback = callback
            }

            override fun onHideCustomView() {
                callback.onHideCustomView()
                fullscreenViewCallback?.onCustomViewHidden()
            }

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                callback.onProgressChanged(newProgress)
            }

            override fun onReceivedTitle(view: WebView, title: String) {
                callback.onReceivedTitle(title)
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                if (request.resources.size == 1 &&
                    PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID == request.resources[0]) {
                    //fast path for grant/deny RESOURCE_PROTECTED_MEDIA_ID
                    if (MediaDrm.isCryptoSchemeSupported(WIDEVINE_UUID)) {
                        request.grant(request.resources)
                    } else {
                        request.deny()
                    }
                    return
                }

                pagePermissions.onRequest(request)
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                pagePermissions.onRequestCanceled(request)
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                geoPermissions.onRequest(origin, callback)
            }

            override fun onGeolocationPermissionsHidePrompt() {
                geoPermissions.onHidePrompt()
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                if (BuildConfig.DEBUG || config.webEngineDebug) {
                    val msg = "(" + consoleMessage.sourceId() + "[" + consoleMessage.lineNumber() + "]): " + consoleMessage.message()
                    when (consoleMessage.messageLevel()) {
                        ConsoleMessage.MessageLevel.ERROR -> Log.e(WEB_VIEW_TAG, msg)
                        ConsoleMessage.MessageLevel.WARNING -> Log.w(WEB_VIEW_TAG, msg)
                        else -> Log.i(WEB_VIEW_TAG, msg)
                    }
                }
                return true
            }


            override fun onShowFileChooser(mWebView: WebView, callback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams): Boolean {
                pickFileCallback = callback

                val result = this@WebViewEx.callback.onShowFileChooser(fileChooserParams.createIntent())
                if (!result) {
                    pickFileCallback = null
                }
                return result
            }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap) {
                if (BuildConfig.DEBUG) Log.d(TAG, "onReceivedIcon: ${icon.width}x${icon.height}")
                callback.onReceivedIcon(icon)
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val webView = callback.onCreateWindow(isDialog, isUserGesture) ?: return false
                (resultMsg.obj as WebView.WebViewTransport).webView = webView
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                callback.closeWindow(window)
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (BuildConfig.DEBUG) Log.d(TAG, "shouldOverrideUrlLoading url: ${request.url}")
                val url = request.url.toString()
                if (callback.shouldOverrideUrlLoading(url, request.hasGesture(), request.isForMainFrame)) return true
                //the page of another site may need another view; the User-Agent of a navigation is chosen
                //when it starts, so it starts again (POST requests and redirects do not come here,
                //the browser core loads such pages again after they start)
                if (request.isForMainFrame && !request.isRedirect && request.url.scheme.let { it == "http" || it == "https" } &&
                    callback.switchSiteView(url)) {
                    loadUrl(url)
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val requestUrl = request.url
                val isMainFrame = request.isForMainFrame
                val proxy = AppProxy.settings
                val targetsProxy = proxy != null && proxy.isProxyAddress(requestUrl.host, proxy.port)
                if (isMainFrame) {
                    requestPageUrl = requestUrl
                    pageRequestedProxyHost = targetsProxy
                } else if (targetsProxy) {
                    pageRequestedProxyHost = true
                }
                //every tab asks, also one in the background (its callbacks are not set then)
                val blocker = WebEngineFactory.adBlocker ?: return super.shouldInterceptRequest(view, request)
                if (isNonNetworkScheme(requestUrl.scheme)) return super.shouldInterceptRequest(view, request)
                val page = if (isMainFrame) requestUrl else requestPageUrl ?: currentOriginalUrl
                // ResourceType ignores Accept for main-frame documents, so skip reading requestHeaders (JNI map copy)
                val accept = if (isMainFrame) null else request.requestHeaders?.let { it["Accept"] ?: it["accept"] }
                val ad = blocker.shouldBlock(requestUrl, null, accept, isMainFrame, page, page)
                return if (ad) {
                    reportBlockedAd(requestUrl)
                    val response = WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(EMPTY_BYTES))
                    response.setStatusCodeAndReasonPhrase(403, "Blocked")
                    response
                } else super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (BuildConfig.DEBUG) Log.d(TAG, "onPageStarted url: $url")
                if (pendingErrorPage?.url != url) pendingErrorPage = null
                replacingErrorPage = false
                certificateExceptions.onLoad(url)
                currentOriginalUrl = url.toUri()
                requestPageUrl = currentOriginalUrl
                val proxy = AppProxy.settings
                if (proxy != null && proxy.isProxyAddress(currentOriginalUrl?.host, proxy.port)) {
                    pageRequestedProxyHost = true
                }
                mediaControls.onPageStarted()
                elementHiding.onPageStarted()
                callback.onPageStarted(url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (BuildConfig.DEBUG) Log.d(TAG, "onPageFinished url: $url")
                val errorPage = pendingErrorPage
                if (errorPage != null) {
                    pendingErrorPage = null
                    if (errorPage.url == url) showErrorPage(errorPage)
                }
                callback.onPageFinished(url)
                if (!documentStart) {
                    evaluateJavascript(getGenericJSInjects(), null)
                }
                mediaControls.onPageFinished()
                elementHiding.onPageFinished()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                super.onReceivedError(view, request, error)
                if (!request.isForMainFrame) return
                val url = request.url.toString()
                if (BuildConfig.DEBUG) Log.d(TAG, "onReceivedError url: $url code: ${error.errorCode} ${error.description}")
                //the certificate warning is shown instead
                if (lastSSLError?.url == url) return
                val kind = WebViewLoadErrors.kind(error.errorCode)
                //the site button and the site settings tell that the connection is not secure
                if (kind == LoadErrorKind.INSECURE) callback.onPageCertificateError(url)
                val threat = safeBrowsingThreat?.takeIf { it.first == url }
                safeBrowsingThreat = null
                val errorCode = if (error.errorCode == ERROR_UNSAFE_RESOURCE && threat != null) {
                    WebViewLoadErrors.safeBrowsingThreatName(threat.second)
                } else {
                    error.description?.toString() ?: ""
                }
                pendingErrorPage = PendingErrorPage(url, LoadErrorPage.create(context, kind, url, errorCode))
            }

            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.e(TAG, "onRenderProcessGone crash: ${detail.didCrash()}")
                //the engine drops this view; returning false would end the app
                callback.onRenderProcessGone(detail.didCrash())
                return true
            }

            @RequiresApi(Build.VERSION_CODES.O_MR1)
            override fun onSafeBrowsingHit(view: WebView, request: WebResourceRequest, threatType: Int,
                                           callback: SafeBrowsingResponse) {
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "onSafeBrowsingHit url: ${request.url} threat: $threatType main frame: ${request.isForMainFrame}")
                } else {
                    Log.w(TAG, "onSafeBrowsingHit threat: $threatType main frame: ${request.isForMainFrame}")
                }
                if (request.isForMainFrame) {
                    //instead of the warning of WebView: the load fails with ERROR_UNSAFE_RESOURCE, and
                    //onReceivedError shows the page of a dangerous site
                    safeBrowsingThreat = request.url.toString() to threatType
                    callback.backToSafety(false)
                } else {
                    super.onSafeBrowsingHit(view, request, threatType, callback)
                }
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                if (BuildConfig.DEBUG) {
                    Log.e(TAG, "onReceivedSslError url: ${error.url}")
                } else {
                    Log.e(TAG, "onReceivedSslError primaryError: ${error.primaryError}")
                }
                if (certificateExceptions.consume(error)) {
                    lastSSLError = null
                    handler.proceed()
                    return
                }
                handler.cancel()
                val errUrl = error.url ?: return
                val origUrl = currentOriginalUrl ?: return
                if (Uri.parse(errUrl).host == origUrl.host) {//skip ssl errors during loading non-page resources (Chrome did like this too)
                    showCertificateErrorPage(error)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String, isReload: Boolean) {
                if (!isReload) {
                    callback.onVisited(url)
                }
            }

            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: HttpAuthHandler?,
                host: String?,
                realm: String?
            ) {
                handleHttpAuthRequest(
                    host = host,
                    realm = realm,
                    useHttpAuthUsernamePassword = { handler?.useHttpAuthUsernamePassword() == true },
                    proceed = { user, pass -> handler?.proceed(user, pass) },
                    cancel = { handler?.cancel() },
                )
            }
        }

        webChromeClient = webChromeClient_

        setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
            if (BuildConfig.DEBUG) Log.i(TAG, "DownloadListener.onDownloadStart url: $url")
            //the navigation became a download: the page stays
            requestPageUrl = currentOriginalUrl
            if (url.startsWith("blob:")) {
                // Blob downloads are handled by the injected script on onPageFinished.
            } else {
                callback.onDownloadStart(url, userAgent, contentDisposition, mimetype, contentLength)
            }
        }

        addJavascriptInterface(jsInterface, "SimpleBrowser")
        if (documentStart) {
            WebViewCompat.addDocumentStartJavaScript(this, getGenericJSInjects(), setOf("*"))
        }
        WebViewProxy.registerWebView(this)
    }

    internal fun shouldAutoProceedProxyAuth(host: String?): Boolean {
        val proxy = AppProxy.settings ?: return false
        if (proxy.credentials == null) return false
        return proxy.isProxyAddress(host, proxy.port) &&
            !proxy.isProxyAddress(currentOriginalUrl?.host, proxy.port) &&
            !pageRequestedProxyHost
    }

    internal fun handleHttpAuthRequest(
        host: String?,
        realm: String?,
        useHttpAuthUsernamePassword: () -> Boolean,
        proceed: (String, String) -> Unit,
        cancel: () -> Unit,
    ) {
        val activity = callback.getActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed ||
            !callback.isCurrentTab() || !isAttachedToWindow || !isShown) {
            cancel()
            return
        }
        // Only auto-send proxy credentials when the current page and its subresources did not target the proxy host
        val proxyCredentials = if (shouldAutoProceedProxyAuth(host)) AppProxy.settings?.credentials else null
        if (proxyCredentials != null && useHttpAuthUsernamePassword()) {
            proceed(proxyCredentials.first, proxyCredentials.second)
            return
        }
        httpAuthDialog?.dismiss()
        val displayHost = host?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.web_perm_unknown_site)
        val baseMessage = if (!realm.isNullOrBlank()) {
            activity.getString(R.string.http_auth_message_host_realm, displayHost, realm)
        } else {
            activity.getString(R.string.http_auth_message_host, displayHost)
        }
        val normalizedHost = normalizeAuthHost(host)
        val normalizedCurrentHost = normalizeAuthHost(currentOriginalUrl?.host)
        val message = if (normalizedHost != null && normalizedCurrentHost != null &&
            normalizedHost != normalizedCurrentHost) {
            baseMessage + "\n\n" + activity.getString(
                R.string.http_auth_cross_origin_warning,
                displayHost,
                currentOriginalUrl?.host.orEmpty(),
            )
        } else {
            baseMessage
        }
        val userNameEdit = EditText(activity).also {
            it.hint = activity.getString(com.simplesoftware.browser.common.R.string.username)
            it.isSingleLine = true
        }
        val passwordEdit = EditText(activity).also {
            it.hint = activity.getString(com.simplesoftware.browser.common.R.string.password)
            it.isSingleLine = true
            it.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val container = LinearLayout(activity).also {
            it.orientation = LinearLayout.VERTICAL
            it.addView(userNameEdit)
            it.addView(passwordEdit)
        }
        var answered = false
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.http_auth_title)
            .setMessage(message)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                answered = true
                proceed(userNameEdit.text.toString(), passwordEdit.text.toString())
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                answered = true
                cancel()
            }
            .setOnCancelListener {
                if (!answered) {
                    answered = true
                    cancel()
                }
            }
            .setOnDismissListener {
                httpAuthDialog = null
                if (!answered) {
                    answered = true
                    cancel()
                }
            }
            .create()
        httpAuthDialog = dialog
        dialog.show()
    }

    private fun normalizeAuthHost(host: String?): String? =
        host?.trim()?.trim('[', ']')?.trimEnd('.')?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    internal fun updateWebRtcProxyGuard(enabled: Boolean) {
        if (!documentStart) return
        if (enabled) {
            if (webrtcGuardScript == null) {
                webrtcGuardScript = WebViewCompat.addDocumentStartJavaScript(
                    this,
                    getWebRtcProxyGuardScript(),
                    setOf("*"),
                )
            }
        } else {
            webrtcGuardScript?.remove()
            webrtcGuardScript = null
        }
    }

    override fun restoreState(inState: Bundle): WebBackForwardList? {
        val result = super.restoreState(inState)
        currentOriginalUrl = url?.toUri()
        requestPageUrl = currentOriginalUrl
        return result
    }

    /** Where the last touch started: a long touch shows its menu there */
    private val lastTouchDown = PointF()

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (t != oldt) {
            callback.onScrolled(t, t - oldt)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lastTouchDown.set(event.x, event.y)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (virtualCursorMode && DPADNavigationEventsAdapter.isNavigationGenericMotionSource(event.source))
            return false
        return super.dispatchGenericMotionEvent(event)
    }

    private fun showCertificateErrorPage(error: SslError) {
        callback.onPageCertificateError(error.url)
        lastSSLError = error
        val url = INTERNAL_SCHEME + INTERNAL_SCHEME_WARNING_DOMAIN +
                "?type=" + INTERNAL_SCHEME_WARNING_DOMAIN_TYPE_CERT +
                "&url=" + URLEncoder.encode(error.url, "UTF-8")
        loadUrl(url)
    }

    /**
     * Pages load in the [view], with the [userAgent] in place of the one of the view if not null; takes effect
     * with the next load
     */
    fun setSiteView(view: SiteView, userAgent: String?) = siteViewUserAgent.apply(view, userAgent)

    override fun loadUrl(url: String) {
        when {
            url.startsWith(INTERNAL_SCHEME) -> {
                val uri = Uri.parse(url)
                when (uri.authority) {
                    INTERNAL_SCHEME_WARNING_DOMAIN -> {
                        when (uri.getQueryParameter("type")) {
                            INTERNAL_SCHEME_WARNING_DOMAIN_TYPE_CERT -> {
                                val failedUrl = uri.getQueryParameter("url")
                                loadDataWithBaseURL("file:///android_asset/", certificateErrorPage(failedUrl),
                                    "text/html", "UTF-8", failedUrl)
                            }
                        }
                    }
                }
            }
            else -> {
                certificateExceptions.onLoad(url)
                val uri = Uri.parse(url)
                currentOriginalUrl = uri
                val proxy = AppProxy.settings
                pageRequestedProxyHost = proxy != null && proxy.isProxyAddress(uri.host, proxy.port)
                super.loadUrl(url)
            }
        }
    }

    private fun certificateErrorPage(failedUrl: String?): String {
        val template = getCertificateWarningTemplate()
        val error = lastSSLError
        return ErrorPageTemplate.fill(template, mapOf(
            "dir" to ErrorPageTemplate.textDirection(context),
            "title" to context.getString(com.simplesoftware.browser.common.R.string.connection_isnt_secure),
            "message" to context.getString(com.simplesoftware.browser.common.R.string.error_page_insecure_message),
            "hostnameLabel" to context.getString(com.simplesoftware.browser.common.R.string.hostname),
            "hostname" to (failedUrl?.toUri()?.host ?: ""),
            "errorLabel" to context.getString(R.string.err_desk),
            "error" to (error?.let { sslErrorDescription(it) } ?: ""),
            "backToSafety" to context.getString(com.simplesoftware.browser.common.R.string.back_to_safety),
            "details" to context.getString(com.simplesoftware.browser.common.R.string.details),
            "errorDetails" to (error?.toString() ?: ""),
            "continue" to context.getString(R.string.go_im_aware),
            "token" to certificateExceptions.onWarning(error),
            "homeUrl" to Config.HOME_PAGE_URL
        ))
    }

    private fun getCertificateWarningTemplate(): String =
        certificateWarningTemplate ?: context.assets.open("pages/warning-certificate.html")
            .bufferedReader().use { it.readText() }
            .also { certificateWarningTemplate = it }

    private fun reportBlockedAd(url: Uri) {
        if (blockedAdUrls != null) {
            blockedAdUrls.add(url)
        } else {
            blockedAdCount.incrementAndGet()
        }
        if (blockedAdPending.compareAndSet(false, true)) {
            uiHandler.post(flushBlockedAdsRunnable)
        }
    }

    private fun flushBlockedAds() {
        blockedAdPending.set(false)
        if (blockedAdUrls != null) {
            while (true) {
                val url = blockedAdUrls.poll() ?: break
                callback.onBlockedAd(url)
            }
        } else {
            val count = blockedAdCount.getAndSet(0)
            if (count > 0) {
                callback.onBlockedAds(count)
            }
        }
    }

    private class PendingErrorPage(val url: String, val page: String)

    /** Shows the error page of [kind] for [url] as a page of its own (a new view, which has no page to replace) */
    fun showLoadErrorPage(kind: LoadErrorKind, url: String, errorCode: String) {
        loadDataWithBaseURL(null, LoadErrorPage.create(context, kind, url, errorCode), "text/html", "UTF-8", url)
    }

    /**
     * Shows the error page in place of the one of WebView, which is in the history already: writing it over
     * that one adds no entry. If its scripts do not run there, it is loaded instead (Back then goes through
     * the page of WebView too)
     */
    private fun showErrorPage(errorPage: PendingErrorPage) {
        replacingErrorPage = true
        evaluateJavascript(WebViewLoadErrors.replaceDocumentScript(errorPage.page)) { result ->
            replacingErrorPage = false
            if (result != "true") {
                Log.w(TAG, "Failed to replace the error page of WebView: $result")
                loadDataWithBaseURL(null, errorPage.page, "text/html", "UTF-8", errorPage.url)
            }
        }
    }

    private fun sslErrorDescription(error: SslError): String = when (error.primaryError) {
        SslError.SSL_EXPIRED -> context.getString(R.string.ssl_expired)
        SslError.SSL_IDMISMATCH -> context.getString(R.string.ssl_idmismatch)
        SslError.SSL_DATE_INVALID -> context.getString(R.string.ssl_date_invalid)
        SslError.SSL_INVALID -> context.getString(R.string.ssl_invalid)
        else -> ""
    }

    private fun getGenericJSInjects(): String {
        val base = genericInjectsBase ?: context.assets.open("generic_injects.js")
            .bufferedReader().use { it.readText() }
            .also { genericInjectsBase = it }
        if (isTvUi) return base
        return genericInjectsPhone ?: ("window.tvBroTvUi=false;\n$base").also { genericInjectsPhone = it }
    }

    private fun getWebRtcProxyGuardScript(): String =
        webrtcProxyGuardScript ?: context.assets.open("webrtc_proxy_guard.js")
            .bufferedReader().use { it.readText() }
            .also { webrtcProxyGuardScript = it }

    fun renderThumbnail(bitmap: Bitmap?): Bitmap? {
        if (replacingErrorPage) return null
        if (width == 0 || height == 0) return null
        //a view that is not in a window (a background tab whose page finished loading, for example) is not
        //drawn, so drawing it into a software bitmap would only cost main-thread time; its thumbnail stays
        if (!isAttachedToWindow) return null
        val scale = minOf(1f, MAX_THUMBNAIL_WIDTH.toFloat() / width, MAX_THUMBNAIL_HEIGHT.toFloat() / height)
        val targetWidth = (width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (height * scale).toInt().coerceAtLeast(1)
        var thumbnail = bitmap
        if (thumbnail == null || thumbnail.width != targetWidth || thumbnail.height != targetHeight) {
            try {
                thumbnail = createBitmap(targetWidth, targetHeight, Bitmap.Config.RGB_565)
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
        if (thumbnail == null) {
            return null
        }
        val canvas = Canvas(thumbnail)
        val scaleFactor = thumbnail.width / width.toFloat()
        canvas.scale(scaleFactor, scaleFactor)
        canvas.translate(-scrollX.toFloat() * scaleFactor, -scrollY.toFloat() * scaleFactor)
        super.draw(canvas)
        return thumbnail
    }

    /** A media key of the remote for the media of the page */
    fun mediaCommand(command: MediaCommand) = mediaControls.command(command)

    fun seekMediaTo(position: Double) = mediaControls.seekTo(position)

    fun seekMediaBy(delta: Double) = mediaControls.seekBy(delta)

    fun hideCustomView() {
        webChromeClient_.onHideCustomView()
    }

    fun onFilePicked(resultCode: Int, data: Intent?) {
        //WebView needs the result even if the user cancelled, otherwise the page can not pick files again
        pickFileCallback?.onReceiveValue(fileChooserResult(resultCode, data, ownProviderAuthorities(context)))
        pickFileCallback = null
    }

    fun onPermissionsResult(permissions: Array<String>, grantResults: IntArray, typeGeo: Boolean) {
        if (typeGeo) {
            geoPermissions.onAndroidPermissionsResult(permissions, grantResults)
        } else {
            pagePermissions.onAndroidPermissionsResult(permissions, grantResults)
        }
    }

    fun setVirtualCursorMode(enabled: Boolean) {
        this.virtualCursorMode = enabled
    }

    /**
     * Stops active loads, clears pending main-thread callbacks, removes JS interfaces, and optionally clears
     * navigation history before [destroy] is called.
     */
    fun teardown(clearHistory: Boolean) {
        pagePermissions.clearPending()
        geoPermissions.clearPending()
        httpAuthDialog?.dismiss()
        httpAuthDialog = null
        WebViewProxy.unregisterWebView(this)
        webrtcGuardScript?.remove()
        webrtcGuardScript = null
        pickFileCallback = null
        replacingErrorPage = false
        teardownWebView(
            webView = this,
            clearHistory = clearHistory,
            clearCallbacks = {
                uiHandler.removeCallbacksAndMessages(null)
                blockedAdPending.set(false)
                blockedAdCount.set(0)
                blockedAdUrls?.clear()
            },
            detachElementHiding = elementHiding::detach,
            detachMediaControls = mediaControls::detach,
            detachBlobDownloads = blobDownloads::detach,
        )
    }
}

/**
 * Authorities owned by this app's own ContentProviders (explicit defaults plus every provider
 * registered under [Context.getPackageName]) so the file chooser cannot hand private files to a page.
 */
internal fun ownProviderAuthorities(context: Context): Set<String> {
    val pkg = context.packageName
    val authorities = HashSet<String>()
    authorities.add("$pkg.provider")
    authorities.add("$pkg.channelposters")
    try {
        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                pkg,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(pkg, PackageManager.GET_PROVIDERS)
        }
        packageInfo.providers?.forEach { provider ->
            provider.authority?.split(';')?.forEach { part ->
                part.trim().takeIf { it.isNotEmpty() }?.let(authorities::add)
            }
        }
    } catch (_: PackageManager.NameNotFoundException) {
    }
    return authorities
}

/**
 * The files the user picked in the file chooser. A picker that returns several files puts them in
 * [Intent.getClipData], which [WebChromeClient.FileChooserParams.parseResult] does not read, so the clip is
 * read first and the items without a URI are ignored. Otherwise the result is parsed as before.
 * Only `content:` URIs whose authority is not in [ownAuthorities] are allowed.
 */
internal fun fileChooserResult(
    resultCode: Int,
    data: Intent?,
    ownAuthorities: Set<String> = emptySet(),
    parseSingleResult: (Int, Intent?) -> Array<Uri>? = WebChromeClient.FileChooserParams::parseResult,
): Array<Uri>? {
    //a cancelled choice gives no files, even if the intent still carries data
    if (resultCode != Activity.RESULT_OK) return null
    val clipData = data?.clipData
    val rawUris = if (clipData != null) {
        val clipUris = (0 until clipData.itemCount).mapNotNull { clipData.getItemAt(it).uri }
        if (clipUris.isNotEmpty()) {
            clipUris
        } else {
            parseSingleResult(resultCode, data)?.toList().orEmpty()
        }
    } else {
        parseSingleResult(resultCode, data)?.toList().orEmpty()
    }
    val allowed = rawUris.filter { isAllowedChooserUri(it, ownAuthorities) }
    return allowed.takeIf { it.isNotEmpty() }?.toTypedArray()
}

private fun isAllowedChooserUri(uri: Uri, ownAuthorities: Set<String>): Boolean {
    if (!uri.scheme.equals("content", ignoreCase = true)) return false
    val authority = uri.authority?.takeIf { it.isNotBlank() } ?: return false
    val bareAuthority = authority.substringAfterLast('@')
    return ownAuthorities.none {
        it.equals(authority, ignoreCase = true) || it.equals(bareAuthority, ignoreCase = true)
    }
}

/**
 * Stops active loads, clears pending main-thread callbacks, removes JS interfaces, and optionally clears
 * navigation history before [WebView.destroy] is called.
 */
internal fun teardownWebView(
    webView: WebView,
    clearHistory: Boolean,
    clearCallbacks: () -> Unit,
    detachElementHiding: () -> Unit,
    detachMediaControls: () -> Unit = {},
    detachBlobDownloads: () -> Unit = {},
) {
    clearCallbacks()
    webView.stopLoading()
    webView.removeJavascriptInterface("SimpleBrowser")
    detachElementHiding()
    detachMediaControls()
    detachBlobDownloads()
    if (clearHistory) {
        webView.clearHistory()
    }
}
