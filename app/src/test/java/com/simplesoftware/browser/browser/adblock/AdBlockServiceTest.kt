package com.simplesoftware.browser.browser.adblock

import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.adblock.MatchResult
import com.simplesoftware.browser.adblock.ResourceType
import com.simplesoftware.browser.adblock.psl.PublicSuffixList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class AdBlockServiceTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** A server of lists: the content of each url, or a failure */
    class FakeFetcher : ListFetcher {
        val lists = HashMap<String, String>()
        val failing = HashSet<String>()
        val fetched = ArrayList<String>()

        override fun fetch(url: String, etag: String?, lastModified: String?, destination: File): ListFetcher.Result {
            fetched += url
            if (url in failing) throw IOException("offline")
            val content = lists[url] ?: throw IOException("404")
            val tag = content.hashCode().toString()
            if (etag == tag) return ListFetcher.Result.NotModified
            destination.writeText(content)
            return ListFetcher.Result.Downloaded(tag, null)
        }
    }

    private val easyList = FilterListCatalog.find(FilterListCatalog.EASYLIST)!!.url
    private val easyPrivacy = FilterListCatalog.find(FilterListCatalog.EASYPRIVACY)!!.url
    private val fetcher = FakeFetcher()
    private var time = 1_000_000_000_000L
    private lateinit var dir: File
    private lateinit var scope: CoroutineScope
    private val psl by lazy {
        PublicSuffixList.load(RuntimeEnvironment.getApplication().assets.open("adblock/psl.txt").use { it.readBytes() })
    }

    @Before
    fun setUp() {
        dir = File(temp.root, "adblock")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fetcher.lists[easyList] = "[Adblock Plus 2.0]\n! Title: EasyList\n! Expires: 4 days\n||ads.example.net^\n##.ad\n"
        fetcher.lists[easyPrivacy] = "! Title: EasyPrivacy\n||tracker.example.org^\$third-party\n"
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun service(language: String = "en") = AdBlockService(dir, scope, AppContext.provideConfig(), { psl }, fetcher,
        { time }, language)

    private fun AdBlockService.blocks(url: String, page: String = "https://example.com/"): Boolean {
        val e = engine ?: return false
        return e.match(url, url.substringAfter("://").substringBefore('/'), page,
            page.substringAfter("://").substringBefore('/'), ResourceType.SCRIPT) == MatchResult.BLOCK
    }

    private fun started(language: String = "en") = service(language).also { runBlocking { it.initialize() } }

    private fun listFile(id: String) = File(dir, "${AdBlockService.LISTS_DIR}/$id.txt.gz")

    private fun tmpFiles() = File(dir, AdBlockService.LISTS_DIR)
        .listFiles { f -> f.name.endsWith(".tmp") }
        .orEmpty()
        .toList()

    @Test
    fun firstStartDownloadsTheDefaultListsAndBuildsTheEngine() = runBlocking {
        val s = started()
        assertNull(s.engine)
        assertTrue(s.update(force = false))
        assertEquals(setOf(easyList, easyPrivacy), fetcher.fetched.toSet())
        assertTrue(s.blocks("https://ads.example.net/a.js"))
        assertTrue(s.blocks("https://tracker.example.org/t.js"))
        assertTrue(File(dir, AdBlockService.ENGINE_FILE).exists())
        assertTrue(listFile(FilterListCatalog.EASYLIST).exists())
        assertFalse(File(dir, "${AdBlockService.LISTS_DIR}/${FilterListCatalog.EASYLIST}.txt").exists())
        assertTrue(tmpFiles().isEmpty())
        val status = s.status.value
        assertEquals(time, status.lastUpdate)
        assertEquals(2, status.filters)
        assertEquals(1, status.lists.first { it.id == FilterListCatalog.EASYLIST }.filters)
        assertFalse(status.updating)
    }

    @Test
    fun downloadedListsAreStoredAsValidSmallerGzip() = runBlocking {
        val content = buildString {
            append("[Adblock Plus 2.0]\n! Title: EasyList\n! Expires: 4 days\n")
            repeat(200) { i -> append("||ads-$i.example.net/static/banner/script.js^\$third-party\n") }
        }
        fetcher.lists[easyList] = content
        val s = started()
        assertTrue(s.update(force = false))

        val gzFile = listFile(FilterListCatalog.EASYLIST)
        assertTrue(gzFile.exists())
        assertFalse(File(dir, "${AdBlockService.LISTS_DIR}/${FilterListCatalog.EASYLIST}.txt").exists())
        assertTrue(tmpFiles().isEmpty())
        assertTrue("Expected gzip (${gzFile.length()} B) < raw (${content.toByteArray().size} B)",
            gzFile.length() < content.toByteArray().size)
        val roundTripped = gzFile.inputStream().use { raw ->
            GZIPInputStream(raw).bufferedReader().use { it.readText() }
        }
        assertEquals(content, roundTripped)
        assertTrue(s.blocks("https://ads-199.example.net/static/banner/script.js"))
    }

    @Test
    fun staleTempFilesAreCleanedUpOnUpdate() = runBlocking {
        val listsDir = File(dir, AdBlockService.LISTS_DIR).apply { mkdirs() }
        val staleRaw = File(listsDir, "easylist.txt.tmp").apply { writeText("partial") }
        val staleGz = File(listsDir, "easylist.txt.gz.tmp").apply { writeText("partial") }
        val s = started()
        assertTrue(s.update(force = false))
        assertFalse(staleRaw.exists())
        assertFalse(staleGz.exists())
        assertTrue(listFile(FilterListCatalog.EASYLIST).exists())
        assertTrue(tmpFiles().isEmpty())
    }

    @Test
    fun regionalListOfTheLanguageIsOnByDefault() = runBlocking {
        val s = started(language = "ru")
        assertTrue(s.status.value.lists.first { it.id == "ruadlist" }.enabled)
        assertFalse(started(language = "en").status.value.lists.first { it.id == "ruadlist" }.enabled)
    }

    @Test
    fun aFailedUpdateKeepsTheListItsDateAndTheEngine() = runBlocking {
        val s = started()
        s.update(force = false)
        val engine = s.engine
        val updated = s.status.value.lastUpdate
        time += 5 * 24 * 3600_000L
        fetcher.failing += easyList
        assertFalse(s.update(force = false))
        assertSame(engine, s.engine)
        assertTrue(s.blocks("https://ads.example.net/a.js"))
        val list = s.status.value.lists.first { it.id == FilterListCatalog.EASYLIST }
        assertEquals(updated, list.lastUpdate)
        assertTrue(list.failed)
    }

    @Test
    fun aFailedDownloadIsTriedAgainLater() = runBlocking {
        fetcher.failing += easyList
        val s = started()
        s.update(force = false)
        fetcher.fetched.clear()
        s.update(force = false)
        assertFalse(easyList in fetcher.fetched)
        time += 3600_000L
        fetcher.failing.clear()
        assertTrue(s.update(force = false))
        assertTrue(easyList in fetcher.fetched)
        assertTrue(s.blocks("https://ads.example.net/a.js"))
    }

    @Test
    fun listsAreNotDownloadedBeforeTheyExpire() = runBlocking {
        val s = started()
        s.update(force = false)
        fetcher.fetched.clear()
        time += 24 * 3600_000L
        s.update(force = false)
        assertTrue(fetcher.fetched.isEmpty())
        time += 3 * 24 * 3600_000L
        s.update(force = false)
        assertTrue(easyList in fetcher.fetched)
    }

    @Test
    fun anUnchangedListKeepsTheEngine() = runBlocking {
        val s = started()
        s.update(force = false)
        val engine = s.engine
        time += 1000
        assertTrue(s.update(force = true))
        assertSame(engine, s.engine)
        assertEquals(time, s.status.value.lastUpdate)
    }

    @Test
    fun aRestartLoadsTheEngineFileWithoutTheNetwork() = runBlocking {
        val first = started()
        first.update(force = false)
        val created = first.engine!!.createdAt
        fetcher.fetched.clear()
        val second = started()
        assertEquals(created, second.engine!!.createdAt)
        assertTrue(second.blocks("https://ads.example.net/a.js"))
        assertTrue(fetcher.fetched.isEmpty())
    }

    @Test
    fun aDamagedEngineFileIsBuiltAgainFromTheLists() = runBlocking {
        started().update(force = false)
        val file = File(dir, AdBlockService.ENGINE_FILE)
        file.writeBytes(file.readBytes().copyOf(100))
        fetcher.fetched.clear()
        val s = started()
        assertNotNull(s.engine)
        assertTrue(s.blocks("https://ads.example.net/a.js"))
        assertTrue(s.blocks("https://tracker.example.org/t.js"))
        assertTrue(fetcher.fetched.isEmpty())
    }

    @Test
    fun turningAListOffBuildsTheEngineWithoutIt() = runBlocking {
        val s = started()
        s.update(force = false)
        s.setListEnabled(FilterListCatalog.EASYPRIVACY, false).join()
        assertFalse(s.blocks("https://tracker.example.org/t.js"))
        assertTrue(s.blocks("https://ads.example.net/a.js"))
        s.setListEnabled(FilterListCatalog.EASYPRIVACY, true).join()
        assertTrue(s.blocks("https://tracker.example.org/t.js"))
    }

    @Test
    fun theUsersOwnList() = runBlocking {
        val s = started()
        s.update(force = false)
        fetcher.lists["https://my.example/list.txt"] = "||mine.example.com^\n"
        s.setCustomUrl(" https://my.example/list.txt ").join()
        assertTrue(s.blocks("https://mine.example.com/a.js"))
        assertEquals("https://my.example/list.txt", s.status.value.customUrl)
        s.setCustomUrl("").join()
        assertFalse(s.blocks("https://mine.example.com/a.js"))
    }

    @Test
    fun switchingTheRegionalListDeletesTheOldFile() = runBlocking {
        val s = started()
        s.update(force = false)
        fetcher.lists[FilterListCatalog.find("easylistgermany")!!.url] = "||de.example^\n"
        fetcher.lists[FilterListCatalog.find("listefr")!!.url] = "||fr.example^\n"
        s.setRegionalList("easylistgermany").join()
        assertTrue(listFile("easylistgermany").exists())
        s.setRegionalList("listefr").join()
        assertFalse(listFile("easylistgermany").exists())
        assertTrue(listFile("listefr").exists())
    }

    @Test
    fun anHtmlPageIsNotAList() = runBlocking {
        fetcher.lists[easyList] = "<!DOCTYPE html><html>Sign in to the Wi-Fi</html>"
        val s = started()
        assertFalse(s.update(force = false))
        assertFalse(listFile(FilterListCatalog.EASYLIST).exists())
        assertTrue(tmpFiles().isEmpty())
        assertFalse(s.blocks("https://ads.example.net/a.js"))
        assertTrue(s.blocks("https://tracker.example.org/t.js"))
    }

    @Test
    fun theFilesAndSettingsOfTheNativeLibraryAreRemoved() = runBlocking {
        val old = File(temp.root, AdBlockService.OLD_ENGINE_FILE).apply { writeText("x") }
        val prefs = AppContext.provideConfig().prefs
        prefs.edit().putString(AdBlockService.OLD_LIST_URL_KEY, "https://x/list.txt")
            .putLong(AdBlockService.OLD_LAST_UPDATE_KEY, 1).commit()
        started()
        assertFalse(old.exists())
        assertFalse(prefs.contains(AdBlockService.OLD_LIST_URL_KEY))
        assertFalse(prefs.contains(AdBlockService.OLD_LAST_UPDATE_KEY))
    }

    @Test
    fun startSkipsWorkWhenDisabledAndReactsToPreferenceToggle() = runBlocking {
        val config = AppContext.provideConfig()
        config.adBlockEnabled = false
        try {
            val s = service()
            s.start(scheduleUpdates = false)
            s.awaitLoaded(500)
            assertNull(s.engine)
            assertFalse(s.status.value.loaded)
            assertTrue(fetcher.fetched.isEmpty())
            assertFalse(File(dir, AdBlockService.ENGINE_FILE).exists())

            // Turning ad blocking on starts loading/building through the pref listener
            config.adBlockEnabled = true
            s.awaitLoaded(2_000)
            assertTrue(s.status.value.loaded)

            // Turning it off clears active engine state safely
            assertTrue(s.update(force = false))
            assertNotNull(s.engine)
            config.adBlockEnabled = false
            assertNull(s.engine)
        } finally {
            config.adBlockEnabled = true
        }
    }

    @Test
    fun streamingFetcherWritesGzipWithoutRawTempFile() = runBlocking {
        var sawRawTemp = false
        val streamingFetcher = object : ListFetcher {
            override fun fetch(url: String, etag: String?, lastModified: String?, destination: File): ListFetcher.Result {
                throw AssertionError("expected streaming fetch overload")
            }

            override fun fetch(
                url: String,
                etag: String?,
                lastModified: String?,
                destination: File,
                consume: (InputStream) -> Unit,
            ): ListFetcher.Result {
                val body = fetcher.lists[url] ?: throw IOException("404")
                body.byteInputStream(Charsets.UTF_8).use(consume)
                if (destination.exists()) sawRawTemp = true
                return ListFetcher.Result.Downloaded(body.hashCode().toString(), null)
            }
        }
        val s = AdBlockService(dir, scope, AppContext.provideConfig(), { psl }, streamingFetcher, { time }, "en")
        s.initialize()
        assertTrue(s.update(force = false))
        assertFalse(sawRawTemp)
        assertTrue(s.blocks("https://ads.example.net/a.js"))
        assertTrue(s.blocks("https://tracker.example.org/t.js"))
        assertTrue(tmpFiles().isEmpty())
    }

    @Test
    fun updateWhenNothingIsDueSkipsUpdatingState() = runBlocking {
        val s = started()
        assertTrue(s.update(force = false))
        val states = ArrayList<Boolean>()
        val job = launch(Dispatchers.Unconfined) {
            s.status.collect { states += it.updating }
        }
        try {
            assertTrue(s.update(force = false))
            assertTrue(states.none { it })
        } finally {
            job.cancel()
        }
    }

    @Test
    fun httpListFetcherStreamsWithoutCreatingDestinationFile() {
        val body = "! Title: Local\n||local-ad.example^\n"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val thread = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val response = "HTTP/1.1 200 OK\r\n" +
                        "ETag: \"v1\"\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    socket.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().write(bodyBytes)
                    socket.getOutputStream().flush()
                }
            }
            val dest = File(temp.root, "should-not-exist.txt")
            var received = ""
            val result = HttpListFetcher().fetch(
                "http://127.0.0.1:${server.localPort}/list.txt",
                etag = null,
                lastModified = null,
                destination = dest,
            ) { input ->
                received = input.bufferedReader(Charsets.UTF_8).readText()
            }
            thread.join(5_000)
            assertFalse(dest.exists())
            assertEquals(body, received)
            assertEquals(ListFetcher.Result.Downloaded("\"v1\"", null), result)
        }
    }
}
