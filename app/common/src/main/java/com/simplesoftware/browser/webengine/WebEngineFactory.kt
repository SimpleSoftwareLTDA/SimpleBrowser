package com.simplesoftware.browser.webengine

import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.net.AppProxy
import com.simplesoftware.browser.net.ProxySettings

/**
 * Settings that only some engines support: the settings screen shows them only when the engine does.
 */
enum class EngineSpecificSetting {
    /** Darkening of pages that have no dark theme while the dark UI mode is on */
    ALGORITHMIC_DARKENING,
    /** The engine's own blocking of trackers ([Config.trackingProtection]) */
    TRACKING_PROTECTION,
    /** Going through a proxy ([WebEngineProviderCallback.applyProxy]) */
    PROXY
}

/** Permissions that a page may have been granted for the current browsing session */
enum class SitePermission {
    MICROPHONE,
    CAMERA,
    LOCATION
}

interface WebEngineProviderCallback {
    /**
     * [webViewContainer] is where engines put their views (see [WebEngine.onAttachToWindow]). An engine that
     * supports [EngineSpecificSetting.PROXY] goes through the proxy of [AppProxy.settings] before it returns,
     * so that nothing loads before.
     */
    suspend fun initialize(context: Context, webViewContainer: ViewGroup)
    fun createWebEngine(tab: BrowserTab): WebEngine
    suspend fun clearCache(ctx: Context)
    fun onThemeSettingUpdated(value: Config.Theme)
    fun getWebEngineVersionString(): String

    /**
     * The engine can keep the data of the pages of incognito tabs apart from the others, on this device
     */
    fun supportsIncognito(): Boolean = false

    /** Starts engine initialization asynchronously when safe */
    fun warmUp(context: Context) {}

    /** Waits until the engine may load WebView (legacy incognito files are gone) */
    suspend fun awaitEngineReady() {}

    /** Leaving the incognito mode, after its tabs are closed: deletes the data of their pages */
    suspend fun clearIncognitoData(context: Context) {}

    /** The browser is switching between normal and incognito mode: drop grants that must not cross */
    fun onBrowsingModeChanged() {}

    /** The engine could not create a view for a tab (for example the system WebView is broken) */
    fun onViewCreationFailed(activity: Activity, error: Throwable) {}

    fun supportsSetting(setting: EngineSpecificSetting): Boolean = false

    /** The engine shrinks only the visual viewport of a page when its view gets the insets of the keyboard */
    fun handlesKeyboardInsets(): Boolean = false

    /** The engine can clear the data of one site ([clearSiteData]) */
    fun supportsSiteDataClearing(): Boolean = false

    /**
     * Removes the cookies (the user is signed out), the stored data (local storage, IndexedDB and the like)
     * and the cache of the site of [host]. The browser keeps the settings and the history of the site.
     */
    suspend fun clearSiteData(context: Context, host: String) {}

    /** Session-scoped permissions currently granted to pages of [host] */
    fun sitePermissionsOf(host: String): Set<SitePermission> = emptySet()

    /** Revokes session-scoped permissions granted to pages of [host] */
    fun revokeSitePermissions(host: String) {}

    /**
     * Makes all pages of the engine go through [proxy] (directly when null), except the local addresses of
     * [ProxySettings.BYPASS_DOMAINS] and [ProxySettings.BYPASS_NETWORKS]; returns once it is applied.
     * Pages never fall back to a direct connection when the proxy fails.
     */
    suspend fun applyProxy(proxy: ProxySettings?) {}
}

data class WebEngineProvider(
    val name: String,
    val callback: WebEngineProviderCallback
)

/**
 * The web engine of the app. Each variant of the app has one engine, which registers itself here
 * (see `SimpleBrowser.initWebEngineStuff`).
 */
object WebEngineFactory {
    const val TAG = "WebEngineFactory"
    private var registeredProvider: WebEngineProvider? = null
    private var providerForTests: WebEngineProvider? = null
    private lateinit var initializedProvider: WebEngineProvider

    /** Set by the app; null blocks nothing */
    @Volatile
    var adBlocker: EngineAdBlocker? = null

    fun registerProvider(provider: WebEngineProvider) {
        val registered = registeredProvider
        check(registered == null || registered.name == provider.name) {
            "Web engine ${registered?.name} is registered already, can not register ${provider.name}"
        }
        registeredProvider = provider
    }

    @UiThread
    suspend fun initialize(context: Context, webViewContainer: ViewGroup) {
        val provider = providerForTests ?: registeredProvider ?: throw IllegalStateException("No web engine is registered")
        provider.callback.initialize(context, webViewContainer)
        initializedProvider = provider
    }

    /** Makes the engine use the [provider] without [initialize] */
    @VisibleForTesting
    fun initializeForTests(provider: WebEngineProvider) {
        providerForTests = provider
        initializedProvider = provider
    }

    /** The provider of the engine, available before [initialize] */
    private fun selectedProvider(): WebEngineProvider? {
        if (this::initializedProvider.isInitialized) return initializedProvider
        return registeredProvider
    }

    fun supportsIncognito(): Boolean = selectedProvider()?.callback?.supportsIncognito() == true

    fun warmUp(context: Context) {
        selectedProvider()?.callback?.warmUp(context)
    }

    suspend fun awaitEngineReady() {
        selectedProvider()?.callback?.awaitEngineReady()
    }

    suspend fun clearIncognitoData(context: Context) {
        selectedProvider()?.callback?.clearIncognitoData(context)
    }

    fun onBrowsingModeChanged() {
        selectedProvider()?.callback?.onBrowsingModeChanged()
    }

    fun onViewCreationFailed(activity: Activity, error: Throwable) {
        selectedProvider()?.callback?.onViewCreationFailed(activity, error)
    }

    /** Whether the engine supports [setting] */
    fun supportsSetting(setting: EngineSpecificSetting): Boolean =
        selectedProvider()?.callback?.supportsSetting(setting) ?: false

    fun handlesKeyboardInsets(): Boolean = selectedProvider()?.callback?.handlesKeyboardInsets() == true

    fun createWebEngine(tab: BrowserTab): WebEngine {
        return initializedProvider.callback.createWebEngine(tab)
    }

    suspend fun clearCache(ctx: Context) {
        initializedProvider.callback.clearCache(ctx)
    }

    fun supportsSiteDataClearing(): Boolean = selectedProvider()?.callback?.supportsSiteDataClearing() ?: false

    suspend fun clearSiteData(context: Context, host: String) {
        initializedProvider.callback.clearSiteData(context, host)
    }

    fun sitePermissionsOf(host: String): Set<SitePermission> =
        selectedProvider()?.callback?.sitePermissionsOf(host) ?: emptySet()

    fun revokeSitePermissions(host: String) {
        selectedProvider()?.callback?.revokeSitePermissions(host)
    }

    /** See [WebEngineProviderCallback.applyProxy]; does nothing before [initialize] (it applies the proxy itself) */
    suspend fun applyProxy(proxy: ProxySettings?) {
        if (!this::initializedProvider.isInitialized) return
        initializedProvider.callback.applyProxy(proxy)
    }

    fun onThemeSettingUpdated(value: Config.Theme) {
        initializedProvider.callback.onThemeSettingUpdated(value)
    }

    fun getWebEngineVersionString(): String {
        return initializedProvider.callback.getWebEngineVersionString()
    }
}
