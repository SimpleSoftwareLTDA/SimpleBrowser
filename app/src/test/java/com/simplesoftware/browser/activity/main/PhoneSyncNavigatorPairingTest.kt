package com.simplesoftware.browser.activity.main

import android.content.Context
import android.net.Uri
import androidx.room.Room
import com.simplesoftware.browser.data.DataRepositories
import com.simplesoftware.browser.model.PairedDevice
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.sync.BookmarksBackup
import com.simplesoftware.browser.sync.BookmarksReplacer
import com.simplesoftware.browser.sync.LocalBookmarks
import com.simplesoftware.browser.sync.PlainSyncKeyStore
import com.simplesoftware.browser.sync.SyncClient
import com.simplesoftware.browser.sync.SyncCrypto
import com.simplesoftware.browser.sync.SyncKeyStore
import com.simplesoftware.browser.sync.SyncLink
import com.simplesoftware.browser.sync.SyncServer
import com.simplesoftware.browser.sync.SyncSettings
import com.simplesoftware.browser.sync.SyncTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class PhoneSyncNavigatorPairingTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = RuntimeEnvironment.getApplication()
    private lateinit var tvDb: AppDatabase
    private lateinit var phoneDb: AppDatabase
    private lateinit var tvData: DataRepositories
    private lateinit var phoneData: DataRepositories
    private lateinit var tvSettings: SyncSettings
    private lateinit var phoneSettings: SyncSettings
    private lateinit var server: SyncServer
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        SyncKeyStore.setInstanceForTests(PlainSyncKeyStore())
        tvDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        phoneDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        tvData = DataRepositories(tvDb)
        phoneData = DataRepositories(phoneDb)
        tvSettings = SyncSettings(context, context.getSharedPreferences("tv_pair_nav", Context.MODE_PRIVATE))
        phoneSettings = SyncSettings(context, context.getSharedPreferences("phone_pair_nav", Context.MODE_PRIVATE))
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        server = SyncServer(
            tvSettings,
            { tvData },
            LocalBookmarks({ tvData }, BookmarksBackup(temp.newFolder("tv")), "Home"),
            object : SyncServer.Host {
                override fun openTabs(from: PairedDevice, tabs: List<SyncTab>) {}
                override fun onBookmarksReplaced(from: PairedDevice, changes: BookmarksReplacer.Changes) {}
                override fun onPaired(device: PairedDevice) {}
                override fun onForgotten(device: PairedDevice) {}
                override suspend fun receiveFile(from: PairedDevice, name: String, mimeType: String?, size: Long) =
                    throw UnsupportedOperationException()
            },
            appVersion = 1,
            bindAddress = InetAddress.getLoopbackAddress(),
            mainDispatcher = Dispatchers.Unconfined
        )
        server.start()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.destroy()
        SyncKeyStore.setInstanceForTests(null)
        tvDb.close()
        phoneDb.close()
    }

    private fun pairingLink(): SyncLink = runBlocking {
        server.startPairing()
        val link = withTimeout(5000) { server.pairingLink.filterNotNull().first() }
        link.copy(addresses = listOf("127.0.0.1"))
    }

    private fun navigator(onConfirmPairing: (SyncLink, String?, () -> Unit, () -> Unit) -> Unit): PhoneSyncNavigator {
        val client = SyncClient(phoneSettings, { phoneData.pairedDevices }, allowLoopback = true)
        return PhoneSyncNavigator(
            context = context,
            client = client,
            devices = phoneData.pairedDevices,
            favorites = phoneData.favorites,
            local = LocalBookmarks({ phoneData }, BookmarksBackup(temp.newFolder("phone")), "Home"),
            scope = scope,
            host = object : PhoneSyncNavigator.Host {
                override fun render(screen: PhoneSyncNavigator.Screen, busy: PhoneSyncNavigator.Busy?) {}
                override fun showMessage(message: String) {}
                override fun ensureLocalNetworkAccess(onGranted: () -> Unit) = onGranted()
                override fun confirmBookmarks(title: String, changes: BookmarksReplacer.Changes, onConfirm: () -> Unit) {}
                override fun onBookmarksChanged() {}
                override fun confirmForget(tv: PairedDevice, onConfirm: () -> Unit) {}
                override fun confirmPairing(link: SyncLink, replacingName: String?, onConfirm: () -> Unit, onCancel: () -> Unit) {
                    onConfirmPairing(link, replacingName, onConfirm, onCancel)
                }
                override fun tabs(): Pair<List<SyncTab>, Int> = emptyList<SyncTab>() to -1
                override fun pickFiles(onPicked: (List<Uri>) -> Unit) {}
                override fun keepScreenOn(on: Boolean) {}
                override fun close() {}
            }
        )
    }

    @Test
    fun cancellingPairingConfirmationDoesNotPairOrMarkLinkUsed() = runBlocking {
        val link = pairingLink()
        var markedUsed = false
        val asked = CountDownLatch(1)
        var capturedReplacing: String? = "sentinel"
        val nav = navigator { gotLink, replacingName, _, onCancel ->
            assertEquals(link, gotLink)
            capturedReplacing = replacingName
            onCancel()
            asked.countDown()
        }
        nav.pair(link) { markedUsed = true }

        assertTrue(asked.await(5, TimeUnit.SECONDS))
        assertNull(capturedReplacing)
        assertFalse(markedUsed)
        assertTrue(phoneData.pairedDevices.observe(PairedDevice.KIND_TV).first().isEmpty())
        assertTrue(tvData.pairedDevices.observe(PairedDevice.KIND_PHONE).first().isEmpty())
    }

    @Test
    fun confirmingPairingPassesReplacingNameForExistingPeerAndMarksLinkUsed() = runBlocking {
        val link = pairingLink()
        phoneData.pairedDevices.add(
            pairingId = "old-pairing",
            peerId = link.tvId,
            kind = PairedDevice.KIND_TV,
            name = "Old TV Name",
            key = SyncCrypto.randomBytes(SyncCrypto.KEY_SIZE)
        )
        val asked = CountDownLatch(1)
        var capturedReplacing: String? = null
        val pairedLatch = CountDownLatch(1)
        val nav = navigator { _, replacingName, onConfirm, _ ->
            capturedReplacing = replacingName
            asked.countDown()
            onConfirm()
        }
        nav.pair(link) { pairedLatch.countDown() }

        assertTrue(asked.await(5, TimeUnit.SECONDS))
        assertEquals("Old TV Name", capturedReplacing)
        assertTrue(pairedLatch.await(5, TimeUnit.SECONDS))
        val saved = phoneData.pairedDevices.observe(PairedDevice.KIND_TV).first()
        assertEquals(1, saved.size)
        assertNotNull(saved.single().pairingId)
        assertTrue(saved.single().pairingId != "old-pairing")
    }
}
