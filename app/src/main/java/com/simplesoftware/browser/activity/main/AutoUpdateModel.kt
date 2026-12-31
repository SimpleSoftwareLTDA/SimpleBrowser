package com.simplesoftware.browser.activity.main

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.BuildConfig
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.utils.UpdateChecker
import com.simplesoftware.browser.utils.activemodel.ActiveModel
import com.simplesoftware.browser.utils.launchForResult
import com.simplesoftware.browser.utils.sameDay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.*

class AutoUpdateModel: ActiveModel() {
    val config = AppContext.provideConfig()
    var needToShowUpdateDlgAgain: Boolean = false
    val updateChecker = UpdateChecker(BuildConfig.VERSION_CODE, "geckoExcluded")
    var lastUpdateNotificationTime: Calendar
    var needAutoCheckUpdates: Boolean
        get() = config.autoCheckUpdates && BuildConfig.BUILT_IN_AUTO_UPDATE
        set(value) { config.autoCheckUpdates = value }

    init {
        lastUpdateNotificationTime = if (config.prefs.contains(Config.LAST_UPDATE_USER_NOTIFICATION_TIME_KEY))
            Calendar.getInstance().apply { timeInMillis = config.prefs.getLong(Config.LAST_UPDATE_USER_NOTIFICATION_TIME_KEY, 0) } else
            Calendar.getInstance()
    }

    fun checkUpdate(force: Boolean, onDoneCallback: () -> Unit) = modelScope.launch(Dispatchers.Main) {
        if (updateChecker.versionCheckResult == null || force) {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                try {
                    updateChecker.check("https://raw.githubusercontent.com/SimpleSoftwareLTDA/SimpleBrowser/master/latest_version.json",
                        arrayOf(config.updateChannel))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
        onDoneCallback()
    }

    fun showUpdateDialogIfNeeded(activity: MainActivity, force: Boolean = false) {
        val now = Calendar.getInstance()
        if (lastUpdateNotificationTime.sameDay(now) && !force) {
            return
        }
        if (!updateChecker.hasUpdate()) {
            throw IllegalStateException()
        }
        lastUpdateNotificationTime = now
        config.prefs.edit()
            .putLong(Config.LAST_UPDATE_USER_NOTIFICATION_TIME_KEY, lastUpdateNotificationTime.timeInMillis)
            .apply()

        updateChecker.showUpdateDialog(activity, object : UpdateChecker.DialogCallback {
            override fun download() {
                if (activity.isFinishing) return
                updateChecker.versionCheckResult ?: return

                val canInstallFromOtherSources = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    activity.packageManager.canRequestPackageInstalls()
                } else {
                    @Suppress("DEPRECATION")
                    Settings.Secure.getInt(activity.contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS) == 1
                }

                if (canInstallFromOtherSources) {
                    modelScope.launch(Dispatchers.Main) {
                        updateChecker.downloadUpdate(activity, modelScope)
                    }
                } else {
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.app_name)
                        .setMessage(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                            R.string.turn_on_unknown_sources_for_app else R.string.turn_on_unknown_sources)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val intent = Intent()
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                intent.action = Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
                                intent.data = Uri.parse("package:${BuildConfig.APPLICATION_ID}")
                            } else {
                                intent.action = Settings.ACTION_SECURITY_SETTINGS
                            }
                            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
                            try {
                                activity.launchForResult(ActivityResultContracts.StartActivityForResult(), intent) {
                                    if (needToShowUpdateDlgAgain) {
                                        showUpdateDialogIfNeeded(activity)
                                    }
                                }
                                needToShowUpdateDlgAgain = true
                            } catch (e: Exception) {
                                e.printStackTrace()
                                Toast.makeText(activity, R.string.error, Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ ->  }
                        .show()
                }
            }

            override fun later() {}

            override fun settings() {
                if (!activity.isFinishing) {
                    activity.showSettings(SettingsNavigator.Category.ABOUT)
                }
            }
        }, currentVersionName = BuildConfig.VERSION_NAME)
    }

    fun saveAutoCheckUpdates(need: Boolean) {
        config.autoCheckUpdates = need
    }
}