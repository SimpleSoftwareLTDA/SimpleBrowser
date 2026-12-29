package com.simplesoftware.browser.webengine.webview

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies zero-waste invariants in the injected WebView JavaScript assets using Node.js.
 */
class JsWebViewOptTest {
    private fun moduleDir(path: String): File =
        listOf(File(path), File("app", path)).first { it.isDirectory }

    private fun moduleFile(path: String): File =
        listOf(File(path), File("app", path)).first { it.isFile }

    @Test
    fun webViewAssetsSatisfyZeroWasteInvariants() {
        val harness = moduleFile("src/test/resources/js_webview_opt_test.js")
        val assets = moduleDir("src/main/assets")
        val process = ProcessBuilder("node", harness.absolutePath, assets.absolutePath)
            .redirectErrorStream(true)
            .start()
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
