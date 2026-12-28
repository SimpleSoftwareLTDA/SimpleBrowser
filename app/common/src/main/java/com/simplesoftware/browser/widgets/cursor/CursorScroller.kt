package com.simplesoftware.browser.widgets.cursor

import android.graphics.PointF
import android.view.View

/**
 * Scrolls [surface] when the cursor pushes against an edge of the screen. A mouse scrolls with
 * wheel events (the element under the cursor scrolls, as on a desktop computer). In touch mode this
 * scrolls the view itself, then asks the [customScrollCallback] of the engine, and falls back to
 * mouse wheel events (`ACTION_SCROLL`) through [wheelEmulator] rather than a synthetic touch drag,
 * so holding an arrow key at an edge never looks like a tap on the page or on a video player.
 */
class CursorScroller(
    private val surface: View,
    private val wheelEmulator: MouseEmulator,
) {
    /** The active pointer emulator, kept in sync with [CursorDrawerDelegate.pointerMode] */
    var pointer: PointerEmulator = wheelEmulator
    var customScrollCallback: CursorDrawerDelegate.CustomScrollCallback? = null

    /**
     * @param allowWheelFallback false while the click key is held: dragging must not inject a
     * competing wheel scroll on top of the active gesture
     */
    fun scrollBy(scrollX: Int, scrollY: Int, cursorPosition: PointF, allowWheelFallback: Boolean) {
        if (scrollX == 0 && scrollY == 0) {
            return
        }

        // A mouse scrolls directly with wheel events
        if (pointer.scroll(cursorPosition.x, cursorPosition.y, scrollX.toFloat(), scrollY.toFloat())) {
            return
        }

        if ((scrollX != 0 && surface.canScrollHorizontally(scrollX)) ||
            (scrollY != 0 && surface.canScrollVertically(scrollY))
        ) {
            surface.scrollTo(surface.scrollX + scrollX, surface.scrollY + scrollY)
        } else if (customScrollCallback?.onScroll(scrollX, scrollY) == true) {
            return
        } else if (allowWheelFallback) {
            wheelEmulator.scroll(cursorPosition.x, cursorPosition.y, scrollX.toFloat(), scrollY.toFloat())
        }
    }
}
