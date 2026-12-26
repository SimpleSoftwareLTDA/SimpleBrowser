package com.simplesoftware.browser.webengine.webview

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * generic_injects.js lets embedded video iframes go fullscreen (allowfullscreen, and fullscreen and autoplay
 * in allow), also for iframes inserted later. The script runs in Node.js against a small DOM in
 * src/test/resources/generic_injects_iframe_fullscreen_test.js.
 */
class GenericInjectsVideoIframeFullscreenTest {
    private fun moduleFile(path: String): File =
        listOf(File(path), File("app", path)).first { it.isFile }

    @Test
    fun videoIframesGetFullscreenPermission() {
        val harness = moduleFile("src/test/resources/generic_injects_iframe_fullscreen_test.js")
        val script = moduleFile("src/main/assets/generic_injects.js")
        val process = ProcessBuilder("node", harness.absolutePath, script.absolutePath)
            .redirectErrorStream(true)
            .start()
        // read the output on another thread, so the timeout also ends a node process that hangs
        val output = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader().use { output.append(it.readText()) }
        }.apply { start() }
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            reader.join(5_000)
            throw AssertionError("node timed out: $output")
        }
        reader.join(5_000)
        assertEquals(output.toString(), 0, process.exitValue())
        assertTrue(output.toString(), output.toString().contains("OK "))
    }
}
