package com.simplesoftware.browser.webengine.webview

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies generic_injects.js detects standard and rich web editable elements (contenteditable variants,
 * their children, Shadow DOM) for TV virtual keyboard handling.
 */
class GenericInjectsImeTest {
    private fun moduleFile(path: String): File =
        listOf(File(path), File("app", path)).first { it.isFile }

    @Test
    fun richAndStandardEditableElementsTriggerSoftInput() {
        val harness = moduleFile("src/test/resources/generic_injects_ime_test.js")
        val script = moduleFile("src/main/assets/generic_injects.js")
        val process = ProcessBuilder("node", harness.absolutePath, script.absolutePath)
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
