package com.simplesoftware.browser.service.downloads

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.simplesoftware.browser.BuildConfig
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.os.BundleCompat
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.R
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.activity.main.MainActivity
import com.simplesoftware.browser.channels.ChannelKind
import com.simplesoftware.browser.channels.HomeChannels
import com.simplesoftware.browser.model.Download
import com.simplesoftware.browser.net.ProxySettings
import com.simplesoftware.browser.utils.DownloadFileActions
import com.simplesoftware.browser.utils.DownloadUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Runs the downloads in the process of the app, so they go on while the browser switches between
 * normal and incognito mode. The browser binds to it and sends [DownloadCommands] through a [Messenger];
 * the state of the downloads is written to the database, which the screens observe.
 *
 * While the browser is bound the service is started too, and it stops itself only when nothing is bound
 * and nothing runs: a browser sends a command and may unbind right away, before the command is handled; a
 * service that was only bound would then be destroyed with the command, and the next one would take its
 * download for one a dead process left.
 */
class DownloadService : Service() {
    companion object {
        val TAG: String = DownloadService::class.java.simpleName
        const val DOWNLOAD_NOTIFICATION_ID = 101101
        /** How long the service waits after the last browser unbound before it stops when idle */
        private const val IDLE_STOP_DELAY = 1000L
        private const val MAX_CONCURRENT_DOWNLOADS = 3
        private const val NOTIFICATION_PERCENT_INDETERMINATE = -1
        private const val NOTIFICATION_PERCENT_UNSET = -2
    }

    private val repository get() = SimpleBrowser.container.data.downloads
    private val scope = MainScope()
    private val executor = Executors.newFixedThreadPool(MAX_CONCURRENT_DOWNLOADS)
    private val handler = Handler(Looper.getMainLooper())
    /** The running downloads by id, changed on the main thread */
    private val tasks = LinkedHashMap<Long, DownloadTask>()
    /** Downloads cancelled while their start was waiting for the database */
    private val cancelledBeforeStart = HashSet<Long>()
    /** Starts and resumes waiting for the database, changed on the main thread */
    private var pendingStarts = 0
    /** Refreshes of the downloads channel of the home screen in progress: the service waits for them */
    private var channelSyncs = 0
    /** The browser is bound */
    private var bound = false
    /** The service has been started with startService and not yet asked to stopSelf */
    private var started = false
    private val stopWhenIdle = Runnable { stopIfIdle() }
    private var destroyed = false
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { onCommand(it); true })
    private lateinit var recovery: Job
    private lateinit var notificationManager: NotificationManager
    private var notificationBuilder: NotificationCompat.Builder? = null
    private var lastNotificationTime = 0L
    private var lastNotificationTitle: String? = null
    private var lastNotificationText: String? = null
    private var lastNotificationPercent = NOTIFICATION_PERCENT_UNSET

    private val taskListener = object : DownloadTask.Listener {
        override fun onProgress(task: DownloadTask) {
            handler.post { updateNotification() }
        }

        override fun onEnded(task: DownloadTask) {
            handler.post { onTaskEnded(task) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        //rows inserted by the browser from now on are new downloads, the older ones in progress
        //were left by a process that died
        val startTime = System.currentTimeMillis()
        recovery = scope.launch {
            //the partial files of those that can not be resumed are of no use
            val interrupted = repository.withStatus(Download.Status.IN_PROGRESS).filter { it.time < startTime && !it.resumable }
            withContext(Dispatchers.IO) {
                interrupted.forEach { DownloadFileActions.deleteFile(this@DownloadService, it) }
            }
            repository.markInterrupted(startTime, Download.Error.INTERRUPTED)
        }
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(stopWhenIdle)
        for (task in tasks.values) task.stop(DownloadTask.Stop.PAUSE)
        scope.cancel()
        executor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder {
        onBound()
        return messenger.binder
    }

    override fun onRebind(intent: Intent?) = onBound()

    override fun onUnbind(intent: Intent?): Boolean {
        bound = false
        //the commands the browser sent before it unbound are handled first
        handler.removeCallbacks(stopWhenIdle)
        handler.postDelayed(stopWhenIdle, IDLE_STOP_DELAY)
        //onRebind for the next browser
        return true
    }

    /** Started, so the commands of a browser that unbinds right after it sent them are not lost with the service */
    private fun onBound() {
        bound = true
        handler.removeCallbacks(stopWhenIdle)
        ensureStarted()
    }

    private fun ensureStarted() {
        if (started) return
        try {
            startService(Intent(this, DownloadService::class.java))
            started = true
        } catch (e: IllegalStateException) {
            //the app is in the background: the service lives while it is bound
            Log.w(TAG, "The service can not be started", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        started = true
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "The downloads ran out of the time of a data sync service")
        for (task in tasks.values) task.stop(DownloadTask.Stop.TIMEOUT)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onCommand(message: Message) {
        val data = message.data
        val id = data.getLong(DownloadCommands.KEY_ID)
        when (message.what) {
            DownloadCommands.START -> {
                val stream = BundleCompat.getParcelable(data, DownloadCommands.KEY_STREAM, ParcelFileDescriptor::class.java)
                start(id, data.getString(DownloadCommands.KEY_COOKIES), data.getString(DownloadCommands.KEY_REFERER),
                    data.getBoolean(DownloadCommands.KEY_INSTALL), stream, proxyOf(data), folderOf(data),
                    data.getBoolean(DownloadCommands.KEY_INCOGNITO))
            }
            DownloadCommands.CANCEL -> cancel(id)
            DownloadCommands.PAUSE -> tasks[id]?.stop(DownloadTask.Stop.PAUSE)
            DownloadCommands.RESUME -> resume(id, data.getString(DownloadCommands.KEY_COOKIES),
                data.getString(DownloadCommands.KEY_REFERER), proxyOf(data), folderOf(data),
                data.getBoolean(DownloadCommands.KEY_INCOGNITO))
            else -> Log.w(TAG, "Unknown command ${message.what}")
        }
    }

    /** The proxy of the browser when it sent the command; null connects directly */
    private fun proxyOf(data: Bundle): ProxySettings? =
        ProxySettings.fromBundle(data.getBundle(DownloadCommands.KEY_PROXY))

    /** The folder the browser chose for new files; null for the Downloads directory */
    private fun folderOf(data: Bundle): Uri? = data.getString(DownloadCommands.KEY_FOLDER)?.let(Uri::parse)

    private fun start(id: Long, cookies: String?, referer: String?, install: Boolean, stream: ParcelFileDescriptor?,
                      proxy: ProxySettings?, folder: Uri?, incognito: Boolean) {
        //the service is started too, so that it keeps running when the browser unbinds
        ensureStarted()
        startForeground()
        pendingStarts++
        scope.launch {
            var task: DownloadTask? = null
            try {
                recovery.join()
                val download = repository.get(id)
                if (download == null || download.status != Download.Status.IN_PROGRESS || tasks.containsKey(id)) {
                    Log.w(TAG, "Download $id can not be started")
                    return@launch
                }
                download.cookies = cookies
                download.refererHeader = referer
                download.filename = DownloadUtils.safeFileName(
                    DownloadUtils.ensureApkExtension(DownloadUtils.safeFileName(download.filename), download.mimeType)
                )
                if (install) download.operationAfterDownload = Download.OperationAfterDownload.INSTALL
                if (BuildConfig.DEBUG) Log.d(TAG, "Start to download ${download.url}")
                task = if (stream != null) StreamDownloadTask(download, stream, taskListener, folder, incognito = incognito)
                    else HttpDownloadTask(download, taskListener, folder, proxy = proxy, incognito = incognito)
                tasks[id] = task
                if (cancelledBeforeStart.remove(id)) task.stop(DownloadTask.Stop.CANCEL)
                executor.execute(task)
                updateNotification(force = true)
            } finally {
                //the browser gets an error at its end of the pipe
                if (task == null) stream?.close()
                pendingStarts--
                if (task == null) stopIfIdle()
            }
        }
    }

    /** Continues a paused download from the bytes its file has */
    private fun resume(id: Long, cookies: String?, referer: String?, proxy: ProxySettings?, folder: Uri?, incognito: Boolean) {
        ensureStarted()
        startForeground()
        pendingStarts++
        scope.launch {
            var started = false
            try {
                recovery.join()
                val download = repository.get(id)
                if (download == null || download.status != Download.Status.PAUSED || tasks.containsKey(id)) {
                    Log.w(TAG, "Download $id can not be resumed")
                    return@launch
                }
                // DownloadTask.run() writes the IN_PROGRESS row once input/output open (avoid double DB write).
                download.status = Download.Status.IN_PROGRESS
                download.error = null
                download.cookies = cookies
                download.refererHeader = referer
                if (BuildConfig.DEBUG) Log.d(TAG, "Resume to download ${download.url} from ${download.bytesReceived}")
                val task = HttpDownloadTask(download, taskListener, folder, resume = true, proxy = proxy, incognito = incognito)
                tasks[id] = task
                started = true
                if (cancelledBeforeStart.remove(id)) task.stop(DownloadTask.Stop.CANCEL)
                executor.execute(task)
                updateNotification(force = true)
            } finally {
                pendingStarts--
                if (!started) stopIfIdle()
            }
        }
    }

    private fun cancel(id: Long) {
        val task = tasks[id]
        if (task != null) {
            task.stop(DownloadTask.Stop.CANCEL)
            return
        }
        //a download that is not running here (starting, paused, or left by a process that died)
        cancelledBeforeStart.add(id)
        scope.launch {
            recovery.join()
            val download = repository.get(id) ?: return@launch
            if (tasks.containsKey(id)) return@launch
            if (download.status != Download.Status.IN_PROGRESS && download.status != Download.Status.PAUSED) return@launch
            DownloadFileActions.deleteFile(this@DownloadService, download)
            repository.setStatus(id, Download.Status.CANCELLED)
        }
    }

    private fun onTaskEnded(task: DownloadTask) {
        tasks.remove(task.download.id)
        val download = task.download
        if (download.status == Download.Status.DONE &&
            download.operationAfterDownload == Download.OperationAfterDownload.INSTALL && canInstallPackages()) {
            DownloadFileActions.install(this, download)
        }
        if (download.status == Download.Status.DONE) refreshHomeChannel()
        updateNotification(force = true)
        stopIfIdle()
    }

    /**
     * The downloads channel of the TV home screen shows the new file also when the browser is not running.
     * Only a channel that is there is refreshed: the service never brings back a channel the user turned off.
     */
    private fun refreshHomeChannel() {
        if (!AppContext.provideConfig().channelDownloads) return
        channelSyncs++
        scope.launch {
            try {
                HomeChannels.sync(this@DownloadService, listOf(ChannelKind.DOWNLOADS), HomeChannels.Mode.UPDATE_EXISTING)
            } finally {
                channelSyncs--
                stopIfIdle()
            }
        }
    }

    /** Out of the foreground when nothing runs; stopped when nothing is bound or waiting either */
    private fun stopIfIdle() {
        //the starts cancelled by onDestroy end later; a new instance may run by then
        if (destroyed || tasks.isNotEmpty()) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (!bound && pendingStarts == 0 && channelSyncs == 0) {
            started = false
            stopSelf()
        }
    }

    private fun canInstallPackages(): Boolean {
        if (!BuildConfig.CAN_INSTALL_APKS) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            packageManager.canRequestPackageInstalls()
        } else {
            @Suppress("DEPRECATION")
            Settings.Secure.getInt(contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1
        }
    }

    private fun startForeground() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, DOWNLOAD_NOTIFICATION_ID, buildNotification()!!, type)
    }

    private fun updateNotification(force: Boolean = false) {
        if (tasks.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationTime < DownloadTask.PROGRESS_INTERVAL) return
        val notification = buildNotification(skipIfUnchanged = !force) ?: return
        lastNotificationTime = now
        notificationManager.notify(DOWNLOAD_NOTIFICATION_ID, notification)
    }

    private fun buildNotification(skipIfUnchanged: Boolean = false): Notification? {
        var downloaded = 0L
        var total = 0L
        var hasUnknownSizedFiles = false
        for (task in tasks.values) {
            downloaded += task.download.bytesReceived
            if (task.download.size > 0) {
                total += task.download.size
            } else {
                hasUnknownSizedFiles = true
            }
        }
        val title = tasks.values.joinToString(", ") { it.download.filename }
        val indeterminate = hasUnknownSizedFiles || total == 0L
        val description = if (indeterminate) {
            Formatter.formatShortFileSize(this, downloaded)
        } else {
            getString(R.string.downloaded_of, Formatter.formatShortFileSize(this, downloaded),
                Formatter.formatShortFileSize(this, total))
        }
        val percent = if (indeterminate) NOTIFICATION_PERCENT_INDETERMINATE else (downloaded * 100 / total).toInt()
        if (skipIfUnchanged &&
            title == lastNotificationTitle &&
            description == lastNotificationText &&
            percent == lastNotificationPercent
        ) {
            return null
        }
        lastNotificationTitle = title
        lastNotificationText = description
        lastNotificationPercent = percent
        val builder = notificationBuilder ?: NotificationCompat.Builder(this, SimpleBrowser.CHANNEL_ID_DOWNLOADS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(PendingIntent.getActivity(this, 0,
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.KEY_SHOW_DOWNLOADS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .also { notificationBuilder = it }
        builder.setContentTitle(title).setContentText(description)
        if (indeterminate) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(100, percent, false)
        }
        return builder.build()
    }
}
