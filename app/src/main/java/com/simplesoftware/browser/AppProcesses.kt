package com.simplesoftware.browser

import android.app.Application
import android.os.Build
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * The app runs in one process. Android still creates the [Application] in processes of libraries
 * whose name is the package plus a suffix; the app initializes nothing there.
 */
object AppProcesses {
    private const val TAG = "AppProcesses"

    enum class Kind {
        /** The process of the app: the browser, incognito, downloads and home screen channels */
        APP,
        /** A library process whose name is the package plus a suffix. The app initializes nothing there. */
        OTHER
    }

    /**
     * Only a process named after the package with a suffix is [Kind.OTHER]. A name that could not be
     * read (empty) or that is not of the package (unit tests) is taken for the app, so that the app is
     * never left uninitialized.
     */
    fun kindOf(processName: String, packageName: String): Kind =
        if (processName.startsWith("$packageName:")) Kind.OTHER else Kind.APP

    fun currentKind(app: Application): Kind = kindOf(currentName(app), app.packageName)

    /** The name of this process; "" if it can not be read */
    private fun currentName(app: Application): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return Application.getProcessName() ?: ""
        return try {
            File("/proc/self/cmdline").readText().trimEnd(Char(0))
        } catch (e: IOException) {
            Log.e(TAG, "Can not read the process name of ${app.packageName}", e)
            ""
        }
    }
}
