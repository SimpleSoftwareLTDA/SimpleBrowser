package com.simplesoftware.browser.utils

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.view.LayoutInflater
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.simplesoftware.browser.R
import com.simplesoftware.browser.databinding.DialogUpdateAvailableBinding
import com.simplesoftware.browser.databinding.DialogUpdateDownloadBinding
import com.simplesoftware.browser.net.AppProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * @param variant the update-channel variant key. The app passes "geckoExcluded", the key of the channel APKs.
 */
class UpdateChecker(val currentVersionCode: Int, val variant: String) {
    var versionCheckResult: UpdateCheckResult? = null

    class ChangelogEntry(
        val versionCode: Int,
        val versionName: String,
        val changes: String,
        val localizedChanges: Map<String, String> = emptyMap()
    ) {
        /** Picks the best translation for [locale], falling back to default English [changes]. */
        fun changesFor(locale: Locale = Locale.getDefault()): String {
            val tag = locale.toLanguageTag().lowercase(Locale.ROOT)
            localizedChanges[tag]?.takeIf { it.isNotBlank() }?.let { return it }
            val lang = when (val raw = locale.language.lowercase(Locale.ROOT)) {
                "in" -> "id"
                "iw" -> "he"
                "ji" -> "yi"
                else -> raw
            }
            localizedChanges[lang]?.takeIf { it.isNotBlank() }?.let { return it }
            return changes
        }
    }

    class UpdateCheckResult(
        val latestVersionCode: Int,
        val latestVersionName: String,
        val channel: String,
        val url: String,
        val changelog: ArrayList<ChangelogEntry>,
        val availableChannels: Array<String>,
        val sha256: String? = null
    )

    interface DialogCallback {
        fun download()
        fun later()
        fun settings()
    }

    fun check(urlOfVersionFile: String, channelsToCheck: Array<String>) {
        val urlConnection = AppProxy.open(URL(urlOfVersionFile)) as HttpURLConnection
        try {
            urlConnection.connectTimeout = CONNECT_TIMEOUT_MS
            urlConnection.readTimeout = READ_TIMEOUT_MS
            val content = urlConnection.inputStream.bufferedReader().use { it.readText() }
            versionCheckResult = parseVersionFile(content, channelsToCheck, Build.SUPPORTED_ABIS[0], Build.VERSION.SDK_INT)
        } finally {
            urlConnection.disconnect()
        }
    }

    /**
     * A channel gives its APK in `url`, the APKs for each ABI in `urls` and the lowest Android version in `minAPI`.
     * These fields are for [CHANNEL_APKS_VARIANT], also read by the versions that know no variants; the other variants
     * take them from the object of their name in `variants` of the channel and get no update from a channel without it.
     */
    @VisibleForTesting
    fun parseVersionFile(content: String, channelsToCheck: Array<String>, currentCPUArch: String, sdkInt: Int): UpdateCheckResult {
        val json = JSONObject(content)
        val channelsJson = json.getJSONArray("channels")
        var latestVersionCode = 0
        var latestVersionName = ""
        var url = ""
        var sha256: String? = null
        var latestVersionChannelName = ""
        val availableChannels = ArrayList<String>()
        for (i in 0 until channelsJson.length()) {
            val channelJson = channelsJson.getJSONObject(i)
            val channelName = channelJson.getString("name")
            availableChannels.add(channelName)
            if (!channelsToCheck.contains(channelName)) continue
            val apksJson = channelJson.optJSONObject("variants")?.optJSONObject(variant)
                ?: if (variant == CHANNEL_APKS_VARIANT) channelJson else continue
            val minAPI = apksJson.optInt("minAPI", channelJson.optInt("minAPI", 21))
            val channelVersionCode = channelJson.getInt("latestVersionCode")
            if (latestVersionCode < channelVersionCode && minAPI <= sdkInt) {
                var candidateUrl = apksJson.getString("url")
                if (apksJson.has("urls")) {
                    val urls = apksJson.getJSONArray("urls")
                    for (j in 0 until urls.length()) {
                        val fileUrl = urls.getString(j)
                        if (fileUrl.endsWith("$currentCPUArch.apk")) {
                            candidateUrl = fileUrl
                            break
                        }
                    }
                }
                if (!isAllowedUpdateUrl(candidateUrl)) continue
                val candidateSha256 = apksJson.optString("sha256", "")
                    .trim()
                    .lowercase(Locale.ROOT)
                    .takeIf { isValidSha256(it) }
                    ?: continue
                latestVersionCode = channelVersionCode
                latestVersionName = channelJson.getString("latestVersionName")
                url = candidateUrl
                sha256 = candidateSha256
                latestVersionChannelName = channelName
            }
        }
        val changelogJson = json.getJSONArray("changelog")
        val changelog = ArrayList<ChangelogEntry>()
        for (i in 0 until changelogJson.length()) {
            val versionChangesJson = changelogJson.getJSONObject(i)
            val localized = HashMap<String, String>()
            val i18nJson = versionChangesJson.optJSONObject("changes_i18n")
            if (i18nJson != null) {
                val keys = i18nJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = i18nJson.optString(key)
                    if (value.isNotBlank()) localized[key.lowercase(Locale.ROOT)] = value
                }
            }
            changelog.add(
                ChangelogEntry(
                    versionChangesJson.getInt("versionCode"),
                    versionChangesJson.getString("versionName"),
                    versionChangesJson.getString("changes"),
                    localized
                )
            )
        }
        return UpdateCheckResult(
            latestVersionCode,
            latestVersionName,
            latestVersionChannelName,
            url,
            changelog,
            availableChannels.toTypedArray(),
            sha256
        )
    }

    fun showUpdateDialog(
        context: Activity,
        callback: DialogCallback,
        currentVersionName: String? = null,
        locale: Locale = Locale.getDefault()
    ): AlertDialog? {
        val version = versionCheckResult ?: return null
        if (version.latestVersionCode < currentVersionCode) {
            throw IllegalStateException("Version less than current")
        }
        val vb = DialogUpdateAvailableBinding.inflate(LayoutInflater.from(context))
        vb.tvVersionSummary.visibility = android.view.View.VISIBLE
        vb.tvVersionSummary.text = if (!currentVersionName.isNullOrBlank()) {
            context.getString(R.string.update_version_summary, version.latestVersionName, currentVersionName)
        } else {
            context.getString(R.string.settings_version_s, version.latestVersionName)
        }
        val formatted = ReleaseNotesFormatter.formatChangelogToSpanned(version.changelog, currentVersionCode, locale)
        vb.tvChanges.text = if (formatted.isNotBlank()) formatted else context.getString(R.string.update_default_notes)
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.new_version_dialog_title)
            .setView(vb.root)
            .setPositiveButton(R.string.download) { _, _ -> callback.download() }
            .setNegativeButton(R.string.later) { _, _ -> callback.later() }
            .setNeutralButton(R.string.settings) { _, _ -> callback.settings() }
            .create()
        dialog.setOnShowListener {
            // Focus the scrollable notes on TV only when they overflow; otherwise keep focus on Download.
            vb.scrollChanges.post {
                if (vb.scrollChanges.canScrollVertically(1)) {
                    vb.scrollChanges.requestFocus()
                }
            }
        }
        dialog.show()
        return dialog
    }

    suspend fun downloadUpdate(context: Activity, modelScope: CoroutineScope) {
        downloadUpdateInternal(context, modelScope)
    }

    @VisibleForTesting
    internal suspend fun downloadUpdateInternal(
        context: Activity,
        modelScope: CoroutineScope,
        connectionOpener: (URL) -> HttpURLConnection = { url -> AppProxy.open(url) as HttpURLConnection },
        apkVerifier: (Context, File) -> Boolean = { ctx, file ->
            verifyDownloadedApk(ctx, file, expectedVersionCode = versionCheckResult?.latestVersionCode)
        },
        installerLauncher: (Activity, File) -> Unit = { activity, file -> launchApkInstaller(activity, file) }
    ) {
        val update = versionCheckResult ?: return
        val downloadedFile = updateApkFile(context)

        if (!isAllowedUpdateUrl(update.url)) {
            withContext(Dispatchers.IO) { downloadedFile.delete() }
            Toast.makeText(context, R.string.update_invalid_url, Toast.LENGTH_LONG).show()
            return
        }
        val expectedSha256 = update.sha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { isValidSha256(it) }
        if (expectedSha256 == null) {
            withContext(Dispatchers.IO) { downloadedFile.delete() }
            Toast.makeText(context, R.string.update_missing_checksum, Toast.LENGTH_LONG).show()
            return
        }

        withContext(Dispatchers.IO) {
            downloadedFile.parentFile?.mkdirs()
            downloadedFile.delete()
        }

        val vb = DialogUpdateDownloadBinding.inflate(LayoutInflater.from(context))
        val progressBar = vb.progressBar
        val dialog = AlertDialog.Builder(context)
            .setView(vb.root)
            .setCancelable(true)
            .show()
        var downloaded = false
        var nextDialogUpdateTime = System.currentTimeMillis()

        val job = modelScope.launch(Dispatchers.IO) io_launch@{
            var input: InputStream? = null
            var connection: HttpURLConnection? = null
            try {
                connection = openVerifiedConnection(update.url, connectionOpener)

                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    val code = connection.responseCode
                    val message = connection.responseMessage ?: context.getString(R.string.error)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "$message ($code)", Toast.LENGTH_LONG).show()
                    }
                    return@io_launch
                }

                val fileLength = connection.contentLengthLong
                if (fileLength > MAX_APK_BYTES) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, R.string.update_download_too_large, Toast.LENGTH_LONG).show()
                    }
                    return@io_launch
                }
                if (fileLength <= 0L) {
                    withContext(Dispatchers.Main) {
                        progressBar.isIndeterminate = true
                    }
                }

                val digest = MessageDigest.getInstance("SHA-256")
                input = connection.inputStream
                downloadedFile.outputStream().use { output ->
                    val data = ByteArray(8 * 1024)
                    var total = 0L
                    while (true) {
                        if (!isActive) {
                            return@io_launch
                        }
                        val count = input.read(data)
                        if (count == -1) break
                        if (count > 0) {
                            total += count.toLong()
                            if (total > MAX_APK_BYTES) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, R.string.update_download_too_large, Toast.LENGTH_LONG).show()
                                }
                                return@io_launch
                            }
                            digest.update(data, 0, count)
                            output.write(data, 0, count)
                        }
                        if (fileLength > 0L && System.currentTimeMillis() >= nextDialogUpdateTime) {
                            withContext(Dispatchers.Main) {
                                progressBar.progress = (total * progressBar.max / fileLength).toInt()
                            }
                            nextDialogUpdateTime += 50
                        }
                    }
                }

                val actualSha256 = digest.digest().toHexLower()
                val checksumMatches = MessageDigest.isEqual(
                    actualSha256.toByteArray(Charsets.US_ASCII),
                    expectedSha256.toByteArray(Charsets.US_ASCII)
                )
                if (!checksumMatches) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, R.string.update_checksum_mismatch, Toast.LENGTH_LONG).show()
                    }
                    return@io_launch
                }
                downloaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, R.string.update_invalid_url, Toast.LENGTH_LONG).show()
                }
                return@io_launch
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, e.toString(), Toast.LENGTH_LONG).show()
                }
                return@io_launch
            } finally {
                try {
                    input?.close()
                } catch (_: IOException) {
                }
                connection?.disconnect()
                if (!downloaded) {
                    downloadedFile.delete()
                }
            }
        }
        dialog.setOnCancelListener {
            job.cancel()
        }
        job.join()
        if (dialog.isShowing) {
            dialog.dismiss()
        }

        if (!downloaded) return

        val verified = withContext(Dispatchers.IO) {
            val ok = apkVerifier(context, downloadedFile)
            if (!ok) {
                downloadedFile.delete()
            }
            ok
        }
        if (!verified) {
            Toast.makeText(context, R.string.update_verification_failed, Toast.LENGTH_LONG).show()
            return
        }

        installerLauncher(context, downloadedFile)
    }

    private fun launchApkInstaller(context: Activity, downloadedFile: File) {
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(downloadedFile.extension)
            ?: "application/vnd.android.package-archive"
        val apkURI = FileProvider.getUriForFile(
            context,
            context.applicationContext.packageName + ".provider",
            downloadedFile
        )

        val install = Intent(Intent.ACTION_VIEW)
        install.setDataAndType(apkURI, mimeType)
        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(install)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.error, Toast.LENGTH_SHORT).show()
        }
    }

    @VisibleForTesting
    internal fun verifyDownloadedApk(
        context: Context,
        apkFile: File,
        packageManager: PackageManager = context.packageManager,
        expectedVersionCode: Int? = null
    ): Boolean {
        if (!apkFile.isFile) return false
        val flags = signingFlags()
        val archiveInfo = packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return false
        val installedInfo = try {
            packageManager.getPackageInfo(context.packageName, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            return false
        }
        if (archiveInfo.packageName != context.packageName) return false

        val archiveVersionCode = versionCodeOf(archiveInfo)
        val installedVersionCode = versionCodeOf(installedInfo)
        if (archiveVersionCode <= installedVersionCode || archiveVersionCode <= currentVersionCode.toLong()) {
            return false
        }
        if (expectedVersionCode != null && archiveVersionCode != expectedVersionCode.toLong()) {
            return false
        }

        val archiveCerts = sortedSigningCertDigests(archiveInfo) ?: return false
        val installedCerts = sortedSigningCertDigests(installedInfo) ?: return false
        if (archiveCerts.size != installedCerts.size) return false
        return archiveCerts.indices.all { MessageDigest.isEqual(archiveCerts[it], installedCerts[it]) }
    }

    fun hasUpdate(): Boolean {
        val versionCheckResult = this.versionCheckResult ?: return false
        return versionCheckResult.latestVersionCode > currentVersionCode
    }

    companion object {
        /** The variant that has the app id of the versions knowing no variants: the APKs of a channel are its ones */
        const val CHANNEL_APKS_VARIANT = "geckoExcluded"
        private const val UPDATE_DIR = "updates"
        private const val UPDATE_APK_FILE_NAME = "update.apk"
        private const val ALLOWED_UPDATE_HOST = "github.com"
        private const val ALLOWED_DOWNLOAD_PATH_PREFIX = "/SimpleSoftwareLTDA/SimpleBrowser/releases/download/"
        private const val MAX_REDIRECTS = 5
        private const val MAX_APK_BYTES = 200L * 1024L * 1024L
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private val REDIRECT_CODES = setOf(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307,
            308
        )
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val GITHUB_USERCONTENT_HOST_REGEX =
            Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*\\.githubusercontent\\.com$")
        private val UNSIGNED_BYTE_ARRAY_COMPARATOR = Comparator<ByteArray> { a, b ->
            val len = minOf(a.size, b.size)
            for (i in 0 until len) {
                val cmp = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (cmp != 0) return@Comparator cmp
            }
            a.size - b.size
        }

        internal fun updateApkFile(context: Context): File =
            File(context.cacheDir, "$UPDATE_DIR/$UPDATE_APK_FILE_NAME")

        internal fun isValidSha256(value: String): Boolean = SHA256_REGEX.matches(value)

        fun isAllowedUpdateUrl(urlString: String): Boolean {
            val parsed = parseStrictHttpsUrl(urlString) ?: return false
            if (parsed.host != ALLOWED_UPDATE_HOST) return false
            return isAllowedGitHubDownloadPath(parsed.rawPath, parsed.decodedPath)
        }

        internal fun isAllowedRedirectUrl(urlString: String): Boolean {
            val parsed = parseStrictHttpsUrl(urlString) ?: return false
            return when {
                parsed.host == ALLOWED_UPDATE_HOST ->
                    isAllowedGitHubDownloadPath(parsed.rawPath, parsed.decodedPath)
                GITHUB_USERCONTENT_HOST_REGEX.matches(parsed.host) -> true
                else -> false
            }
        }

        @VisibleForTesting
        internal fun openVerifiedConnection(
            initialUrl: String,
            opener: (URL) -> HttpURLConnection = { url -> AppProxy.open(url) as HttpURLConnection }
        ): HttpURLConnection {
            if (!isAllowedUpdateUrl(initialUrl)) {
                throw SecurityException("Disallowed update URL")
            }
            var currentUrl = URL(initialUrl)
            for (redirects in 0..MAX_REDIRECTS) {
                val connection = opener(currentUrl)
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = CONNECT_TIMEOUT_MS
                    connection.readTimeout = READ_TIMEOUT_MS
                    connection.connect()
                    val code = connection.responseCode
                    if (code !in REDIRECT_CODES) {
                        return connection
                    }
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()
                    if (location.isNullOrBlank()) {
                        throw IOException("Redirect missing Location header")
                    }
                    if (redirects == MAX_REDIRECTS) {
                        throw IOException("Too many redirects")
                    }
                    val trimmedLocation = location.trim()
                    if (hasUnsafeChars(trimmedLocation)) {
                        throw SecurityException("Disallowed redirect URL")
                    }
                    val nextUrl = try {
                        currentUrl.toURI().resolve(trimmedLocation).toURL()
                    } catch (e: Exception) {
                        throw SecurityException("Disallowed redirect URL", e)
                    }
                    val nextUrlString = nextUrl.toString()
                    if (!isAllowedRedirectUrl(nextUrlString)) {
                        throw SecurityException("Disallowed redirect URL")
                    }
                    currentUrl = nextUrl
                } catch (e: Exception) {
                    connection.disconnect()
                    throw e
                }
            }
            throw IOException("Too many redirects")
        }

        fun clearTempFilesIfAny(context: Context) {
            for (dir in listOfNotNull(context.cacheDir, context.externalCacheDir)) {
                File(dir, "$UPDATE_DIR/$UPDATE_APK_FILE_NAME").takeIf { it.exists() }?.delete()
                // Also remove any APK left at the cache root by older versions
                File(dir, UPDATE_APK_FILE_NAME).takeIf { it.exists() }?.delete()
            }
        }

        private class ParsedHttpsUrl(
            val host: String,
            val rawPath: String,
            val decodedPath: String
        )

        private fun hasUnsafeChars(value: String): Boolean =
            value.any { it == '\\' || it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }

        private fun parseStrictHttpsUrl(urlString: String): ParsedHttpsUrl? {
            if (urlString.isEmpty() || hasUnsafeChars(urlString)) return null
            val uri = try {
                URI(urlString)
            } catch (_: Exception) {
                return null
            }
            val url = try {
                URL(urlString)
            } catch (_: Exception) {
                return null
            }
            if (!"https".equals(uri.scheme, ignoreCase = true) || !"https".equals(url.protocol, ignoreCase = true)) {
                return null
            }
            if (uri.rawUserInfo != null || uri.userInfo != null || url.userInfo != null) return null
            val rawAuthority = uri.rawAuthority ?: return null
            if (rawAuthority.contains('@')) return null
            if (uri.port != -1 && uri.port != 443) return null
            if (url.port != -1 && url.port != 443) return null
            val uriHost = uri.host?.lowercase(Locale.ROOT) ?: return null
            val urlHost = url.host?.lowercase(Locale.ROOT) ?: return null
            if (uriHost != urlHost) return null
            val rawPath = uri.rawPath ?: return null
            val decodedPath = uri.path ?: return null
            return ParsedHttpsUrl(uriHost, rawPath, decodedPath)
        }

        private fun isAllowedGitHubDownloadPath(rawPath: String, decodedPath: String): Boolean {
            if (!rawPath.startsWith(ALLOWED_DOWNLOAD_PATH_PREFIX) || rawPath.length <= ALLOWED_DOWNLOAD_PATH_PREFIX.length) {
                return false
            }
            if (!decodedPath.startsWith(ALLOWED_DOWNLOAD_PATH_PREFIX) || decodedPath.length <= ALLOWED_DOWNLOAD_PATH_PREFIX.length) {
                return false
            }
            val lowerRaw = rawPath.lowercase(Locale.ROOT)
            if (lowerRaw.contains("%2e") || lowerRaw.contains("%2f") || lowerRaw.contains("%5c")) {
                return false
            }
            if (rawPath.contains("//") || rawPath.contains(';')) return false
            if (rawPath.split('/').any { it == "." || it == ".." }) return false
            if (decodedPath.split('/').any { it == "." || it == ".." }) return false
            return true
        }

        @Suppress("DEPRECATION")
        private fun signingFlags(): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }

        @Suppress("DEPRECATION")
        private fun versionCodeOf(packageInfo: PackageInfo): Long =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                packageInfo.versionCode.toLong()
            }

        @Suppress("DEPRECATION")
        private fun sortedSigningCertDigests(packageInfo: PackageInfo): List<ByteArray>? {
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.signingInfo?.apkContentsSigners
            } else {
                packageInfo.signatures
            }
            if (signatures.isNullOrEmpty()) return null
            val digest = MessageDigest.getInstance("SHA-256")
            return signatures
                .map { signature ->
                    digest.reset()
                    digest.digest(signature.toByteArray())
                }
                .sortedWith(UNSIGNED_BYTE_ARRAY_COMPARATOR)
        }

        private fun ByteArray.toHexLower(): String {
            val chars = CharArray(size * 2)
            val hex = "0123456789abcdef"
            for (i in indices) {
                val value = this[i].toInt() and 0xFF
                chars[i * 2] = hex[value ushr 4]
                chars[i * 2 + 1] = hex[value and 0x0F]
            }
            return String(chars)
        }
    }
}
