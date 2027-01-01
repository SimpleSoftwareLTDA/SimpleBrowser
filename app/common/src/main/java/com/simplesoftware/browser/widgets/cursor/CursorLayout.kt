package com.simplesoftware.browser.widgets.cursor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.annotation.VisibleForTesting
import androidx.core.view.ViewCompat
import androidx.core.view.ViewConfigurationCompat
import androidx.core.view.WindowInsetsCompat
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.utils.DPADNavigationEventsAdapter


/**
 * Created by PDT on 25.08.2016.
 */
class CursorLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null):
    FrameLayout(context, attrs), PointerTarget {
    private companion object {
        /** How long a requested keyboard may take to come up; the keys are left to it meanwhile */
        const val IME_SHOW_TIMEOUT_MS = 1_500L
    }

    var cursorEnabled: Boolean
        get() = !willNotDraw()
        set(value) {
            if (value == cursorEnabled) return
            // the page must not keep a press or a hover whose end can no longer reach the cursor
            if (!value) cursorDrawerDelegate.cancelActiveGestures()
            setWillNotDraw(!value)
        }
    lateinit var cursorDrawerDelegate: CursorDrawerDelegate
    private var isSoftInputRequested = false
    private var softInputRequestTime = 0L
    private val visibleDisplayFrame = Rect()
    @VisibleForTesting
    var rootInsetsProvider: () -> WindowInsetsCompat? = { ViewCompat.getRootWindowInsets(rootView) }

    fun notifySoftInputRequested() {
        isSoftInputRequested = true
        softInputRequestTime = SystemClock.uptimeMillis()
    }

    fun notifySoftInputBlurred() {
        isSoftInputRequested = false
    }

    private fun isSoftwareKeyboardVisible(): Boolean {
        val insets = rootInsetsProvider()
        val imeVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (isSoftInputRequested) {
            if (imeVisible) return true
            //before Android 11 the insets do not tell reliably that the keyboard is hidden
            if (insets == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
            //not up yet
            if (SystemClock.uptimeMillis() - softInputRequestTime < IME_SHOW_TIMEOUT_MS) return true
            //closed (or never opened): the keyboard takes Back and every key while it is up, so this view
            //is not told, and the page keeps the focus
            notifySoftInputBlurred()
            return false
        }
        if (!isAttachedToWindow) {
            return false
        }
        if (insets != null) {
            if (imeVisible) {
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return false
            }
        }
        rootView.getWindowVisibleDisplayFrame(visibleDisplayFrame)
        val screenHeight = rootView.resources.displayMetrics.heightPixels
        val heightDiff = screenHeight - visibleDisplayFrame.bottom
        return heightDiff > screenHeight * 0.15f
    }

    private val inputEventsAdapter = DPADNavigationEventsAdapter(
        onDirection = { x, y -> cursorDrawerDelegate.setDirection(x, y) },
        onKeyEvent = { keyEvent -> cursorDrawerDelegate.dispatchKeyEvent(keyEvent) },
        analogStickNavigationEnabled = { !AppContext.provideConfig().disableMotionAxesDpadNavigation },
        isSoftwareKeyboardVisible = { isSoftwareKeyboardVisible() },
    )

    init {
        init()
    }

    private fun init() {
        if (isInEditMode) {
            return
        }
        setWillNotDraw(false)
        cursorDrawerDelegate = CursorDrawerDelegate(context, this, this)
        cursorDrawerDelegate.init()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (isInEditMode || willNotDraw()) {
            return
        }
        cursorDrawerDelegate.onSizeChanged(w, h, ow, oh)
    }

    override fun setWillNotDraw(willNotDraw: Boolean) {
        inputEventsAdapter.resetState()
        super.setWillNotDraw(willNotDraw)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (AppContext.isDebugBuild()) {
            Log.d("CursorLayout", "dispatchKeyEvent: $event")
        }

        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            notifySoftInputBlurred()
        }

        if (willNotDraw()) return super.dispatchKeyEvent(event)

        if (inputEventsAdapter.dispatchKeyEvent(event)) {
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (AppContext.isDebugBuild()) {
            Log.d("CursorLayout", "dispatchGenericMotionEvent: $event")
        }

        if (willNotDraw()) return super.dispatchGenericMotionEvent(event)

        if (inputEventsAdapter.dispatchGenericMotionEvent(event)) {
            return true
        }

        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchSyntheticTouch(event: MotionEvent): Boolean = dispatchTouchEvent(event)

    /** `super`: the hover and wheel events of the cursor go to the page, not to the D-pad adapter */
    override fun dispatchSyntheticGenericMotion(event: MotionEvent): Boolean =
        super.dispatchGenericMotionEvent(event)

    /** WebView scrolls by the scroll factor of the system for one wheel click */
    override val wheelScrollFactor: Float by lazy(LazyThreadSafetyMode.NONE) {
        ViewConfigurationCompat.getScaledVerticalScrollFactor(ViewConfiguration.get(context), context)
    }

    override fun onDetachedFromWindow() {
        if (::cursorDrawerDelegate.isInitialized) {
            cursorDrawerDelegate.onDetachedFromWindow()
        }
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (isInEditMode || willNotDraw()) {
            return
        }

        cursorDrawerDelegate.dispatchDraw(canvas)
    }
}
