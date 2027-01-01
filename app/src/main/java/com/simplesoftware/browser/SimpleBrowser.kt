package com.simplesoftware.browser

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.simplesoftware.browser.browser.ProxySetup
import com.simplesoftware.browser.browser.adblock.AppEngineAdBlocker
import com.simplesoftware.browser.webengine.WebEngineFactory
import com.simplesoftware.browser.activity.main.MainActivity
import com.simplesoftware.browser.player.PlayerCookies
import com.simplesoftware.browser.singleton.FaviconsPool
import com.simplesoftware.browser.utils.UpdateChecker
import com.simplesoftware.browser.utils.activemodel.ActiveModelsRepository
import com.simplesoftware.browser.webengine.webview.WebViewProfiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.net.CookieHandler
import java.net.CookieManager

/**
 * Created by PDT on 09.09.2016.
 */
class SimpleBrowser : Application() {
    companion object {
        lateinit var instance: SimpleBrowser
            private set

        /** Application-wide objects of this process; lazily triggers browser startup on first access. */
        val container: AppContainer
            get() = instance.also { it.ensureBrowserStarted() }.container

        fun ensureBrowserStarted() {
            instance.ensureBrowserStarted()
        }

        /**
         * Restarts [MainActivity] after pending tab writes and model release while [activity] is
         * still active, avoiding background activity launch restrictions.
         */
        fun restartBrowser(activity: Activity) {
            instance.container.appScope.launch {
                instance.container.tabWrites.awaitPending()
                ActiveModelsRepository.releaseAll()
                if (!activity.isDestroyed) {
                    Log.i(TAG, "restartBrowser: starting main activity")
                    val intent = MainActivity.switchModeIntent(activity, AppContext.provideConfig().incognitoMode, null)
                    activity.startActivity(intent)
                }
                if (!activity.isFinishing) {
                    activity.finish()
                }
            }
        }

        @Volatile
        private var pendingUpdatedFromVersionCode: Int? = null

        /** Returns and clears the previous versionCode when this process started after an app upgrade. */
        fun consumeUpdatedFromVersionCode(): Int? {
            val previous = pendingUpdatedFromVersionCode ?: return null
            pendingUpdatedFromVersionCode = null
            return previous
        }

        const val CHANNEL_ID_DOWNLOADS: String = "downloads"
        const val MAIN_PREFS_NAME = "main.xml"
        val TAG = SimpleBrowser::class.simpleName
    }

    lateinit var container: AppContainer
        private set

    @Volatile
    internal var isBrowserStarted: Boolean = false
        private set

    override fun onCreate() {
        Log.i(TAG, "onCreate")
        super.onCreate()

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            //we need this since when targetSdkVersion >= 33 then
            //deprecated WebSettingsCompat.setForceDark stops working on android 9 and below
            applicationInfo.targetSdkVersion = 32
        }

        instance = this
        val process = AppProcesses.currentKind(this)
        if (process == AppProcesses.Kind.OTHER) {
            // Not a process of the app: initialize nothing (an isolated process may not even read prefs),
            //and each of them would load its own ad blocker and update its lists
            Log.i(TAG, "onCreate: not a process of the app, nothing to initialize")
            return
        }
        container = AppContainer(this)

        AppContext.init(this, Config(getSharedPreferences(MAIN_PREFS_NAME, MODE_PRIVATE)) {
            getSharedPreferences(Config.CREDENTIALS_PREFS_NAME, MODE_PRIVATE)
        })

        ActiveModelsRepository.init(this)

        when (AppContext.provideConfig().theme.value) {
            Config.Theme.BLACK -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            Config.Theme.WHITE -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            else -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        }
    }

    /**
     * Runs browser startup work lazily so non-browser entrypoints (such as [com.simplesoftware.browser.channels.ChannelPostersProvider])
     * do not pay for WebView cleanup, ad blocking, proxy setup, or notification channel creation.
     */
    internal fun ensureBrowserStarted() {
        if (isBrowserStarted) return
        ensureBrowserStartedLocked()
    }

    @Synchronized
    private fun ensureBrowserStartedLocked() {
        if (isBrowserStarted) return
        isBrowserStarted = true

        ProxySetup.start(AppContext.provideConfig())

        //files only: leftover directories of the versions that ran incognito in a process of its own.
        //Must finish before WebView starts, without blocking process start.
        WebViewProfiles.startLegacyCleanup(this)

        initWebEngineStuff()
        initAdBlocking()

        clearUpdateFilesAfterAppUpdate()

        initNotificationChannels()
    }

    private fun clearUpdateFilesAfterAppUpdate() {
        val config = AppContext.provideConfig()
        val previousVersionCode = config.appVersionCodeMark
        if (previousVersionCode == BuildConfig.VERSION_CODE) return
        Log.i(TAG, "App version code changed from $previousVersionCode to ${BuildConfig.VERSION_CODE}")
        config.appVersionCodeMark = BuildConfig.VERSION_CODE
        if (previousVersionCode in 1 until BuildConfig.VERSION_CODE) {
            pendingUpdatedFromVersionCode = previousVersionCode
        }
        container.appScope.launch(Dispatchers.IO) {
            UpdateChecker.clearTempFilesIfAny(this@SimpleBrowser)
        }
    }

    /** The engines of all tabs ask the ad blocker; the lists are not updated in unit tests (Robolectric) */
    private fun initAdBlocking() {
        val config = AppContext.provideConfig()
        container.adBlock.start(scheduleUpdates = Build.FINGERPRINT != "robolectric")
        if (Build.FINGERPRINT != "robolectric" || WebEngineFactory.adBlocker == null) {
            WebEngineFactory.adBlocker = AppEngineAdBlocker(container.adBlock, container.data.hostConfigs, config)
        }
    }

    private fun initWebEngineStuff() {
        Log.i(TAG, "initWebEngineStuff")

        //the engine of this variant of the app registers itself in WebEngineFactory
        try {
            Class.forName(BuildConfig.WEB_ENGINE_CLASS)
        } catch (e: ClassNotFoundException) {
            throw AssertionError(e)
        }

        CookieHandler.setDefault(PlayerCookies(CookieManager()))
        val shouldInstallFaviconsDelegate = Build.FINGERPRINT != "robolectric" ||
            FaviconsPool.databaseDelegate.javaClass.name == "${FaviconsPool::class.java.name}\$databaseDelegate\$1"
        if (shouldInstallFaviconsDelegate) {
            FaviconsPool.databaseDelegate = object : FaviconsPool.DatabaseDelegate {
                override suspend fun findFavicon(host: String): String? =
                    container.data.hostConfigs.find(host)?.favicon

                override suspend fun setFavicon(host: String, fileName: String) {
                    container.data.hostConfigs.setFavicon(host, fileName)
                }
            }
        }
    }

    private fun initNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = getString(R.string.downloads)
            val descriptionText = getString(R.string.downloads_notifications_description)
            val importance = NotificationManager.IMPORTANCE_DEFAULT
            val channel = NotificationChannel(CHANNEL_ID_DOWNLOADS, name, importance)
            channel.description = descriptionText
            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }
}
