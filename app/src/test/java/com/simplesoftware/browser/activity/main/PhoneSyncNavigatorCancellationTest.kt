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
import com.simplesoftware.browser.sync.SyncSettings
import com.simplesoftware.browser.sync.SyncTab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
class PhoneSyncNavigatorCancellationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        SyncKeyStore.setInstanceForTests(PlainSyncKeyStore())
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        SyncKeyStore.setInstanceForTests(null)
        db.close()
    }

    @Test
    fun cancellingNavigatorScopePropagatesCancellationWithoutShowingError() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val data = DataRepositories(db)
        val settings = SyncSettings(context, context.getSharedPreferences("sync_test", Context.MODE_PRIVATE))
        val discoveryStarted = CompletableDeferred<Unit>()
        val client = SyncClient(settings, { data.pairedDevices }, discovery = {
            discoveryStarted.complete(Unit)
            awaitCancellation()
        })

        val messages = Collections.synchronizedList(ArrayList<String>())
        var lastBusy: PhoneSyncNavigator.Busy? = null
        val host = object : PhoneSyncNavigator.Host {
            override fun render(screen: PhoneSyncNavigator.Screen, busy: PhoneSyncNavigator.Busy?) {
                lastBusy = busy
            }
            override fun showMessage(message: String) {
                messages += message
            }
            override fun ensureLocalNetworkAccess(onGranted: () -> Unit) = onGranted()
            override fun confirmBookmarks(title: String, changes: BookmarksReplacer.Changes, onConfirm: () -> Unit) {}
            override fun onBookmarksChanged() {}
            override fun confirmForget(tv: PairedDevice, onConfirm: () -> Unit) {}
            override fun confirmPairing(
                link: com.simplesoftware.browser.sync.SyncLink,
                replacingName: String?,
                onConfirm: () -> Unit,
                onCancel: () -> Unit
            ) {}
            override fun tabs(): Pair<List<SyncTab>, Int> = emptyList<SyncTab>() to -1
            override fun pickFiles(onPicked: (List<Uri>) -> Unit) {}
            override fun keepScreenOn(on: Boolean) {}
            override fun close() {}
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val navigator = PhoneSyncNavigator(
            context = context,
            client = client,
            devices = data.pairedDevices,
            favorites = data.favorites,
            local = LocalBookmarks({ data }, BookmarksBackup(temp.root), "Home"),
            scope = scope,
            host = host
        )
        val tv = PairedDevice(
            id = 1L,
            pairingId = "pairing-1",
            peerId = "tv-1",
            kind = PairedDevice.KIND_TV,
            name = "Living Room TV",
            wrappedKey = PlainSyncKeyStore().wrap(SyncCrypto.randomBytes(SyncCrypto.KEY_SIZE)),
            host = null,
            port = 0,
            createdAt = 1L,
            lastSeenAt = 1L
        )

        navigator.chooseBookmarks(tv, fromTv = true)
        discoveryStarted.await()

        scope.coroutineContext.job.cancelAndJoin()

        assertTrue("Cancellation should not trigger error messages, got: $messages", messages.isEmpty())
        assertNull(lastBusy)
    }
}
