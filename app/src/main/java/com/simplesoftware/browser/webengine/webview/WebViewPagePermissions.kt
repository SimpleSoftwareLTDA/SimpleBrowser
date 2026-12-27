package com.simplesoftware.browser.webengine.webview

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.PermissionRequest
import java.util.Locale

/**
 * Answers the requests of pages for the camera and the microphone ([SUPPORTED_RESOURCES]; the protected
 * media id is answered by [WebViewEx] itself), one dialog at a time: requests that come while the dialog of
 * another one is shown wait in a queue. Unsupported resources are denied without asking. WebView remembers
 * no answer, and pages often ask more than once (each `getUserMedia` call is a request), so the resources
 * the user allowed to an origin are kept in [granted] until the process ends, the mode changes, or the user
 * revokes them, and later requests of that origin for them are granted without asking.
 * Used on the main thread only.
 */
class WebViewPagePermissions(private val host: Host) {
    interface Host {
        fun hasAndroidPermission(permission: String): Boolean
        /** Asks for Android permissions; the answer goes to [onAndroidPermissionsResult] */
        fun requestAndroidPermissions(permissions: Array<String>)
        /**
         * Shows the dialog asking the user about [resources] requested by [origin], calling [onAnswer] with
         * true for Allow.
         * @return a function that closes the dialog without an answer, or null if no dialog could be shown
         */
        fun showDialog(origin: String, resources: Array<String>, onAnswer: (Boolean) -> Unit): (() -> Unit)?
    }

    private class PendingEntry(val request: PermissionRequest, val resources: Array<String>)

    companion object {
        private val SUPPORTED_RESOURCES = setOf(
            PermissionRequest.RESOURCE_AUDIO_CAPTURE,
            PermissionRequest.RESOURCE_VIDEO_CAPTURE
        )

        /** The resources the user allowed, by origin; for the life of the current mode of the process */
        private val granted = HashMap<String, MutableSet<String>>()

        /** Drops the grants when the browser switches between normal and incognito mode */
        internal fun clearGrants() = granted.clear()

        /** Returns the supported resources currently allowed for origins belonging to [host] (or its subdomains) */
        internal fun grantedResourcesForHost(host: String): Set<String> {
            val normalized = normalizeHost(host) ?: return emptySet()
            val result = HashSet<String>()
            for ((origin, resources) in granted) {
                if (originMatchesHost(origin, normalized)) {
                    result.addAll(resources)
                }
            }
            return result
        }

        /** Revokes all remembered grants for origins belonging to [host] (or its subdomains) */
        internal fun clearGrantsForHost(host: String) {
            val normalized = normalizeHost(host) ?: return
            granted.keys.removeAll { originMatchesHost(it, normalized) }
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

        private fun androidPermissionOf(resource: String): String? = when (resource) {
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
            else -> null
        }

        private fun supportedResourcesOf(request: PermissionRequest): Array<String> =
            request.resources.filter { it in SUPPORTED_RESOURCES }.distinct().toTypedArray()
    }

    private val queue = ArrayDeque<PendingEntry>()
    /** The request whose dialog is shown or whose Android permissions are asked */
    private var current: PendingEntry? = null
    private var dismissDialog: (() -> Unit)? = null

    fun onRequest(request: PermissionRequest) {
        val supported = supportedResourcesOf(request)
        if (supported.isEmpty()) {
            request.deny()
            return
        }
        val entry = PendingEntry(request, supported)
        if (grantIfRemembered(entry)) return
        queue.addLast(entry)
        if (current == null) showNext()
    }

    fun onRequestCanceled(request: PermissionRequest) {
        if (request === current?.request) {
            dismissDialog?.invoke()
            finishCurrent()
        } else {
            queue.removeAll { it.request === request }
        }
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
        val resources = entry.resources.filter { resource ->
            val permission = androidPermissionOf(resource) ?: return@filter false
            val i = permissions.indexOf(permission)
            if (i >= 0 && i < grantResults.size) grantResults[i] == PackageManager.PERMISSION_GRANTED
            else host.hasAndroidPermission(permission)
        }
        if (resources.isEmpty()) {
            entry.request.deny()
        } else {
            grant(entry.request, resources.toTypedArray())
        }
        finishCurrent()
    }

    private fun showNext() {
        while (current == null) {
            val entry = queue.removeFirstOrNull() ?: return
            // the user may have allowed what it asks while it waited
            if (grantIfRemembered(entry)) continue
            current = entry
            var answered = false
            val origin = entry.request.origin?.toString().orEmpty()
            val dismiss = host.showDialog(origin, entry.resources) { allow ->
                answered = true
                dismissDialog = null
                onAnswer(entry, allow)
            }
            if (dismiss == null) {
                current = null
                entry.request.deny()
            } else if (!answered) {
                dismissDialog = dismiss
            }
        }
    }

    private fun onAnswer(entry: PendingEntry, allow: Boolean) {
        if (entry !== current) return
        if (!allow) {
            entry.request.deny()
            finishCurrent()
            return
        }
        val needed = missingAndroidPermissions(entry.resources)
        if (needed.isEmpty()) {
            grant(entry.request, entry.resources)
            finishCurrent()
        } else {
            // the request is answered when the Android permissions result comes
            host.requestAndroidPermissions(needed.toTypedArray())
        }
    }

    private fun finishCurrent() {
        current = null
        dismissDialog = null
        showNext()
    }

    private fun grant(request: PermissionRequest, resources: Array<String>) {
        val originKey = request.origin?.toString()
        if (!originKey.isNullOrEmpty()) {
            granted.getOrPut(originKey) { HashSet() }.addAll(resources)
        }
        request.grant(resources)
    }

    private fun grantIfRemembered(entry: PendingEntry): Boolean {
        val originKey = entry.request.origin?.toString() ?: return false
        val remembered = granted[originKey] ?: return false
        if (!remembered.containsAll(entry.resources.asList())) return false
        if (missingAndroidPermissions(entry.resources).isNotEmpty()) return false
        entry.request.grant(entry.resources)
        return true
    }

    private fun missingAndroidPermissions(resources: Array<String>): List<String> =
        resources.mapNotNull { androidPermissionOf(it) }.distinct().filter { !host.hasAndroidPermission(it) }
}
