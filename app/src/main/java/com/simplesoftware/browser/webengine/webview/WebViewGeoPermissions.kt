package com.simplesoftware.browser.webengine.webview

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.GeolocationPermissions
import java.util.Locale

/**
 * Answers page geolocation requests one dialog at a time, mirroring [WebViewPagePermissions]:
 * requests arriving while another dialog is shown wait in a FIFO queue. Allowed origins are kept
 * in [granted] for the current browsing mode and passed with `retain = false` so revoking them
 * from site settings or switching between normal and incognito mode leaves no stale WebView grant.
 * Used on the main thread only.
 */
class WebViewGeoPermissions(private val host: Host) {
    interface Host {
        fun hasAndroidPermission(permission: String): Boolean
        /** Asks for Android permissions; the answer goes to [onAndroidPermissionsResult] */
        fun requestAndroidPermissions(permissions: Array<String>)
        /**
         * Shows the dialog asking the user about geolocation access for [origin], calling [onAnswer]
         * with true for Allow.
         * @return a function that closes the dialog without an answer, or null if no dialog could be shown
         */
        fun showDialog(origin: String, onAnswer: (Boolean) -> Unit): (() -> Unit)?
    }

    private class PendingEntry(val origin: String, val callback: GeolocationPermissions.Callback)

    companion object {
        /** Origins allowed geolocation access for the life of the current mode of the process */
        private val granted = HashSet<String>()

        /** Drops the grants when the browser switches between normal and incognito mode */
        internal fun clearGrants() = granted.clear()

        /** Returns the origins with geolocation access belonging to [host] (or its subdomains) */
        internal fun grantedForHost(host: String): Set<String> {
            val normalized = normalizeHost(host) ?: return emptySet()
            return granted.filterTo(HashSet()) { originMatchesHost(it, normalized) }
        }

        /** Revokes all remembered geolocation grants for origins belonging to [host] (or its subdomains) */
        internal fun clearGrantsForHost(host: String): Set<String> {
            val normalized = normalizeHost(host) ?: return emptySet()
            val removed = granted.filterTo(HashSet()) { originMatchesHost(it, normalized) }
            granted.removeAll(removed)
            return removed
        }

        internal fun clearGrantsForTests() = granted.clear()

        private fun normalizeHost(host: String): String? =
            host.trim().trimEnd('.').lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }

        private fun originMatchesHost(origin: String, normalizedHost: String): Boolean {
            val originHost = try {
                Uri.parse(origin).host
            } catch (_: Exception) {
                null
            }?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return false
            return originHost == normalizedHost || originHost.endsWith(".$normalizedHost")
        }
    }

    private val queue = ArrayDeque<PendingEntry>()
    /** The request whose dialog is shown or whose Android permission is asked */
    private var current: PendingEntry? = null
    private var dismissDialog: (() -> Unit)? = null

    fun onRequest(origin: String, callback: GeolocationPermissions.Callback) {
        val entry = PendingEntry(origin, callback)
        if (grantIfRemembered(entry)) return
        queue.addLast(entry)
        if (current == null) showNext()
    }

    fun onHidePrompt() {
        if (current == null) return
        val dismiss = dismissDialog
        dismissDialog = null
        dismiss?.invoke()
        finishCurrent()
    }

    /** Dismisses any active dialog and drops queued requests when the owning WebView is torn down */
    fun clearPending() {
        val dismiss = dismissDialog
        dismissDialog = null
        current = null
        queue.clear()
        dismiss?.invoke()
    }

    fun onAndroidPermissionsResult(permissions: Array<String>, grantResults: IntArray) {
        val entry = current ?: return
        if (dismissDialog != null) return // the dialog is still shown: not the answer for this request
        val permission = Manifest.permission.ACCESS_COARSE_LOCATION
        val i = permissions.indexOf(permission)
        val allow = if (i >= 0 && i < grantResults.size) {
            grantResults[i] == PackageManager.PERMISSION_GRANTED
        } else {
            host.hasAndroidPermission(permission)
        }
        if (allow) {
            grant(entry)
        } else {
            entry.callback.invoke(entry.origin, false, false)
        }
        finishCurrent()
    }

    private fun showNext() {
        while (current == null) {
            val entry = queue.removeFirstOrNull() ?: return
            // the user may have allowed this origin while it waited
            if (grantIfRemembered(entry)) continue
            current = entry
            var answered = false
            val dismiss = host.showDialog(entry.origin) { allow ->
                answered = true
                dismissDialog = null
                onAnswer(entry, allow)
            }
            if (dismiss == null) {
                current = null
                entry.callback.invoke(entry.origin, false, false)
            } else if (!answered) {
                dismissDialog = dismiss
            }
        }
    }

    private fun onAnswer(entry: PendingEntry, allow: Boolean) {
        if (entry !== current) return
        if (!allow) {
            entry.callback.invoke(entry.origin, false, false)
            finishCurrent()
            return
        }
        if (host.hasAndroidPermission(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            grant(entry)
            finishCurrent()
        } else {
            // the request is answered when the Android permission result comes
            host.requestAndroidPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun finishCurrent() {
        current = null
        dismissDialog = null
        showNext()
    }

    private fun grant(entry: PendingEntry) {
        if (entry.origin.isNotEmpty()) {
            granted.add(entry.origin)
        }
        entry.callback.invoke(entry.origin, true, false)
    }

    private fun grantIfRemembered(entry: PendingEntry): Boolean {
        if (entry.origin.isEmpty() || entry.origin !in granted) return false
        if (!host.hasAndroidPermission(Manifest.permission.ACCESS_COARSE_LOCATION)) return false
        entry.callback.invoke(entry.origin, true, false)
        return true
    }
}
