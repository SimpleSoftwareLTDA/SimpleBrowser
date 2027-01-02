package com.simplesoftware.browser.service.downloads

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.BuildConfig
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.model.Download
import com.simplesoftware.browser.net.ProxySettings
import com.simplesoftware.browser.net.ReferrerPolicy
import com.simplesoftware.browser.utils.DownloadFileActions
import com.simplesoftware.browser.utils.DownloadFiles
import com.simplesoftware.browser.utils.DownloadFolder
import com.simplesoftware.browser.utils.DownloadUtils
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.HttpURLConnection

/**
 * Created by PDT on 23.01.2017.
 */

/**
 * A download running in [DownloadService], on a thread of its own: copies the input to the file
 * of the [download], writes the progress to the database and ends with the final state there.
 * A new file goes to the [folder] the user chose ([DownloadFolder]), or to the public Downloads directory when
 * there is none or it can not be written.
 */
abstract class DownloadTask(
    val download: Download,
    private val listener: Listener,
    private val folder: Uri?,
    val incognito: Boolean = false,
) : Runnable {
    companion object {
        val TAG: String = DownloadTask::class.java.simpleName
        private const val BUFFER_SIZE = 64 * 1024
        /** How often the progress is written to the database */
        const val PROGRESS_INTERVAL = 1000L
    }

    interface Listener {
        /** On the download thread, every [PROGRESS_INTERVAL] at most */
        fun onProgress(task: DownloadTask)
        /** On the download thread, when the final state is written */
        fun onEnded(task: DownloadTask)
    }

    /** Values of [stopRequest] */
    object Stop {
        const val NONE = 0
        const val CANCEL = 1
        const val PAUSE = 2
        /** The system stops the service, it ran too long */
        const val TIMEOUT = 3
    }

    /** Why the download was asked to stop, one of [Stop] */
    @Volatile
    var stopRequest = Stop.NONE
        private set

    /** Asks the download to stop; the first reason given wins */
    fun stop(reason: Int) {
        if (stopRequest == Stop.NONE) stopRequest = reason
    }

    private val repository get() = SimpleBrowser.container.data.downloads

    /** Opens the input, filling what the response tells about the file (its size, name, type) */
    protected abstract fun openInput(): InputStream

    /** The input is the file from this byte: the file already has the bytes before it */
    protected var startOffset = 0L

    /** Called when the input is read to its end, may throw if it was cut */
    protected open fun checkInputComplete() {}

    protected open fun closeInput() {}

    override fun run() {
        var error: String? = null
        var output: OutputStream? = null
        try {
            openInput().use { input ->
                output = try {
                    if (download.filepath.isEmpty()) openOutput(download, folder, incognito) else reopenOutput(download, startOffset)
                } catch (e: Exception) {
                    throw StorageException(e)
                }
                download.bytesReceived = startOffset
                runBlocking { repository.update(download) }
                copy(input, output)
            }
            if (stopRequest == Stop.NONE) checkInputComplete()
        } catch (e: HttpException) {
            error = Download.Error.http(e.code)
        } catch (e: StorageException) {
            if (BuildConfig.DEBUG) {
                Log.e(TAG, "Can not write ${download.filename}", e)
            } else {
                Log.e(TAG, "Can not write download ${download.id} (${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName})")
            }
            error = Download.Error.STORAGE
        } catch (e: InterruptedIOException) {
            if (stopRequest == Stop.NONE) {
                error = Download.Error.CONNECTION
            }
        } catch (e: IOException) {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "Download of ${download.url} failed", e)
            } else {
                Log.w(TAG, "Download ${download.id} failed", e)
            }
            error = Download.Error.CONNECTION
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                Log.e(TAG, "Download of ${download.url} failed", e)
            } else {
                Log.e(TAG, "Download ${download.id} failed", e)
            }
            error = e.message ?: e.javaClass.simpleName
        } finally {
            try {
                output?.close()
            } catch (e: IOException) {
                if (error == null && stopRequest == Stop.NONE) error = Download.Error.STORAGE
            }
            closeInput()
        }
        finish(error)
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        var lastProgressTime = System.currentTimeMillis()
        while (stopRequest == Stop.NONE) {
            val count = input.read(buffer)
            if (count == -1) break
            try {
                output.write(buffer, 0, count)
            } catch (e: IOException) {
                throw StorageException(e)
            }
            download.bytesReceived += count
            val now = System.currentTimeMillis()
            if (now - lastProgressTime >= PROGRESS_INTERVAL) {
                lastProgressTime = now
                runBlocking { repository.updateProgress(download.id, download.bytesReceived, download.size) }
                listener.onProgress(this)
            }
        }
    }

    private fun finish(error: String?) {
        val stopped = stopRequest == Stop.PAUSE || stopRequest == Stop.TIMEOUT
        //a resumable download that stops or loses its connection is paused: its file is kept
        val canResume = download.resumable && download.bytesReceived > 0
        val status = when {
            stopRequest == Stop.CANCEL -> Download.Status.CANCELLED
            (stopped || error == Download.Error.CONNECTION) && canResume -> Download.Status.PAUSED
            stopped || error != null -> Download.Status.FAILED
            else -> Download.Status.DONE
        }
        download.status = status
        download.error = when {
            status == Download.Status.DONE || status == Download.Status.CANCELLED -> null
            stopRequest == Stop.TIMEOUT -> Download.Error.TIMEOUT
            stopRequest == Stop.PAUSE -> if (status == Download.Status.PAUSED) null else Download.Error.INTERRUPTED
            else -> error
        }
        when (status) {
            Download.Status.DONE -> {
                download.size = download.bytesReceived
                DownloadFiles.publish(AppContext.get(), download.filepath)
            }
            //the file is kept to resume the download
            Download.Status.PAUSED -> {}
            else -> DownloadFileActions.deleteFile(AppContext.get(), download)
        }
        runBlocking { repository.update(download) }
        listener.onEnded(this)
    }
}

/**
 * Downloads [Download.url] itself, through [proxy]; [resume] continues from the bytes the file has (the
 * whole file is downloaded again if the server can not give the rest, or the file is gone: then a new file
 * goes to the folder)
 */
class HttpDownloadTask(download: Download, listener: Listener, folder: Uri?, private val resume: Boolean = false,
                       private val proxy: ProxySettings? = null, incognito: Boolean = false) :
    DownloadTask(download, listener, folder, incognito) {
    private var connection: HttpURLConnection? = null

    override fun openInput(): InputStream {
        val exists = resume && fileExists(download)
        val offset = if (exists && download.bytesReceived > 0) download.bytesReceived else 0L
        if (offset == 0L && resume && !exists) download.filepath = ""
        val response = HttpDownloads.open(download, offset, proxy = proxy, shouldStop = { stopRequest != Stop.NONE })
        connection = response.connection
        startOffset = response.start
        return response.input
    }

    override fun closeInput() {
        connection?.disconnect()
    }
}

/**
 * Copies the file from a pipe the browser process fills with blob data.
 */
class StreamDownloadTask(download: Download, private val pipe: ParcelFileDescriptor, listener: Listener, folder: Uri?,
                         incognito: Boolean = false) :
    DownloadTask(download, listener, folder, incognito) {

    override fun openInput(): InputStream = FileInputStream(pipe.fileDescriptor)

    override fun checkInputComplete() {
        //throws if the browser process died or failed to read the response
        pipe.checkError()
    }

    override fun closeInput() {
        try {
            pipe.close()
        } catch (ignored: IOException) {
        }
    }
}

private class StorageException(cause: Throwable) : IOException(cause)


/**
 * Creates the file of the download: a document in the [folder] the user chose, else a pending item of
 * MediaStore Downloads on Android 11+ (other apps see it when it is complete), a file with a free name in the
 * public Downloads directory before.
 * A file that is already there is never replaced: the download gets a free name (`name (1).ext`, ...).
 * Downloads run on threads of their own, so a chosen name stays reserved ([reservedNames]) until its file is
 * created. Only choosing and reserving hold [destinationLock]: listing the folder and creating the file, which
 * wait for the storage or a provider, run outside it, so a slow provider does not hold the other downloads.
 */
private fun openOutput(download: Download, folder: Uri?, incognito: Boolean): OutputStream {
    val context = AppContext.get()
    if (folder != null) {
        try {
            return openDocumentOutput(download, folder)
        } catch (e: Exception) {
            //the folder is gone or its grant was revoked: the file goes to Downloads
            if (BuildConfig.DEBUG) {
                Log.w(DownloadTask.TAG, "Can not create ${download.filename} in $folder", e)
            } else {
                Log.w(DownloadTask.TAG, "Can not create download ${download.id} in chosen folder (${e.javaClass.simpleName})")
            }
            DownloadFiles.delete(context, download.filepath)
            download.filepath = ""
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val resolver = context.contentResolver
        val wanted = download.filename.ifEmpty { "download" }
        val name = reserveFreshName(DOWNLOADS_DESTINATION, wanted, { namesInMediaStoreDownloads(resolver, wanted) }) { taken, candidate ->
            taken.contains(candidate.lowercase()) || fileInDownloads(candidate)
        }
        download.filename = name
        try {
            return createMediaStoreOutput(download, resolver, name, incognito)
        } finally {
            releaseName(DOWNLOADS_DESTINATION, name)
        }
    }
    if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
        throw IOException("The storage is not mounted")
    }
    @Suppress("DEPRECATION")
    val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    if (!directory.exists() && !directory.mkdirs()) throw IOException("Can not create downloads directory")
    //the public directory is listed and its file created under the lock: both are local and quick, and the
    //reservation ends with the creation
    val file = synchronized(destinationLock) {
        createFreeFile(directory, download.filename.ifEmpty { "download" })
    }
    download.filename = file.name
    download.filepath = file.absolutePath
    return FileOutputStream(file)
}

/** Builds the pending MediaStore row values, omitting URI metadata for incognito downloads. */
@RequiresApi(Build.VERSION_CODES.R)
internal fun mediaStoreContentValues(download: Download, name: String, incognito: Boolean): ContentValues =
    ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        download.mimeType?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
        if (!incognito) {
            ReferrerPolicy.stripFragmentAndUserInfo(download.url)?.let {
                put(MediaStore.Downloads.DOWNLOAD_URI, it)
            }
            ReferrerPolicy.originOf(download.refererHeader)?.let {
                put(MediaStore.Downloads.REFERER_URI, it)
            }
        }
        put(MediaStore.Downloads.IS_PENDING, 1)
    }

/** Creates the pending MediaStore item [name] of the download and opens it to write */
@RequiresApi(Build.VERSION_CODES.R)
private fun createMediaStoreOutput(
    download: Download,
    resolver: android.content.ContentResolver,
    name: String,
    incognito: Boolean,
): OutputStream {
    val values = mediaStoreContentValues(download, name, incognito)
    val uri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: throw IOException("Can not create the file")
    download.filepath = uri.toString()
    //MediaStore renames the file if the name is taken
    resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) download.filename = it.getString(0)
    }
    val fd = resolver.openFileDescriptor(uri, "w") ?: throw IOException("Can not open the file")
    return ParcelFileDescriptor.AutoCloseOutputStream(fd)
}

/**
 * Creates the file in the folder of the Storage Access Framework. A provider that can not open it to read and
 * write, or gives no seekable file (a pipe), can not continue the file later: the download is then not resumable.
 */
private fun openDocumentOutput(download: Download, folder: Uri): OutputStream {
    val context = AppContext.get()
    val wanted = download.filename.ifEmpty { "download" }
    val destination = "folder:$folder"
    val name = reserveFreshName(destination, wanted, { DownloadFolder.fileNames(context, folder) }) { taken, candidate ->
        taken != null && taken.contains(candidate.lowercase())
    }
    download.filename = name
    val uri: Uri
    try {
        uri = DownloadFolder.createFile(context, folder, name, download.mimeType)
        download.filepath = uri.toString()
        //the provider renames the file if the name is taken
        DownloadFolder.displayName(context, uri)?.let { download.filename = it }
    } finally {
        releaseName(destination, name)
    }
    val readWrite = try {
        context.contentResolver.openFileDescriptor(uri, "rw")
    } catch (e: Exception) {
        null
    }
    //some providers only write files from their start
    val fd = readWrite ?: context.contentResolver.openFileDescriptor(uri, "w") ?: throw IOException("Can not open the file")
    val output = ParcelFileDescriptor.AutoCloseOutputStream(fd)
    if (readWrite == null) {
        download.resumable = false
    } else {
        try {
            output.channel.position()
        } catch (e: IOException) {
            download.resumable = false
        }
    }
    return output
}

/**
 * Opens the file of a download that had started, its bytes from [offset] on dropped (the rest is written
 * again); a MediaStore item stays pending a while longer.
 */
private fun reopenOutput(download: Download, offset: Long): OutputStream {
    val fd = DownloadFiles.openForWriting(AppContext.get(), download.filepath)
    val output = ParcelFileDescriptor.AutoCloseOutputStream(fd)
    output.channel.truncate(offset)
    output.channel.position(offset)
    return output
}

private fun fileExists(download: Download): Boolean = DownloadFiles.exists(AppContext.get(), download.filepath)

/** Held while a name of a new file is chosen and reserved, and while a file of the public directory is created */
private val destinationLock = Any()

/** The names chosen by downloads whose file is not created yet, lower case, by destination */
private val reservedNames = HashMap<String, MutableSet<String>>()

/**
 * How many files were created in each destination. A listing read before another download created its file
 * does not have that name, and the reservation of that download is gone once its file is created: a listing
 * whose count changed before the name is reserved is read again.
 */
private val createdCounts = HashMap<String, Int>()

private const val DOWNLOADS_DESTINATION = "downloads"

/**
 * A free name for [wanted] in [destination], from a listing read by [list] that no creation outdated: [list]
 * runs outside [destinationLock], and if another download created its file meanwhile, it runs again. [taken]
 * tells whether the listing has a candidate. The name stays reserved until [releaseName].
 */
private fun <T> reserveFreshName(
    destination: String,
    wanted: String,
    list: () -> T,
    taken: (T, String) -> Boolean,
): String {
    while (true) {
        val count = synchronized(destinationLock) { createdCounts[destination] ?: 0 }
        val listed = list()
        synchronized(destinationLock) {
            if ((createdCounts[destination] ?: 0) == count) {
                val reserved = reservedNames.getOrPut(destination) { HashSet() }
                val name = DownloadUtils.uniqueFileName(wanted) { candidate ->
                    taken(listed, candidate) || reserved.contains(candidate.lowercase())
                }
                reserved.add(name.lowercase())
                return name
            }
        }
    }
}

/**
 * The file of [name] is created or failed: the reservation ends, and a creation makes the listings of
 * [destination] that are being read outdated ([createdCounts])
 */
private fun releaseName(destination: String, name: String) = synchronized(destinationLock) {
    reservedNames[destination]?.let { reserved ->
        reserved.remove(name.lowercase())
        if (reserved.isEmpty()) reservedNames.remove(destination)
    }
    createdCounts[destination] = (createdCounts[destination] ?: 0) + 1
}

/**
 * Creates a new file in [directory]: [fileName], else `name (1).ext` and so on. The file is created here
 * (`createNewFile` fails if it is there), so a file that appears meanwhile is not overwritten either.
 */
private fun createFreeFile(directory: File, fileName: String): File {
    val names = directory.list() ?: emptyArray()
    val taken = names.mapTo(HashSet()) { it.lowercase() }
    while (true) {
        //always from the original name, so the suffixes do not pile up (`report (2).pdf`, not `report (1) (1).pdf`)
        val candidate = DownloadUtils.uniqueFileName(fileName) { taken.contains(it.lowercase()) }
        val file = File(directory, candidate)
        if (!file.exists()) {
            try {
                if (file.createNewFile()) return file
            } catch (e: IOException) {
                throw IOException("Can not create download file", e)
            }
            //not created, and not there: the directory can not be written
            if (!file.exists()) throw IOException("Can not create download file")
        }
        taken.add(candidate.lowercase())
    }
}

/** The names of matching files in MediaStore Downloads (exact name or `stem (n).ext`), lower case */
@RequiresApi(Build.VERSION_CODES.R)
private fun namesInMediaStoreDownloads(resolver: android.content.ContentResolver, wanted: String): Set<String> {
    val names = HashSet<String>()
    try {
        //pending items too: a download that is still being written already has its name
        val queryArgs = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            mediaStoreNameSelection(wanted)?.let { (selection, selectionArgs) ->
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
            }
        }
        resolver.query(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf(MediaStore.Downloads.DISPLAY_NAME), queryArgs, null)?.use { cursor ->
            while (cursor.moveToNext()) cursor.getString(0)?.let { names.add(it.lowercase()) }
        }
    } catch (e: Exception) {
        Log.w(DownloadTask.TAG, "Can not list the downloads", e)
    }
    return names
}

/**
 * Builds a MediaStore SQL selection matching [wanted] and `stem (n).ext` candidates produced by
 * [DownloadUtils.uniqueFileName]. Returns null when [wanted] contains SQL LIKE wildcards so the caller
 * falls back to an unfiltered listing instead of risking an ESCAPE clause rejected by MediaProvider.
 */
internal fun mediaStoreNameSelection(wanted: String): Pair<String, Array<String>>? {
    val dot = wanted.lastIndexOf('.')
    val stem = if (dot > 0) wanted.substring(0, dot) else wanted
    val extension = if (dot > 0) wanted.substring(dot) else ""
    if (stem.contains('%') || stem.contains('_') || extension.contains('%') || extension.contains('_')) {
        return null
    }
    val col = MediaStore.Downloads.DISPLAY_NAME
    return "($col LIKE ? OR $col LIKE ?)" to arrayOf(wanted, "$stem (%)$extension")
}

/** Whether a file of this name is in the public Downloads directory (it may not be in MediaStore) */
private fun fileInDownloads(name: String): Boolean = try {
    @Suppress("DEPRECATION")
    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name).exists()
} catch (e: Exception) {
    false
}
