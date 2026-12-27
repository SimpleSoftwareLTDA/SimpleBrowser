package com.simplesoftware.browser.utils

import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.concurrent.atomic.AtomicInteger

private val resultKeys = AtomicInteger()

/**
 * Launches [contract] with [input] and delivers its result once to [onResult].
 * Unlike registerForActivityResult it can be called at any moment of the activity lifecycle;
 * the result is lost if the activity is recreated before it arrives. Unregisters on destroy
 * if no result arrived so the dynamic callback cannot leak.
 * Exceptions of the launch (for example ActivityNotFoundException) are thrown to the caller.
 */
fun <I, O> ComponentActivity.launchForResult(
    contract: ActivityResultContract<I, O>,
    input: I,
    onResult: (O) -> Unit
) {
    var launcher: ActivityResultLauncher<I>? = null
    var cleanedUp = false
    lateinit var destroyObserver: LifecycleEventObserver
    fun cleanup() {
        if (cleanedUp) return
        cleanedUp = true
        lifecycle.removeObserver(destroyObserver)
        launcher?.unregister()
    }
    destroyObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) cleanup()
    }
    launcher = activityResultRegistry.register("tvbro_result_" + resultKeys.incrementAndGet(), contract) { result ->
        cleanup()
        onResult(result)
    }
    lifecycle.addObserver(destroyObserver)
    try {
        launcher.launch(input)
    } catch (e: Exception) {
        cleanup()
        throw e
    }
}
