package com.simplesoftware.browser.webengine.webview

import android.content.Context
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.utils.deleteDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Incognito pages keep cookies, storage, cache and site permissions in a WebView profile of their own
 * (`MULTI_PROFILE`). The rest of the browser uses the default profile. Both live in the one process of
 * the app.
 *
 * A view is given its profile before anything else is done with it ([assign]). The process-wide
 * [CookieManager] and [WebStorage] belong to the default profile, so callers of an incognito view take
 * the stores of that profile from here.
 *
 * WebView will not delete a profile that still has a live view, and a profile used in this process may
 * stay loaded until the process ends. Leaving incognito therefore wipes the profile in place when
 * deletion fails, and the next start of the process deletes a leftover profile before it is used.
 * Without `MULTI_PROFILE` the incognito mode is not offered: a single process cannot keep two cookie
 * jars apart on those WebViews.
 */
internal object WebViewProfiles {
    private const val TAG = "WebViewProfiles"
    const val INCOGNITO = "incognito"

    private const val WEB_VIEW_DATA_FOLDER = "app_webview"
    private const val WEB_VIEW_CACHE_FOLDER = "WebView"
    private const val BACKUP_SUFFIX = "_backup"
    private const val LEGACY_INCOGNITO_SUFFIX = "incognito"

    @VisibleForTesting
    var supportedForTests: Boolean? = null

    val isSupported: Boolean
        get() = supportedForTests ?: try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        } catch (e: Exception) {
            Log.w(TAG, "Can not ask whether WebView has profiles", e)
            false
        }

    /** The profile of a tab: [INCOGNITO] while that mode is on and the WebView supports profiles */
    fun profileName(incognito: Boolean): String? =
        if (incognito && isSupported) INCOGNITO else null

    fun profileNameOfShown(): String? = profileName(AppContext.provideConfig().incognitoMode)

    /**
     * Gives [webView] the [profile] before any other call. Must run immediately after construction.
     * Does nothing for the default profile or when profiles are not supported.
     */
    @MainThread
    fun assign(webView: WebView, profile: String?) {
        if (profile == null || !isSupported) return
        ProfileStore.getInstance().getOrCreateProfile(profile)
        WebViewCompat.setProfile(webView, profile)
    }

    fun cookieManager(profile: String? = profileNameOfShown()): CookieManager {
        if (profile == null) return CookieManager.getInstance()
        return requireProfile(profile).cookieManager
    }

    fun webStorage(profile: String? = profileNameOfShown()): WebStorage {
        if (profile == null) return WebStorage.getInstance()
        return requireProfile(profile).webStorage
    }

    fun geolocationPermissions(profile: String? = profileNameOfShown()): GeolocationPermissions {
        if (profile == null) return GeolocationPermissions.getInstance()
        return requireProfile(profile).geolocationPermissions
    }

    /** A view of [profile] that loads nothing, used to clear that profile's cache */
    @MainThread
    fun cacheView(context: Context, profile: String? = profileNameOfShown()): WebView {
        val view = WebView(context)
        assign(view, profile)
        return view
    }

    private var prepared = false
    /** An incognito session ended in this process: the next one must not reuse leftover profile data */
    private var incognitoEndedInThisProcess = false
    @Volatile
    private var legacyCleanup: CompletableDeferred<Unit>? = null

    /** Starts deleting leftover process-isolation directories off the main thread */
    fun startLegacyCleanup(context: Context) {
        if (legacyCleanup != null) return
        val config = AppContext.provideConfig()
        if (config.legacyIncognitoCleanupDone) return
        val done = CompletableDeferred<Unit>()
        legacyCleanup = done
        Thread({
            try {
                deleteLegacyIncognitoDirectories(context)
                config.legacyIncognitoCleanupDone = true
            } catch (e: Exception) {
                Log.e(TAG, "Can not delete leftover incognito directories", e)
            } finally {
                done.complete(Unit)
            }
        }, "IncognitoLegacyCleanup").start()
    }

    suspend fun awaitLegacyCleanup() {
        legacyCleanup?.await()
    }

    /**
     * Before any tab view: drops a leftover incognito profile when the browser is not in that mode,
     * and clears a profile left by an earlier incognito session of this process. Safe when profiles
     * are not supported.
     */
    @MainThread
    suspend fun prepare() {
        awaitLegacyCleanup()
        if (!isSupported) return
        if (AppContext.provideConfig().incognitoMode) {
            if (incognitoEndedInThisProcess) {
                clearIncognito(AppContext.get())
                incognitoEndedInThisProcess = false
            }
            try {
                ProfileStore.getInstance().getOrCreateProfile(INCOGNITO)
            } catch (e: Exception) {
                Log.e(TAG, "Can not open the incognito profile", e)
            }
            prepared = true
            return
        }
        if (prepared) return
        prepared = true
        deleteIncognitoProfile()
    }

    /**
     * Removes the data of the incognito pages. Deletes the profile when WebView allows it; otherwise
     * wipes cookies, storage, permissions and cache of that profile only.
     */
    @MainThread
    suspend fun clearIncognito(context: Context) {
        if (!isSupported) return
        incognitoEndedInThisProcess = true
        if (deleteIncognitoProfile()) return
        val profile = try {
            ProfileStore.getInstance().getProfile(INCOGNITO)
        } catch (e: Exception) {
            Log.e(TAG, "Can not open the incognito profile to wipe it", e)
            null
        } ?: return
        wipe(context, profile)
    }

    /**
     * Directories left by the versions that ran incognito in a process of its own. Files only: nothing
     * of WebView is loaded. Call at process start, before any WebView.
     */
    fun deleteLegacyIncognitoDirectories(context: Context) {
        val dataRoot = context.filesDir.parentFile ?: return
        val cacheRoot = context.cacheDir
        deleteDirectory(File(dataRoot, "${WEB_VIEW_DATA_FOLDER}_$LEGACY_INCOGNITO_SUFFIX"))
        deleteDirectory(File(cacheRoot, "${WEB_VIEW_CACHE_FOLDER}_$LEGACY_INCOGNITO_SUFFIX"))
        deleteDirectory(File(cacheRoot, "${WEB_VIEW_CACHE_FOLDER.lowercase()}_$LEGACY_INCOGNITO_SUFFIX"))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            restoreMovedAside(dataRoot, WEB_VIEW_DATA_FOLDER)
            restoreMovedAside(cacheRoot, WEB_VIEW_CACHE_FOLDER)
        }
    }

    @VisibleForTesting
    fun resetForTests() {
        prepared = false
        incognitoEndedInThisProcess = false
        supportedForTests = null
        legacyCleanup = null
    }

    @MainThread
    private fun deleteIncognitoProfile(): Boolean {
        return try {
            val store = ProfileStore.getInstance()
            if (INCOGNITO !in store.allProfileNames) return true
            store.deleteProfile(INCOGNITO)
        } catch (e: IllegalStateException) {
            Log.i(TAG, "The incognito profile is still loaded", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Can not delete the incognito profile", e)
            false
        }
    }

    @MainThread
    private suspend fun wipe(context: Context, profile: Profile) {
        withContext(Dispatchers.Main) {
            suspendCoroutine { cont -> profile.cookieManager.removeAllCookies { cont.resume(Unit) } }
            profile.cookieManager.flush()
            profile.webStorage.deleteAllData()
            profile.geolocationPermissions.clearAll()
            val view = cacheView(context.applicationContext, INCOGNITO)
            try {
                view.clearCache(true)
            } finally {
                view.stopLoading()
                view.destroy()
            }
        }
    }

    private fun requireProfile(profile: String): Profile {
        check(isSupported) { "WebView profiles are not supported" }
        return ProfileStore.getInstance().getOrCreateProfile(profile)
    }

    private fun restoreMovedAside(root: File, name: String) {
        val aside = File(root, name + BACKUP_SUFFIX)
        if (!aside.exists()) return
        val current = File(root, name)
        deleteDirectory(current)
        if (!aside.renameTo(current)) {
            Log.e(TAG, "Can not give back the WebView data moved aside")
        }
    }
}
