package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import androidx.webkit.StartUpLocation
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
class WebViewStartupTest {
    @Test
    fun startRunsOnceWithApplicationContextAndDeferredUiTasks() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val executor = Executor { it.run() }
            var calls = 0
            var receivedContext: Context? = null
            var receivedConfig: WebViewStartUpConfig? = null
            val startup = WebViewStartup(
                starter = { ctx, cfg, receiver ->
                    calls++
                    receivedContext = ctx
                    receivedConfig = cfg
                    receiver.onResult(object : WebViewStartUpResult {
                        override fun getTotalTimeInUiThreadMillis(): Long? = null
                        override fun getMaxTimePerTaskInUiThreadMillis(): Long? = null
                        override fun getUiThreadBlockingStartUpLocations(): List<StartUpLocation>? = null
                        override fun getNonUiThreadBlockingStartUpLocations(): List<StartUpLocation>? = null
                    })
                },
                executorProvider = { executor }
            )

            startup.start(activity)
            startup.start(activity)

            assertEquals(1, calls)
            assertSame(activity.applicationContext, receivedContext)
            assertSame(executor, receivedConfig?.backgroundExecutor)
            assertFalse(receivedConfig!!.shouldRunUiThreadStartUpTasks())
        } finally {
            controller.close()
        }
    }

    @Test
    fun startSwallowsStarterErrorsAndHandlesOutcomeError() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val executor = Executor { it.run() }
            var throwingCalls = 0
            val throwingStartup = WebViewStartup(
                starter = { _, _, _ ->
                    throwingCalls++
                    throw UnsupportedOperationException("WebView startup unsupported")
                },
                executorProvider = { executor }
            )
            throwingStartup.start(activity)
            throwingStartup.start(activity)
            assertEquals(1, throwingCalls)

            var errorReceiverCalled = false
            val errorStartup = WebViewStartup(
                starter = { _, _, receiver: WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> ->
                    errorReceiverCalled = true
                    receiver.onError(WebViewStartupException("failed"))
                },
                executorProvider = { executor }
            )
            errorStartup.start(activity)
            assertEquals(true, errorReceiverCalled)
        } finally {
            controller.close()
        }
    }
}
