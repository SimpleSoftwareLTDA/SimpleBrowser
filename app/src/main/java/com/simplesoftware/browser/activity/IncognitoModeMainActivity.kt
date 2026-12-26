package com.simplesoftware.browser.activity

import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AlertDialog
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.MainActivity

/** Same as [MainActivity], shown while incognito mode is on. The pages keep their data in a WebView profile. */
class IncognitoModeMainActivity: MainActivity() {
    companion object {
        private val TAG = MainActivity::class.java.simpleName
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Log.d(TAG, "onCreate")
        super.onCreate(savedInstanceState)
    }

    override fun onModeReady() {
        if (!isFinishing && !isDestroyed && !config.incognitoModeHintSuppress) {
            showIncognitoModeHintDialog()
        }
    }

    private fun showIncognitoModeHintDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.incognito_mode)
            .setIcon(R.drawable.ic_incognito)
            .setMessage(R.string.incognito_mode_hint)
            .setPositiveButton(android.R.string.ok) { dialog, _ -> dialog.dismiss() }
            .setNeutralButton(R.string.don_t_show_again) { dialog, _ ->
                config.incognitoModeHintSuppress = true
                dialog.dismiss()
            }
            .show()
    }
}
