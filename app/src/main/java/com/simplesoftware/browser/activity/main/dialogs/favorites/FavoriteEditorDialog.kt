package com.simplesoftware.browser.activity.main.dialogs.favorites

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import com.simplesoftware.browser.R
import com.simplesoftware.browser.databinding.DialogNewFavoriteItemBinding
import com.simplesoftware.browser.model.FavoriteItem

/**
 * Dialog to create or edit a home page bookmark, using the app's AlertDialog design-system overlay.
 * Fields start visible and editable; invalid URLs are rejected without closing the dialog or mutating [item].
 */
class FavoriteEditorDialog(
    private val context: Context,
    private val callback: Callback,
    private val item: FavoriteItem
) {
    interface Callback {
        fun onDone(item: FavoriteItem)
    }

    private var dialog: AlertDialog? = null

    fun show(): AlertDialog {
        val vb = DialogNewFavoriteItemBinding.inflate(LayoutInflater.from(context))
        val isNew = item.id == 0L
        vb.etTitle.setText(item.title ?: "")
        vb.etUrl.setText(item.url ?: "")

        val alert = AlertDialog.Builder(context)
            .setTitle(if (isNew) R.string.new_bookmark else R.string.edit)
            .setView(vb.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()

        vb.etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                trySubmit(vb, alert)
                true
            } else false
        }

        alert.show()
        alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            trySubmit(vb, alert)
        }
        val initialFocus = if (vb.etTitle.text.isNullOrBlank()) vb.etTitle else vb.etUrl
        initialFocus.requestFocus()
        initialFocus.setSelection(initialFocus.length())

        dialog = alert
        return alert
    }

    private fun trySubmit(vb: DialogNewFavoriteItemBinding, alert: AlertDialog) {
        val normalizedUrl = normalizeUrl(vb.etUrl.text?.toString() ?: "")
        if (normalizedUrl == null) {
            vb.etUrl.error = context.getString(R.string.home_invalid_url)
            vb.etUrl.requestFocus()
            return
        }
        val title = vb.etTitle.text?.toString()?.trim()?.ifEmpty { null }
            ?: Uri.parse(normalizedUrl).host?.removePrefix("www.")
            ?: normalizedUrl
        item.title = title
        item.url = normalizedUrl
        callback.onDone(item)
        alert.dismiss()
    }

    companion object {
        private val SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://.*$")
        private val HOST_PORT_REGEX = Regex("^[A-Za-z0-9.-]+:\\d+([/?#].*)?$")

        /**
         * Normalizes and validates a bookmark URL typed by the user.
         * Adds `https://` when no scheme is present; returns null when empty, using a non-http(s) scheme,
         * or lacking a valid host.
         */
        internal fun normalizeUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            if (!SCHEME_REGEX.matches(trimmed) &&
                trimmed.substringBefore('/').substringBefore('?').substringBefore('#').contains(':') &&
                !HOST_PORT_REGEX.matches(trimmed)
            ) {
                return null
            }
            val candidate = if (SCHEME_REGEX.matches(trimmed)) trimmed else "https://$trimmed"
            val uri = Uri.parse(candidate)
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host ?: return null
            if (host.isBlank()) return null
            return candidate
        }
    }
}
