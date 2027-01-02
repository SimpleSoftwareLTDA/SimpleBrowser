package com.simplesoftware.browser.stats

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class UsageStatsTest {
    private val prefs: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("usage_stats_test", Context.MODE_PRIVATE)
    private val sent = ArrayList<JSONObject>()
    private var incognito = false
    private var offline = false
    private var day = 1L

    private fun stats(available: Boolean = true) = UsageStats(
        available, "phc_test", CoroutineScope(Dispatchers.Unconfined), { prefs }, { incognito },
        { UsageContext("1.0", "generic", false, "tv", 34) },
        { if (offline) throw IOException() else sent += JSONObject(String(it)) },
        { day }, Dispatchers.Unconfined
    )

    private fun JSONObject.keySet() = keys().asSequence().toSet()

    @Test
    fun nothingIsSentOrStoredBeforeTheNoticeIsAnswered() {
        val stats = stats()
        assertTrue(stats.noticeNeeded)
        assertFalse(stats.enabled)
        UsageEvent.entries.forEach(stats::record)
        assertTrue(sent.isEmpty())
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun refusingTheNoticeIsRemembered() {
        stats().enabled = false
        val stats = stats()
        assertFalse(stats.noticeNeeded)
        assertFalse(stats.enabled)
        UsageEvent.entries.forEach(stats::record)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun anEventCarriesOnlyWhatThePolicyLists() {
        val stats = stats()
        stats.enabled = true
        UsageEvent.entries.forEach(stats::record)
        assertEquals(listOf("app_opened", "video_played", "download_started", "voice_search_used"),
            sent.map { it.getString("event") })
        for (event in sent) {
            assertEquals(setOf("api_key", "event", "distinct_id", "properties"), event.keySet())
            val properties = event.getJSONObject("properties")
            assertEquals(setOf("app_version", "build", "debug", "interface", "android_api",
                "\$process_person_profile", "\$geoip_disable"), properties.keySet())
            assertFalse(properties.getBoolean("\$process_person_profile"))
            assertTrue(properties.getBoolean("\$geoip_disable"))
        }
        assertEquals(1, sent.map { it.getString("distinct_id") }.toSet().size)
    }

    @Test
    fun nothingIsSentInIncognitoMode() {
        val stats = stats()
        stats.enabled = true
        incognito = true
        UsageEvent.entries.forEach(stats::record)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun turningOffDeletesTheIdAndTurningOnMakesANewOne() {
        val stats = stats()
        stats.enabled = true
        stats.record(UsageEvent.APP_OPENED)
        assertFalse(stats.noticeNeeded)
        stats.enabled = false
        assertEquals(setOf("off"), prefs.all.keys)
        assertFalse(stats.noticeNeeded)
        stats.record(UsageEvent.VIDEO_PLAYED)
        assertEquals(1, sent.size)
        stats.enabled = true
        stats.record(UsageEvent.VIDEO_PLAYED)
        assertNotEquals(sent[0].getString("distinct_id"), sent[1].getString("distinct_id"))
    }

    @Test
    fun theOpeningIsToldOnceADayAndAgainWhenItFailed() {
        val stats = stats()
        stats.enabled = true
        offline = true
        stats.record(UsageEvent.APP_OPENED)
        offline = false
        repeat(3) { stats.record(UsageEvent.APP_OPENED) }
        assertEquals(1, sent.size)
        day++
        stats.record(UsageEvent.APP_OPENED)
        assertEquals(2, sent.size)
    }

    @Test
    fun aBuildWithoutStatisticsNeverSends() {
        prefs.edit().putString("id", "left by another build").commit()
        val stats = stats(available = false)
        assertFalse(stats.noticeNeeded)
        stats.enabled = true
        assertFalse(stats.enabled)
        UsageEvent.entries.forEach(stats::record)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun theIdIsLeftOutOfBackups() {
        val sensitive = listOf(
            "sharedpref" to "${UsageStats.PREFS_NAME}.xml",
            "sharedpref" to "credentials.xml",
            "database" to "main.db",
            "root" to "app_webview"
        )
        val sections = listOf(
            "backup_rules" to parseXml("src/main/res/xml/backup_rules.xml"),
        ) + childElements(parseXml("src/main/res/xml/data_extraction_rules.xml"))
            .filter { it.tagName == "cloud-backup" || it.tagName == "device-transfer" }
            .map { "data_extraction_rules/${it.tagName}" to it }
        assertEquals(3, sections.size)

        for ((label, section) in sections) {
            val entries = childElements(section)
            val includes = entries.filter { it.tagName == "include" }
            val excludes = entries.filter { it.tagName == "exclude" }
            if (includes.isNotEmpty()) {
                for ((domain, path) in sensitive) {
                    val included = includes.any { it.matchesPath(domain, path) }
                    val excluded = excludes.any { it.matchesPath(domain, path) }
                    assertFalse("$label must not back up $domain:$path", included && !excluded)
                }
            } else {
                val excluded = excludes.any { it.matchesPath("sharedpref", "${UsageStats.PREFS_NAME}.xml") }
                assertTrue("$label must exclude sharedpref:${UsageStats.PREFS_NAME}.xml", excluded)
            }
        }
    }

    private fun parseXml(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path)).documentElement

    private fun childElements(parent: Element): List<Element> =
        (0 until parent.childNodes.length).map { parent.childNodes.item(it) }.filterIsInstance<Element>()

    private fun Element.matchesPath(domain: String, targetPath: String): Boolean {
        if (getAttribute("domain") != domain) return false
        val rulePath = getAttribute("path")
        return rulePath.isEmpty() || rulePath == "." || rulePath == targetPath
    }

    @Test
    fun thePolicyInTheAppIsTheOneOfTheRepository() {
        assertEquals(File("../PRIVACY.md").readText(), File("src/main/assets/notices/PRIVACY.md").readText())
    }

    /** What leaves the device, read from the socket */
    @Test
    fun theRequestDoesNotTellTheDevice() {
        val (request, error) = exchange("HTTP/1.1 200 OK")
        assertEquals(null, error)
        assertTrue(request, request.startsWith("POST /i/v0/e/ "))
        assertTrue(request, request.contains("User-Agent: SimpleBrowser/1.0\r\n"))
        assertTrue(request, request.endsWith("{}"))
        assertFalse(request, request.contains("Dalvik") || request.contains("Cookie", ignoreCase = true))
    }

    @Test
    fun aRefusedRequestFails() {
        assertTrue(exchange("HTTP/1.1 401 Unauthorized").second is IOException)
    }

    private fun exchange(status: String): Pair<String, Exception?> = ServerSocket(0).use { server ->
        var request = ""
        val answer = thread {
            server.accept().use { socket ->
                val text = StringBuilder()
                val input = socket.getInputStream()
                while (!text.endsWith("{}")) text.append(input.read().also { check(it >= 0) }.toChar())
                request = text.toString()
                socket.getOutputStream().write("$status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }
        }
        val error = try {
            UsageStatsSender(URL("http://127.0.0.1:${server.localPort}/i/v0/e/"), "1.0").send("{}".toByteArray())
            null
        } catch (e: IOException) {
            e
        }
        answer.join(5_000)
        request to error
    }
}
