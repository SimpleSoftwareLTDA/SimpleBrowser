package com.simplesoftware.browser

import android.content.Context
import android.os.Build
import com.simplesoftware.browser.activity.main.UiMode
import com.simplesoftware.browser.activity.main.UiModeSelector
import com.simplesoftware.browser.adblock.psl.PublicSuffixList
import com.simplesoftware.browser.browser.TabFilesStore
import com.simplesoftware.browser.browser.adblock.AdBlockService
import com.simplesoftware.browser.data.DataRepositories
import com.simplesoftware.browser.service.downloads.DownloadServiceClient
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.stats.UsageContext
import com.simplesoftware.browser.stats.UsageStats
import com.simplesoftware.browser.stats.UsageStatsSender
import com.simplesoftware.browser.utils.SerialWriteQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import java.net.URL

/**
 * Application-wide objects that live as long as the process.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /** For work that must not be cancelled when an activity or a model is destroyed */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Tabs database and files writes */
    val tabWrites = SerialWriteQueue(appScope)

    /** Commands to the download service of this process */
    val downloadService by lazy { DownloadServiceClient(appContext) }

    /** Engine states and thumbnails of tabs */
    val tabFiles by lazy { TabFilesStore(appContext.filesDir, appContext.cacheDir) }

    /** The ad blocker of the app (started by SimpleBrowser) */
    val adBlock by lazy {
        AdBlockService(File(appContext.filesDir, "adblock"), appScope, AppContext.provideConfig(), {
            PublicSuffixList.load(appContext.assets.open("adblock/psl.txt").use { it.readBytes() })
        })
    }

    /** What the user agreed to tell about the use of the app (off by default, never in the `foss` build) */
    val usageStats by lazy {
        UsageStats(
            available = BuildConfig.USAGE_STATS,
            token = BuildConfig.POSTHOG_TOKEN,
            scope = appScope,
            prefsProvider = { appContext.getSharedPreferences(UsageStats.PREFS_NAME, Context.MODE_PRIVATE) },
            isIncognito = { AppContext.provideConfig().incognitoMode },
            usageContext = {
                val uiMode = UiModeSelector.select(appContext, AppContext.provideConfig().interfaceMode)
                UsageContext(BuildConfig.VERSION_NAME, BuildConfig.FLAVOR, BuildConfig.DEBUG,
                    if (uiMode == UiMode.TV) "tv" else "phone", Build.VERSION.SDK_INT)
            },
            send = UsageStatsSender(URL(UsageStatsSender.POSTHOG_URL), BuildConfig.VERSION_NAME)::send
        )
    }

    private val createdDatabase by lazy { AppDatabase.create(appContext) }

    /** Opened (and migrated) on the first use */
    val database: AppDatabase
        get() = AppDatabase.instanceForTests ?: createdDatabase

    private var repositories: DataRepositories? = null

    /** Repositories of [database] (made again if the database is replaced, that is in tests) */
    val data: DataRepositories
        get() = synchronized(this) {
            val database = database
            repositories?.takeIf { it.database === database } ?: DataRepositories(database).also { repositories = it }
        }
}
