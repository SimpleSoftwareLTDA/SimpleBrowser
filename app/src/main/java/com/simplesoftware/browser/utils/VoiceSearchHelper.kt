package com.simplesoftware.browser.utils

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.simplesoftware.browser.R
import com.simplesoftware.browser.databinding.ViewVoiceInputPlateBinding

/**
 * Voice input. From Android 11 the app listens itself and shows [VoiceInputPlateView] over the window;
 * before, the recognizer app shows its own screen. Back (or the cancel button on the plate) cancels it:
 * [backCallback] goes to the screen's back dispatcher, above the other callbacks.
 *
 * Instantiate before the activity reaches [Lifecycle.State.STARTED] so permission and intent result
 * launchers bind to the activity lifecycle.
 *
 * @param showMessage shows a toast of the shell (an icon and one line), at the place of the plate
 */
class VoiceSearchHelper internal constructor(
    private val activity: ComponentActivity,
    private val showMessage: (icon: Int, message: String) -> Unit,
    private val isRecognitionAvailable: () -> Boolean,
    private val createRecognizer: () -> SpeechRecognizerClient,
    private val isFireTv: () -> Boolean,
    private val useDirectRecognizer: Boolean,
    private val openAppSettings: () -> Unit,
) {
    constructor(
        activity: ComponentActivity,
        showMessage: (icon: Int, message: String) -> Unit
    ) : this(
        activity = activity,
        showMessage = showMessage,
        isRecognitionAvailable = { SpeechRecognizer.isRecognitionAvailable(activity) },
        createRecognizer = { AndroidSpeechRecognizerClient(SpeechRecognizer.createSpeechRecognizer(activity)) },
        isFireTv = { Utils.isFireTV(activity) },
        useDirectRecognizer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
        openAppSettings = { openApplicationDetailsSettings(activity) },
    )

    internal interface SpeechRecognizerClient {
        fun setRecognitionListener(listener: RecognitionListener)
        fun startListening(recognizerIntent: Intent)
        fun cancel()
        fun destroy()
    }

    private class AndroidSpeechRecognizerClient(
        private val delegate: SpeechRecognizer
    ) : SpeechRecognizerClient {
        override fun setRecognitionListener(listener: RecognitionListener) = delegate.setRecognitionListener(listener)
        override fun startListening(recognizerIntent: Intent) = delegate.startListening(recognizerIntent)
        override fun cancel() = delegate.cancel()
        override fun destroy() = delegate.destroy()
    }

    private data class PendingRequest(val callback: Callback, val languageModel: String)

    private var speechRecognizer: SpeechRecognizerClient? = null
    private var plateView: VoiceInputPlateView? = null
    private var pendingRequest: PendingRequest? = null
    private var audioFocusRequest: Any? = null
    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { }

    private val requestAudioPermissionLauncher: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val request = pendingRequest ?: return@registerForActivityResult
            if (!isActivityActive()) {
                pendingRequest = null
                return@registerForActivityResult
            }
            if (granted) {
                startDirectRecognition(request)
            } else {
                pendingRequest = null
                if (!activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                    showPermissionSettingsDialog()
                } else {
                    showMessage(R.drawable.ic_voice_search_off, activity.getString(R.string.voice_mic_permission_denied))
                }
            }
        }

    private val speechIntentLauncher: ActivityResultLauncher<Intent> =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val request = pendingRequest ?: return@registerForActivityResult
            pendingRequest = null
            if (!isActivityActive()) return@registerForActivityResult
            if (result.resultCode == Activity.RESULT_OK) {
                val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                request.callback.onResult(matches?.firstOrNull())
            }
        }

    /** Enabled while the plate is shown: cancels the voice input, nothing is reported */
    val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = cancelListening()
    }

    interface Callback {
        /** [text] is null when nothing was recognized */
        fun onResult(text: String?)
    }

    init {
        //the app stops listening when it leaves the screen (keeps Android 12+ mic indicator accurate)
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) cancelListening()
        })
    }

    fun initiateVoiceSearch(
        callback: Callback,
        languageModel: String = RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH
    ) {
        cancelListening()
        val request = PendingRequest(callback, languageModel)
        pendingRequest = request
        if (useDirectRecognizer) {
            startDirectRecognition(request)
        } else {
            val activities = queryIntentActivitiesCompat(activity.packageManager,
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH))
            if (activities.isEmpty()) {
                pendingRequest = null
                showInstallVoiceEnginePrompt(activity)
            } else {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, languageModel)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, activity.getString(R.string.speak))
                }
                try {
                    speechIntentLauncher.launch(intent)
                } catch (_: Exception) {
                    pendingRequest = null
                    showError(R.string.voice_error_generic)
                }
            }
        }
    }

    /** Recognizes speech for [onText]; tells the user when nothing was recognized */
    fun recognize(
        languageModel: String = RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH,
        onText: (String) -> Unit
    ) {
        initiateVoiceSearch(object : Callback {
            override fun onResult(text: String?) {
                if (text == null) {
                    showCanNotRecognize()
                } else {
                    onText(text)
                }
            }
        }, languageModel)
    }

    /** Dictates free-form text (optimized for sentences rather than short search queries) */
    fun dictate(onText: (String) -> Unit) =
        recognize(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM, onText)

    /** The toast for a [Callback.onResult] without text */
    fun showCanNotRecognize() {
        showMessage(R.drawable.ic_voice_search_off, activity.getString(R.string.can_not_recognize))
    }

    /** Cancels any recognition in progress and clears pending permission/intent callbacks */
    fun cancelListening() {
        pendingRequest = null
        stopListening()
    }

    private fun showError(@StringRes messageRes: Int = R.string.error) {
        showMessage(R.drawable.ic_error, activity.getString(messageRes))
    }

    private fun isActivityActive(): Boolean =
        !activity.isFinishing && !activity.isDestroyed && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun showPermissionRationaleDialog() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.voice_mic_permission_title)
            .setMessage(R.string.voice_mic_permission_rationale)
            .setPositiveButton(R.string.allow) { _, _ ->
                if (pendingRequest != null && isActivityActive()) {
                    requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                pendingRequest = null
            }
            .setOnCancelListener {
                pendingRequest = null
            }
            .show()
    }

    private fun showPermissionSettingsDialog() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.voice_mic_permission_title)
            .setMessage(R.string.voice_mic_permission_permanently_denied)
            .setPositiveButton(R.string.open_settings) { _, _ -> openAppSettings() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showInstallVoiceEnginePrompt(activity: Activity) {
        val dialogBuilder = AlertDialog.Builder(activity)
            .setTitle(R.string.app_name)
            .setMessage(R.string.voice_search_not_found)
            .setNeutralButton(android.R.string.ok) { _, _ -> }
        if (!isFireTv()) {
            val appPackageName =
                if (Utils.isTV(activity)) "com.google.android.katniss" else "com.google.android.googlequicksearchbox"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$appPackageName"))
            val activities = queryIntentActivitiesCompat(activity.packageManager, intent)
            if (activities.isNotEmpty()) {
                dialogBuilder.setPositiveButton(R.string.find_in_apps_store) { _, _ ->
                    try {
                        activity.startActivity(intent)
                    } catch (_: Exception) {
                        showError()
                    }
                }
            }
        }
        dialogBuilder.show()
    }

    private fun startDirectRecognition(request: PendingRequest) {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                showPermissionRationaleDialog()
            } else {
                requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            return
        }

        if (!isRecognitionAvailable()) {
            pendingRequest = null
            showInstallVoiceEnginePrompt(activity)
            return
        }

        stopListening()
        val recognizer = try {
            createRecognizer()
        } catch (_: Exception) {
            pendingRequest = null
            showError(R.string.voice_error_generic)
            return
        }
        speechRecognizer = recognizer
        val plate = VoiceInputPlateView(activity, onCancel = ::cancelListening)
        plateView = plate
        recognizer.setRecognitionListener(object : RecognitionListenerAdapter() {
            //a recognizer that was stopped may still report
            private val current get() = speechRecognizer === recognizer

            override fun onBeginningOfSpeech() {
                if (current) plate.onSpeechStarted()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (!current) return
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()
                if (!text.isNullOrEmpty()) plate.resultText = text
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (current) plate.onRmsChanged(rmsdB)
            }

            override fun onEndOfSpeech() {
                if (current) plate.onSpeechEnded()
            }

            override fun onResults(results: Bundle?) {
                if (!current) return
                val callback = pendingRequest?.callback
                pendingRequest = null
                stopListening()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                callback?.onResult(matches?.firstOrNull())
            }

            override fun onError(error: Int) {
                if (!current) return
                val callback = pendingRequest?.callback
                pendingRequest = null
                stopListening()
                val messageRes = errorMessageRes(error)
                if (messageRes == null) {
                    callback?.onResult(null)
                } else {
                    showError(messageRes)
                }
            }
        })
        val speechRecognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, request.languageModel)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        requestAudioFocus()
        try {
            recognizer.startListening(speechRecognizerIntent)
        } catch (_: Exception) {
            pendingRequest = null
            stopListening()
            showError(R.string.voice_error_generic)
            return
        }

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        activity.addContentView(plate, lp)
        backCallback.isEnabled = true
    }

    /** Stops the recognition in progress, if any, abandons audio focus, and hides its plate; nothing is reported */
    private fun stopListening() {
        val recognizer = speechRecognizer
        speechRecognizer = null
        if (recognizer != null) {
            try {
                recognizer.cancel()
            } catch (_: RuntimeException) {
            }
            try {
                recognizer.destroy()
            } catch (_: RuntimeException) {
            }
        }
        abandonAudioFocus()
        plateView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        plateView = null
        backCallback.isEnabled = false
    }

    private fun requestAudioFocus() {
        val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
            audioFocusRequest = request
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            )
            audioFocusRequest = audioFocusChangeListener
        }
    }

    private fun abandonAudioFocus() {
        val token = audioFocusRequest ?: return
        audioFocusRequest = null
        val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioManager.abandonAudioFocusRequest(token as AudioFocusRequest)
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
        }
    }

    companion object {
        /** Maps a [SpeechRecognizer] error code to a user-facing string, or null for no-match/timeout */
        @StringRes
        internal fun errorMessageRes(error: Int): Int? = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
            SpeechRecognizer.ERROR_AUDIO -> R.string.voice_error_audio
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.voice_mic_permission_denied
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> R.string.voice_error_network
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> R.string.voice_error_busy
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> R.string.voice_error_language
            else -> R.string.voice_error_generic
        }

        private fun queryIntentActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }

        private fun openApplicationDetailsSettings(activity: Activity) {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.packageName, null)
            )
            try {
                activity.startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    open class RecognitionListenerAdapter : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
        }

        override fun onBeginningOfSpeech() {
        }

        override fun onRmsChanged(rmsdB: Float) {
        }

        override fun onBufferReceived(buffer: ByteArray?) {
        }

        override fun onEndOfSpeech() {
        }

        override fun onError(error: Int) {
        }

        override fun onResults(results: Bundle?) {
        }

        override fun onPartialResults(partialResults: Bundle?) {
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
        }
    }

    /**
     * The plate of voice input at the bottom center of the window (where toasts show). It waits for speech
     * (a hint, a pulsing ring), hears it (the words recognized so far, a halo that follows the level of the
     * voice), then recognizes it (the mic goes grey, an arc turns around it), and offers a cancel button.
     */
    class VoiceInputPlateView @JvmOverloads constructor(
        context: Context,
        onCancel: () -> Unit = {}
    ) : FrameLayout(context) {
        private enum class State { WAITING, HEARING, PROCESSING }

        private val vb = ViewVoiceInputPlateBinding.inflate(LayoutInflater.from(context), this)
        private val plateMinWidth = resources.getDimensionPixelSize(R.dimen.ds_voice_plate_min_width)
        private val plateMaxWidth = resources.getDimensionPixelSize(R.dimen.ds_voice_plate_max_width)
        private val sideMargin = resources.getDimensionPixelSize(R.dimen.ds_space_screen_x)
        /** The width of the plate that is not the text: its paddings, the mic, cancel button and their margins */
        private val textInset = resources.getDimensionPixelSize(R.dimen.ds_voice_mic_area) +
                resources.getDimensionPixelSize(R.dimen.ds_voice_mic_area_margin) +
                resources.getDimensionPixelSize(R.dimen.ds_voice_text_margin) +
                resources.getDimensionPixelSize(R.dimen.ds_voice_cancel_margin_start) +
                resources.getDimensionPixelSize(R.dimen.ds_voice_cancel_size) +
                resources.getDimensionPixelSize(R.dimen.ds_voice_plate_padding_end)
        private val hintColor = context.themeColor(R.attr.tbColorDsIcon)
        private val textColor = context.themeColor(R.attr.tbColorDsInk)
        private var state = State.WAITING
        private var spin: ObjectAnimator? = null

        /** What was recognized so far */
        var resultText: String = ""
            set(value) {
                field = value
                if (state == State.WAITING) state = State.HEARING
                render()
            }

        init {
            vb.ibCancel.setOnClickListener { onCancel() }
            //edge-to-edge windows draw under system bars, display cutouts and the IME
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                v.updatePadding(left = safe.left, right = safe.right, bottom = maxOf(safe.bottom, ime.bottom))
                insets
            }
            render()
        }

        fun onSpeechStarted() {
            if (state != State.WAITING) return
            state = State.HEARING
            render()
        }

        fun onSpeechEnded() {
            state = State.PROCESSING
            render()
        }

        fun onRmsChanged(rmsdB: Float) {
            if (state != State.HEARING || !areAnimatorsEnabled()) return
            val level = ((rmsdB - RMS_MIN) / (RMS_MAX - RMS_MIN)).coerceIn(0f, 1f)
            val scale = 1f + level * HALO_GROWTH
            vb.vHalo.animate().scaleX(scale).scaleY(scale).setDuration(LEVEL_DURATION).start()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            //560dp wide, up to 720dp for a long phrase, narrower on a narrow screen (inside inset padding)
            val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - 2 * sideMargin
            val minWidth = minOf(plateMinWidth, available).coerceAtLeast(0)
            val maxTextWidth = (minOf(plateMaxWidth, available) - textInset).coerceAtLeast(0)
            if (vb.llPlate.minimumWidth != minWidth) vb.llPlate.minimumWidth = minWidth
            if (vb.tvResults.maxWidth != maxTextWidth) vb.tvResults.maxWidth = maxTextWidth
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            //it is added after the window got its insets
            ViewCompat.requestApplyInsets(this)
        }

        override fun onDetachedFromWindow() {
            spin?.cancel()
            spin = null
            vb.vRing.clearAnimation()
            vb.vHalo.clearAnimation()
            vb.vHalo.animate().cancel()
            super.onDetachedFromWindow()
        }

        private fun render() {
            val animatorsEnabled = areAnimatorsEnabled()
            val listening = state != State.PROCESSING
            vb.ivMic.isActivated = listening
            vb.vHalo.isVisible = listening
            vb.vRing.isVisible = state == State.WAITING
            if (state == State.WAITING) {
                vb.vHalo.alpha = WAITING_HALO_ALPHA
                vb.vHalo.scaleX = WAITING_HALO_SCALE
                vb.vHalo.scaleY = WAITING_HALO_SCALE
                if (animatorsEnabled && vb.vRing.animation == null) {
                    vb.vRing.startAnimation(AnimationUtils.loadAnimation(context, R.anim.infinite_fadeinout_anim))
                    vb.vHalo.startAnimation(AnimationUtils.loadAnimation(context, R.anim.infinite_fadeinout_anim))
                } else if (!animatorsEnabled) {
                    vb.vRing.clearAnimation()
                    vb.vHalo.clearAnimation()
                }
            } else {
                vb.vRing.clearAnimation()
                vb.vHalo.clearAnimation()
                vb.vHalo.alpha = HEARING_HALO_ALPHA
            }

            if (resultText.isEmpty()) {
                vb.tvResults.setText(R.string.speak_now)
                vb.tvResults.setTextColor(hintColor)
            } else {
                vb.tvResults.text = resultText
                vb.tvResults.setTextColor(textColor)
            }

            vb.ivProgress.isVisible = state == State.PROCESSING
            if (state == State.PROCESSING && animatorsEnabled && spin == null) {
                spin = ObjectAnimator.ofFloat(vb.ivProgress, View.ROTATION, 0f, 360f).apply {
                    duration = SPIN_DURATION
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    start()
                }
            } else if (state != State.PROCESSING || !animatorsEnabled) {
                spin?.cancel()
                spin = null
            }
        }

        private fun areAnimatorsEnabled(): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

        companion object {
            //the usual range of SpeechRecognizer levels, in dB
            private const val RMS_MIN = -2f
            private const val RMS_MAX = 10f
            //the halo grows from the 48dp of the mic up to 62dp
            private const val HALO_GROWTH = 14f / 48f
            private const val WAITING_HALO_SCALE = 54f / 48f
            private const val WAITING_HALO_ALPHA = 0.3f
            private const val HEARING_HALO_ALPHA = 0.5f
            private const val LEVEL_DURATION = 100L
            private const val SPIN_DURATION = 1000L
        }
    }
}
