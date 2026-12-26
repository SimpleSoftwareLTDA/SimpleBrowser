package com.simplesoftware.browser.webengine.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs the long press script of the cursor on a small fake page: the element under the point comes from
 * `document.elementFromPoint`, and the point of the view is mapped to CSS pixels of the page.
 */
class LongPressScriptTest {

    /** A fake DOM: `hits` maps "x,y" (CSS pixels, rounded) to the element found there */
    private fun page(
        hits: Map<String, String> = emptyMap(),
        innerWidth: Int = 960,
        innerHeight: Int = 540,
        viewport: String = "{width: $innerWidth, height: $innerHeight, offsetLeft: 0, offsetTop: 0}",
        activeElement: String = "null",
        withElementFromPoint: Boolean = true,
    ): String {
        val entries = hits.entries.joinToString(",") { "'${it.key}': ${it.value}" }
        val fromPoint = if (withElementFromPoint) """
            elementFromPoint: function(x, y) {
              window.queriedPoint = [x, y];
              var hit = hits[Math.round(x) + ',' + Math.round(y)];
              return hit === undefined ? body : hit;
            },""" else ""
        return """
            function element(props) {
              var el = {nodeType: 1, parentElement: null, closest: function(selector) {
                for (var n = el; n; n = n.parentElement) {
                  if (selector === 'a[href]' && n.tagName === 'A' && n.href) return n;
                }
                return null;
              }};
              for (var k in props) el[k] = props[k];
              return el;
            }
            var body = element({tagName: 'BODY'});
            var hits = {$entries};
            var window = {innerWidth: $innerWidth, innerHeight: $innerHeight, visualViewport: $viewport,
                          TVBRO_activeElement: $activeElement};
            var document = {$fromPoint};
        """
    }

    /** Runs the fake page and [body] (an expression) with Node.js and returns what it prints */
    private fun node(page: String, script: String, body: String): String {
        val file = File.createTempFile("long-press", ".js")
        try {
            file.writeText(page + "\nvar __result = " + script + ";\nconsole.log(String(" + body + "));\n")
            val process = ProcessBuilder("node", file.absolutePath).redirectErrorStream(true).start()
            // read the output on another thread, so the timeout also ends a node process that hangs
            val output = StringBuilder()
            val reader = Thread {
                process.inputStream.bufferedReader().use { output.append(it.readText()) }
            }.apply { start() }
            try {
                if (!process.waitFor(60, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    reader.join(5_000)
                    throw AssertionError("node timed out: $output")
                }
                reader.join(5_000)
                val text = output.toString().trim()
                assertEquals("node failed: $text", 0, process.exitValue())
                return text
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally {
            file.delete()
        }
    }

    private fun run(page: String, script: String): String = node(page, script, "__result")

    private fun queriedPoint(page: String, script: String): String =
        node(page, script, "window.queriedPoint ? window.queriedPoint.join(',') : 'none'")

    private val linkA = "element({tagName: 'A', href: 'https://example.com/a'})"
    private val staleLinkB = "element({tagName: 'A', href: 'https://example.com/b'})"

    @Test
    fun usesTheElementUnderTheCursorNotTheStaleOne() {
        // the view is 1920x1080 px for a 960x540 CSS viewport (device pixel ratio 2)
        val page = page(hits = mapOf("100,50" to linkA), activeElement = staleLinkB)
        assertEquals("https://example.com/a", run(page, Scripts.longPressScript(200, 100, 1920, 1080)))
    }

    @Test
    fun staleLinkIsIgnoredWhenTheCursorIsNotOnALink() {
        val page = page(activeElement = staleLinkB)
        assertEquals("null", run(page, Scripts.longPressScript(200, 100, 1920, 1080)))
    }

    @Test
    fun mapsViewPixelsToCssPixelsByTheViewportRatio() {
        val page = page()
        assertEquals("480,270", queriedPoint(page, Scripts.longPressScript(960, 540, 1920, 1080)))
        // device pixel ratio 1
        assertEquals("960,540", queriedPoint(page(innerWidth = 1920, innerHeight = 1080),
            Scripts.longPressScript(960, 540, 1920, 1080)))
    }

    @Test
    fun accountsForPinchZoomThroughTheVisualViewport() {
        // zoomed 2x and panned: the visual viewport shows 480x270 CSS px starting at (100, 40)
        val page = page(viewport = "{width: 480, height: 270, offsetLeft: 100, offsetTop: 40}")
        assertEquals("340,175", queriedPoint(page, Scripts.longPressScript(960, 540, 1920, 1080)))
    }

    @Test
    fun fallsBackToTheLayoutViewportWithoutVisualViewport() {
        val page = page(viewport = "undefined")
        assertEquals("480,270", queriedPoint(page, Scripts.longPressScript(960, 540, 1920, 1080)))
    }

    @Test
    fun findsTheLinkAroundNestedContent() {
        val nested = "element({tagName: 'SPAN', parentElement: element({tagName: 'A', href: 'https://example.com/nested'})})"
        val page = page(hits = mapOf("10,10" to nested))
        assertEquals("https://example.com/nested", run(page, Scripts.longPressScript(20, 20, 1920, 1080)))
    }

    @Test
    fun imageInsideALinkGivesTheLink() {
        val image = "element({tagName: 'IMG', src: 'https://example.com/pic.png'," +
            " parentElement: element({tagName: 'A', href: 'https://example.com/linked'})})"
        val page = page(hits = mapOf("10,10" to image))
        assertEquals("https://example.com/linked", run(page, Scripts.longPressScript(20, 20, 1920, 1080)))
    }

    @Test
    fun imageOrMediaOutsideALinkGivesItsSource() {
        val image = "element({tagName: 'IMG', src: 'https://example.com/pic.png'})"
        assertEquals("https://example.com/pic.png",
            run(page(hits = mapOf("10,10" to image)), Scripts.longPressScript(20, 20, 1920, 1080)))
        val video = "element({tagName: 'VIDEO', currentSrc: 'https://example.com/v.mp4'})"
        assertEquals("https://example.com/v.mp4",
            run(page(hits = mapOf("10,10" to video)), Scripts.longPressScript(20, 20, 1920, 1080)))
    }

    @Test
    fun iframeOutsideALinkIsNotALink() {
        val frame = "element({tagName: 'IFRAME', src: 'https://example.com/embed'})"
        assertEquals("null", run(page(hits = mapOf("10,10" to frame)), Scripts.longPressScript(20, 20, 1920, 1080)))
        val linked = "element({tagName: 'IFRAME', src: 'https://example.com/embed'," +
            " parentElement: element({tagName: 'A', href: 'https://example.com/linked'})})"
        assertEquals("https://example.com/linked",
            run(page(hits = mapOf("10,10" to linked)), Scripts.longPressScript(20, 20, 1920, 1080)))
    }

    @Test
    fun fallsBackToTheRememberedElementWhenTheViewHasNoSize() {
        val page = page(activeElement = staleLinkB)
        assertEquals("https://example.com/b", run(page, Scripts.longPressScript(200, 100, 0, 0)))
        assertEquals("none", queriedPoint(page, Scripts.longPressScript(200, 100, 0, 0)))
    }

    @Test
    fun fallsBackToTheRememberedElementWithoutElementFromPoint() {
        val page = page(activeElement = staleLinkB, withElementFromPoint = false)
        assertEquals("https://example.com/b", run(page, Scripts.longPressScript(200, 100, 1920, 1080)))
    }

    @Test
    fun nothingUnderTheCursorAndNothingRememberedGivesNull() {
        assertEquals("null", run(page(), Scripts.longPressScript(200, 100, 0, 0)))
    }

    @Test
    fun scriptDoesNotReadTheRememberedElementWhenThePointIsUsable() {
        val script = Scripts.longPressScript(1, 2, 3, 4)
        assertTrue(script.contains("document.elementFromPoint(cssX, cssY)"))
        assertTrue(script.contains("var pointX = 1, pointY = 2, viewWidth = 3, viewHeight = 4;"))
    }
}
