package com.simplesoftware.browser.utils

import android.Manifest
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import com.simplesoftware.browser.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
class VoiceSearchHelperTest {
    private class FakeRecognizer : VoiceSearchHelper.SpeechRecognizerClient {
        var listener: RecognitionListener? = null
        var startedIntent: Intent? = null
        val calls = ArrayList<String>()

        override fun setRecognitionListener(listener: RecognitionListener) {
            this.listener = listener
        }

        override fun startListening(recognizerIntent: Intent) {
            startedIntent = recognizerIntent
            calls += "startListening"
        }

        override fun cancel() {
            calls += "cancel"
        }

        override fun destroy() {
            calls += "destroy"
        }
    }

    private class RationaleActivity : ComponentActivity() {
        var showRationale = false
        override fun shouldShowRequestPermissionRationale(permission: String): Boolean = showRationale
    }

    private fun createActivity(): Pair<org.robolectric.android.controller.ActivityController<RationaleActivity>, RationaleActivity> {
        val controller = Robolectric.buildActivity(RationaleActivity::class.java).create()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        return controller to activity
    }

    @Test
    fun errorMessageResMapsSpeechRecognizerErrors() {
        assertNull(VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_NO_MATCH))
        assertNull(VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals(R.string.voice_error_audio, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_AUDIO))
        assertEquals(R.string.voice_mic_permission_denied, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertEquals(R.string.voice_error_network, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_NETWORK))
        assertEquals(R.string.voice_error_network, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_NETWORK_TIMEOUT))
        assertEquals(R.string.voice_error_busy, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertEquals(R.string.voice_error_busy, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS))
        assertEquals(R.string.voice_error_language, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED))
        assertEquals(R.string.voice_error_language, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
        assertEquals(R.string.voice_error_generic, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_SERVER_DISCONNECTED))
        assertEquals(R.string.voice_error_generic, VoiceSearchHelper.errorMessageRes(SpeechRecognizer.ERROR_CLIENT))
    }

    @Test
    fun directRecognitionOmitsCallingPackageAndSupportsFreeFormDictation() {
        val (controller, activity) = createActivity()
        shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val fake = FakeRecognizer()
        val messages = ArrayList<Pair<Int, String>>()
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { icon, msg -> messages += icon to msg },
            isRecognitionAvailable = { true },
            createRecognizer = { fake },
            isFireTv = { false },
            useDirectRecognizer = true,
            openAppSettings = {}
        )
        controller.start().resume()

        var dictated: String? = null
        helper.dictate { dictated = it }

        val intent = fake.startedIntent!!
        assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        assertFalse(intent.hasExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE))
        assertTrue(helper.backCallback.isEnabled)

        val results = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("hello world")) }
        fake.listener!!.onResults(results)

        assertEquals("hello world", dictated)
        assertFalse(helper.backCallback.isEnabled)
        assertEquals(listOf("startListening", "cancel", "destroy"), fake.calls)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun unavailableRecognizerShowsInstallPromptAndHidesStoreLinkOnFireTv() {
        val (controller, activity) = createActivity()
        shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { _, _ -> },
            isRecognitionAvailable = { false },
            createRecognizer = { FakeRecognizer() },
            isFireTv = { true },
            useDirectRecognizer = true,
            openAppSettings = {}
        )
        controller.start().resume()

        helper.recognize {}

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(ViewGroup.GONE, dialog.getButton(DialogInterface.BUTTON_POSITIVE).visibility)
    }

    @Test
    fun rationaleDialogShownBeforeRequestingPermission() {
        val (controller, activity) = createActivity()
        shadowOf(activity.application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        activity.showRationale = true
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { _, _ -> },
            isRecognitionAvailable = { true },
            createRecognizer = { FakeRecognizer() },
            isFireTv = { false },
            useDirectRecognizer = true,
            openAppSettings = {}
        )
        controller.start().resume()

        helper.recognize {}

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(activity.getString(R.string.voice_mic_permission_title),
            dialog.findViewById<android.widget.TextView>(androidx.appcompat.R.id.alertTitle)?.text?.toString())
        assertEquals(activity.getString(R.string.voice_mic_permission_rationale),
            dialog.findViewById<android.widget.TextView>(android.R.id.message)?.text?.toString())
    }

    @Test
    fun permanentlyDeniedPermissionShowsOpenSettingsDialog() {
        val (controller, activity) = createActivity()
        shadowOf(activity.application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        activity.showRationale = false
        var openedSettings = false
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { _, _ -> },
            isRecognitionAvailable = { true },
            createRecognizer = { FakeRecognizer() },
            isFireTv = { false },
            useDirectRecognizer = true,
            openAppSettings = { openedSettings = true }
        )
        controller.start().resume()

        helper.recognize {}
        // Robolectric routes RequestPermission through Activity.requestPermissions
        val permRequest = shadowOf(activity).lastRequestedPermission
        activity.onRequestPermissionsResult(
            permRequest.requestCode,
            permRequest.requestedPermissions,
            intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED)
        )

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(activity.getString(R.string.voice_mic_permission_permanently_denied),
            dialog.findViewById<android.widget.TextView>(android.R.id.message)?.text?.toString())
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(openedSettings)
    }

    @Test
    fun singlePermissionDenialShowsFeedbackMessage() {
        val (controller, activity) = createActivity()
        shadowOf(activity.application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        activity.showRationale = false
        val messages = ArrayList<String>()
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { _, msg -> messages += msg },
            isRecognitionAvailable = { true },
            createRecognizer = { FakeRecognizer() },
            isFireTv = { false },
            useDirectRecognizer = true,
            openAppSettings = {}
        )
        controller.start().resume()

        helper.recognize {}
        // After first denial, Android sets shouldShowRequestPermissionRationale to true
        activity.showRationale = true
        val permRequest = shadowOf(activity).lastRequestedPermission
        activity.onRequestPermissionsResult(
            permRequest.requestCode,
            permRequest.requestedPermissions,
            intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED)
        )

        assertEquals(listOf(activity.getString(R.string.voice_mic_permission_denied)), messages)
    }

    @Test
    fun preAndroid11IntentOmitsCallingPackageAndDeliversFirstMatch() {
        val (controller, activity) = createActivity()
        val info = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = "com.example.speech"
                name = "SpeechActivity"
            }
        }
        shadowOf(activity.packageManager).addResolveInfoForIntent(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), info
        )
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { _, _ -> },
            isRecognitionAvailable = { true },
            createRecognizer = { FakeRecognizer() },
            isFireTv = { false },
            useDirectRecognizer = false,
            openAppSettings = {}
        )
        controller.start().resume()

        var text: String? = null
        helper.recognize { text = it }
        val started = shadowOf(activity).nextStartedActivityForResult
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, started.intent.action)
        assertFalse(started.intent.hasExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE))
        val data = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("simple browser"))
        shadowOf(activity).receiveResult(started.intent, android.app.Activity.RESULT_OK, data)
        assertEquals("simple browser", text)
    }

    @Test
    fun onStopCancelsActiveRecognizerAndCallsCancelBeforeDestroy() {
        val (controller, activity) = createActivity()
        shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val fake = FakeRecognizer()
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { _, _ -> },
            isRecognitionAvailable = { true },
            createRecognizer = { fake },
            isFireTv = { false },
            useDirectRecognizer = true,
            openAppSettings = {}
        )
        controller.start().resume()

        var gotResult = false
        helper.recognize { gotResult = true }
        assertTrue(helper.backCallback.isEnabled)

        controller.pause().stop()
        assertEquals(Lifecycle.State.CREATED, activity.lifecycle.currentState)
        assertEquals(listOf("startListening", "cancel", "destroy"), fake.calls)
        assertFalse(helper.backCallback.isEnabled)
        assertFalse(gotResult)
    }

    @Test
    fun errorNoMatchCallsCallbackNullAndOtherErrorShowsSpecificMessage() {
        val (controller, activity) = createActivity()
        shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val fakes = ArrayDeque<FakeRecognizer>()
        val messages = ArrayList<String>()
        val helper = VoiceSearchHelper(
            activity = activity,
            showMessage = { _, msg -> messages += msg },
            isRecognitionAvailable = { true },
            createRecognizer = { FakeRecognizer().also(fakes::addLast) },
            isFireTv = { false },
            useDirectRecognizer = true,
            openAppSettings = {}
        )
        controller.start().resume()

        var receivedNull = false
        helper.initiateVoiceSearch(object : VoiceSearchHelper.Callback {
            override fun onResult(text: String?) { receivedNull = text == null }
        })
        fakes.removeFirst().listener!!.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertTrue(receivedNull)

        helper.recognize {}
        fakes.removeFirst().listener!!.onError(SpeechRecognizer.ERROR_AUDIO)
        assertEquals(listOf(activity.getString(R.string.voice_error_audio)), messages)
    }

    @Test
    fun plateCancelButtonTriggersCallbackAndInsetsRespectCutoutAndHorizontalBars() {
        val (controller, activity) = createActivity()
        controller.start().resume()
        var cancelled = false
        val plate = VoiceSearchHelper.VoiceInputPlateView(activity) { cancelled = true }
        plate.findViewById<android.view.View>(R.id.ibCancel).performClick()
        assertTrue(cancelled)

        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(12, 0, 24, 30))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(40, 0, 0, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 120))
            .build()
        ViewCompat.dispatchApplyWindowInsets(plate, insets)
        assertEquals(40, plate.paddingLeft)
        assertEquals(24, plate.paddingRight)
        assertEquals(120, plate.paddingBottom)
    }
}
