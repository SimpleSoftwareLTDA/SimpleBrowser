package com.simplesoftware.browser.utils

import android.os.Trace

/**
 * Wraps a synchronous block in an [android.os.Trace] section for Perfetto captures.
 * Never hold a section across a coroutine suspension point.
 */
internal inline fun <T> traceSection(name: String, crossinline block: () -> T): T {
    Trace.beginSection(name)
    try {
        return block()
    } finally {
        Trace.endSection()
    }
}
