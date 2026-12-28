package com.simplesoftware.browser.service.downloads

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.model.Download
import com.simplesoftware.browser.singleton.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class DownloadServiceLifecycleTest {
    private lateinit var controller: ServiceController<DownloadService>

    @Before
    fun setUp() {
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            SimpleBrowser.instance, AppDatabase::class.java
        ).allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
    }

    @After
    fun tearDown() {
        if (this::controller.isInitialized) {
            controller.destroy()
        }
        AppDatabase.instanceForTests?.close()
        AppDatabase.setInstanceForTests(null)
    }

    @Test
    fun theServiceRunsInTheAppProcess() {
        val context = SimpleBrowser.instance
        val info = context.packageManager.getServiceInfo(
            ComponentName(context, DownloadService::class.java), 0)
        assertEquals(context.packageName, info.processName)
    }

    @Test
    fun aDownloadLeftInProgressIsMarkedInterruptedOnStart() {
        val downloads = SimpleBrowser.container.data.downloads
        val id = runBlocking {
            downloads.insert(Download().apply {
                time = 1L
                filename = "file.bin"
                filepath = ""
                url = "https://example.com/file.bin"
                size = 10
                bytesReceived = 0
                status = Download.Status.IN_PROGRESS
                resumable = false
            })
        }

        controller = Robolectric.buildService(DownloadService::class.java).create()
        runBlocking {
            var row = downloads.get(id)
            var waits = 0
            while (row?.status == Download.Status.IN_PROGRESS && waits < 100) {
                shadowOf(Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(20)
                row = downloads.get(id)
                waits++
            }
            assertNotNull(row)
            assertEquals(Download.Status.FAILED, row!!.status)
            assertEquals(Download.Error.INTERRUPTED, row.error)
        }
    }

    @Test
    fun anIdleServiceStopsAfterTheLastClientUnbinds() {
        controller = Robolectric.buildService(DownloadService::class.java).create()
        val service = controller.get()
        val binder = service.onBind(Intent(SimpleBrowser.instance, DownloadService::class.java))
        assertNotNull(binder)
        service.onUnbind(Intent(SimpleBrowser.instance, DownloadService::class.java))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun mediaStoreNameSelectionMatchesExactAndNumberedCandidates() {
        val (selection, args) = mediaStoreNameSelection("report.pdf")!!
        assertTrue(selection.contains("LIKE"))
        assertEquals(listOf("report.pdf", "report (%).pdf"), args.toList())

        val (_, noExtArgs) = mediaStoreNameSelection("archive")!!
        assertEquals(listOf("archive", "archive (%)"), noExtArgs.toList())

        assertEquals(null, mediaStoreNameSelection("100%.pdf"))
        assertEquals(null, mediaStoreNameSelection("my_file.pdf"))
    }
}
