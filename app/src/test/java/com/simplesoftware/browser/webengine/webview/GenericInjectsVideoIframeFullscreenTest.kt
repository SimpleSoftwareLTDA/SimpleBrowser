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
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertTrue("node timed out: $output", process.waitFor(60, TimeUnit.SECONDS))
        assertEquals(output, 0, process.exitValue())
        assertTrue(output, output.contains("OK "))
    }
}
