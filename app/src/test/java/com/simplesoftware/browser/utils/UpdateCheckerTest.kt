package com.simplesoftware.browser.utils

import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Verifies update channel parsing, URL/redirect allowlisting, SHA-256 enforcement,
 * internal cache storage, and APK package/version/signature checks.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {
    private val validUrl =
        "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v3.0.0/simple-browser-3.0.0-generic-geckoExcluded.apk"
    private val validGeckoArmUrl =
        "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v3.0.0/simple-browser-3.0.0-generic-geckoIncluded-arm64-v8a.apk"
    private val validGeckoArmV7Url =
        "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v3.0.0/simple-browser-3.0.0-generic-geckoIncluded-armeabi-v7a.apk"
    private val validGeckoX64Url =
        "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v3.0.0/simple-browser-3.0.0-generic-geckoIncluded-x86_64.apk"
    private val validBetaUrl =
        "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v3.1.0/simple-browser-3.1.0-generic-geckoExcluded.apk"
    private val sampleSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val versionFile = """
        {
          "channels": [
            {
              "name": "release",
              "latestVersionName": "v3.0.0",
              "latestVersionCode": 80,
              "minAPI": 24,
              "url": "$validUrl",
              "sha256": "${sampleSha256.uppercase(Locale.ROOT)}",
              "variants": {
                "geckoIncluded": {
                  "minAPI": 26,
                  "url": "$validGeckoArmV7Url",
                  "sha256": "$sampleSha256",
                  "urls": [
                    "$validGeckoArmUrl",
                    "$validGeckoX64Url"
                  ]
                }
              }
            },
            {
              "name": "beta",
              "latestVersionName": "v3.1.0",
              "latestVersionCode": 81,
              "minAPI": 24,
              "url": "$validBetaUrl"
            }
          ],
          "changelog": [
            { "versionCode": 80, "versionName": "v3.0.0", "changes": "* Changes" }
          ]
        }
    """.trimIndent()

    private fun parse(variant: String, channel: String, abi: String = "arm64-v8a", sdkInt: Int = 30) =
        UpdateChecker(70, variant).parseVersionFile(versionFile, arrayOf(channel), abi, sdkInt)

    @Test
    fun webViewVariantGetsTheApkOfTheChannel() {
        val result = parse("geckoExcluded", "release")
        assertEquals(80, result.latestVersionCode)
        assertEquals(validUrl, result.url)
        assertEquals(sampleSha256, result.sha256)
    }

    @Test
    fun geckoVariantGetsItsOwnApkForTheAbi() {
        val result = parse("geckoIncluded", "release")
        assertEquals(80, result.latestVersionCode)
        assertEquals(validGeckoArmUrl, result.url)
        assertEquals(sampleSha256, result.sha256)
    }

    @Test
    fun minApiOfTheVariantIsUsed() {
        assertEquals(0, parse("geckoIncluded", "release", sdkInt = 25).latestVersionCode)
        assertEquals(80, parse("geckoExcluded", "release", sdkInt = 25).latestVersionCode)
    }

    @Test
    fun geckoVariantGetsNoUpdateFromChannelWithoutItsApks() {
        val result = parse("geckoIncluded", "beta")
        assertEquals(0, result.latestVersionCode)
        assertEquals("", result.url)
        assertNull(result.sha256)
        assertEquals(listOf("release", "beta"), result.availableChannels.toList())
    }

    @Test
    fun parseVersionFileRejectsDisallowedUrlsAndInvalidChecksums() {
        val json = """
            {
              "channels": [
                {
                  "name": "release",
                  "latestVersionName": "1.2.9",
                  "latestVersionCode": 20,
                  "minAPI": 24,
                  "url": "https://example.com/simple-browser-1.2.9-generic.apk",
                  "sha256": "$sampleSha256"
                },
                {
                  "name": "beta",
                  "latestVersionName": "1.2.8",
                  "latestVersionCode": 19,
                  "minAPI": 24,
                  "url": "$validBetaUrl",
                  "sha256": "not-a-valid-sha256"
                }
              ],
              "changelog": []
            }
        """.trimIndent()

        val disallowed = UpdateChecker(17, "geckoExcluded").parseVersionFile(json, arrayOf("release"), "arm64-v8a", 30)
        assertEquals(0, disallowed.latestVersionCode)
        assertEquals("", disallowed.url)
        assertNull(disallowed.sha256)

        val badChecksum = UpdateChecker(17, "geckoExcluded").parseVersionFile(json, arrayOf("beta"), "arm64-v8a", 30)
        assertEquals(0, badChecksum.latestVersionCode)
        assertEquals("", badChecksum.url)
        assertNull(badChecksum.sha256)
    }

    @Test
    fun parsesOptionalLocalizedChangesAndFallsBackToEnglish() {
        val json = """
            {
              "channels": [
                {
                  "name": "release",
                  "latestVersionName": "1.2.5",
                  "latestVersionCode": 14,
                  "minAPI": 24,
                  "url": "$validUrl",
                  "sha256": "$sampleSha256"
                }
              ],
              "changelog": [
                {
                  "versionCode": 14,
                  "versionName": "1.2.5",
                  "changes": "- Faster startup",
                  "changes_i18n": {
                    "pt": "- Inicialização mais rápida",
                    "es": "- Inicio más rápido"
                  }
                }
              ]
            }
        """.trimIndent()
        val result = UpdateChecker(12, "geckoExcluded").parseVersionFile(json, arrayOf("release"), "arm64-v8a", 30)
        val entry = result.changelog.single()
        assertEquals("- Inicialização mais rápida", entry.changesFor(Locale.forLanguageTag("pt-BR")))
        assertEquals("- Inicio más rápido", entry.changesFor(Locale.forLanguageTag("es-AR")))
        assertEquals("- Faster startup", entry.changesFor(Locale.GERMANY))
    }

    @Test
    fun showUpdateDialogDisplaysVersionSummaryLocalizedNotesAndFallback() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup().get()
        val checker = UpdateChecker(12, "geckoExcluded")
        val json = """
            {
              "channels": [
                {
                  "name": "release",
                  "latestVersionName": "1.2.5",
                  "latestVersionCode": 14,
                  "minAPI": 24,
                  "url": "$validUrl",
                  "sha256": "$sampleSha256"
                }
              ],
              "changelog": [
                {
                  "versionCode": 14,
                  "versionName": "1.2.5",
                  "changes": "- **Cleaner** `notes`",
                  "changes_i18n": { "pt": "- Notas em português" }
                }
              ]
            }
        """.trimIndent()
        checker.versionCheckResult = checker.parseVersionFile(json, arrayOf("release"), "arm64-v8a", 30)
        val callback = object : UpdateChecker.DialogCallback {
            override fun download() {}
            override fun later() {}
            override fun settings() {}
        }
        val dialog = checker.showUpdateDialog(
            activity,
            callback,
            currentVersionName = "1.2.3",
            locale = Locale.forLanguageTag("pt-BR")
        )!!
        val summary = dialog.findViewById<TextView>(R.id.tvVersionSummary)!!
        val changes = dialog.findViewById<TextView>(R.id.tvChanges)!!
        assertEquals(android.view.View.VISIBLE, summary.visibility)
        assertEquals("Version 1.2.5 (installed: 1.2.3)", summary.text.toString())
        assertEquals("1.2.5\n•\u00A0Notas em português", changes.text.toString())
        dialog.dismiss()

        checker.versionCheckResult = UpdateChecker.UpdateCheckResult(
            14, "1.2.5", "release", validUrl, arrayListOf(), arrayOf("release")
        )
        val fallbackDialog = checker.showUpdateDialog(activity, callback, currentVersionName = "1.2.3")!!
        val fallbackText = fallbackDialog.findViewById<TextView>(R.id.tvChanges)!!.text.toString()
        assertEquals(activity.getString(R.string.update_default_notes), fallbackText)
        fallbackDialog.dismiss()
    }

    @Test
    fun updateUrlAllowlistChecksSchemeHostPathUserinfoPortAndTraversal() {
        assertTrue(UpdateChecker.isAllowedUpdateUrl(validUrl))
        assertTrue(
            UpdateChecker.isAllowedUpdateUrl(
                "https://github.com:443/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk"
            )
        )

        val rejected = listOf(
            "",
            "http://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://user:pass@github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://user@github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://@github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://github.com:8443/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://github.com.evil.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://evilgithub.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://release-assets.githubusercontent.com/github-production-release-asset/1/2",
            "https://github.com/other/repo/releases/download/v1.2.8/app.apk",
            "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/",
            "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/../../../other/repo/app.apk",
            "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/%2e%2e/evil.apk",
            "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/sub%2fevil.apk",
            "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/a%5cb.apk",
            "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download//v1.2.8/app.apk",
            "https://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk;foo=bar",
            "https://github.com\\evil.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk"
        )
        for (url in rejected) {
            assertFalse("Expected rejected: $url", UpdateChecker.isAllowedUpdateUrl(url))
        }
    }

    @Test
    fun redirectUrlAllowlistPermitsOnlyHttpsGitHubAndUserContent() {
        assertTrue(UpdateChecker.isAllowedRedirectUrl(validUrl))
        assertTrue(
            UpdateChecker.isAllowedRedirectUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/123/456?token=abc"
            )
        )
        assertTrue(
            UpdateChecker.isAllowedRedirectUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-123/app.apk"
            )
        )
        assertTrue(
            UpdateChecker.isAllowedRedirectUrl(
                "https://a.b.githubusercontent.com/app.apk"
            )
        )

        val rejected = listOf(
            "http://release-assets.githubusercontent.com/app.apk",
            "http://github.com/SimpleSoftwareLTDA/SimpleBrowser/releases/download/v1.2.8/app.apk",
            "https://githubusercontent.com/app.apk",
            "https://.githubusercontent.com/app.apk",
            "https://a..githubusercontent.com/app.apk",
            "https://evilgithubusercontent.com/app.apk",
            "https://release-assets.githubusercontent.com.evil.com/app.apk",
            "https://user@release-assets.githubusercontent.com/app.apk",
            "https://release-assets.githubusercontent.com:8443/app.apk",
            "https://github.com/other/repo/releases/download/v1.0/app.apk",
            "https://evil.com/app.apk"
        )
        for (url in rejected) {
            assertFalse("Expected rejected redirect: $url", UpdateChecker.isAllowedRedirectUrl(url))
        }
    }

    @Test
    fun openVerifiedConnectionFollowsAllowedRedirectAndDisablesAutoRedirect() {
        val seen = ArrayList<FakeHttpURLConnection>()
        val targetUrl = "https://objects.githubusercontent.com/release/app.apk"
        val conn = UpdateChecker.openVerifiedConnection(validUrl) { url ->
            val fake = when (url.toString()) {
                validUrl -> FakeHttpURLConnection(url, 302, location = targetUrl)
                targetUrl -> FakeHttpURLConnection(url, 200, body = byteArrayOf(1, 2, 3))
                else -> error("Unexpected URL: $url")
            }
            seen.add(fake)
            fake
        }
        assertEquals(200, conn.responseCode)
        assertEquals(2, seen.size)
        assertTrue(seen.all { !it.instanceFollowRedirects })
    }

    @Test(expected = SecurityException::class)
    fun openVerifiedConnectionBlocksRedirectToDisallowedHost() {
        UpdateChecker.openVerifiedConnection(validUrl) { url ->
            FakeHttpURLConnection(url, 302, location = "https://evil.example/app.apk")
        }
    }

    @Test(expected = SecurityException::class)
    fun openVerifiedConnectionBlocksHttpDowngradeRedirect() {
        UpdateChecker.openVerifiedConnection(validUrl) { url ->
            FakeHttpURLConnection(url, 302, location = "http://objects.githubusercontent.com/app.apk")
        }
    }

    @Test(expected = SecurityException::class)
    fun openVerifiedConnectionBlocksProtocolRelativeRedirect() {
        UpdateChecker.openVerifiedConnection(validUrl) { url ->
            FakeHttpURLConnection(url, 302, location = "//evil.example/app.apk")
        }
    }

    @Test(expected = IOException::class)
    fun openVerifiedConnectionStopsTooManyRedirects() {
        var hop = 0
        UpdateChecker.openVerifiedConnection(validUrl) { url ->
            hop++
            FakeHttpURLConnection(url, 302, location = "https://objects.githubusercontent.com/hop-$hop.apk")
        }
    }

    @Test
    fun updateApkFileUsesInternalCacheAndClearTempFilesCleansInternalAndLegacyExternal() {
        val context = RuntimeEnvironment.getApplication()
        val internalApk = UpdateChecker.updateApkFile(context)
        assertTrue(internalApk.absolutePath.startsWith(context.cacheDir.absolutePath))
        assertEquals("updates/update.apk", internalApk.relativeTo(context.cacheDir).path)

        val internalRoot = File(context.cacheDir, "update.apk")
        val externalDir = context.externalCacheDir!!
        val externalApk = File(externalDir, "updates/update.apk")
        val externalRoot = File(externalDir, "update.apk")

        for (file in listOf(internalApk, internalRoot, externalApk, externalRoot)) {
            file.parentFile?.mkdirs()
            file.writeBytes(byteArrayOf(1))
            assertTrue(file.exists())
        }

        UpdateChecker.clearTempFilesIfAny(context)

        for (file in listOf(internalApk, internalRoot, externalApk, externalRoot)) {
            assertFalse("Expected deleted: $file", file.exists())
        }
    }

    @Test
    fun downloadUpdateFailsClosedWhenChecksumMissingOrMismatchedAndSucceedsWhenValid() = runOnMainLooper {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup().get()
        val payload = "fake-apk-payload".toByteArray()
        val payloadSha = sha256Hex(payload)
        val apkFile = UpdateChecker.updateApkFile(activity)

        // 1. Missing sha256 fails closed without opening a connection and clears stale temp APK.
        apkFile.parentFile?.mkdirs()
        apkFile.writeBytes(byteArrayOf(9, 9))
        var opened = false
        val missingChecker = UpdateChecker(17, "geckoExcluded").apply {
            versionCheckResult = UpdateChecker.UpdateCheckResult(
                18, "1.2.8", "release", validUrl, arrayListOf(), arrayOf("release"), sha256 = null
            )
        }
        missingChecker.downloadUpdateInternal(
            activity,
            this,
            connectionOpener = { opened = true; FakeHttpURLConnection(it, 200, payload) },
            apkVerifier = { _, _ -> true },
            installerLauncher = { _, _ -> error("Installer must not launch") }
        )
        assertFalse(opened)
        assertFalse(apkFile.exists())
        assertEquals(activity.getString(R.string.update_missing_checksum), ShadowToast.getTextOfLatestToast())

        // 2. Disallowed URL fails closed without opening a connection.
        apkFile.parentFile?.mkdirs()
        apkFile.writeBytes(byteArrayOf(9, 9))
        val badUrlChecker = UpdateChecker(17, "geckoExcluded").apply {
            versionCheckResult = UpdateChecker.UpdateCheckResult(
                18, "1.2.8", "release", "https://evil.example/app.apk", arrayListOf(), arrayOf("release"), sha256 = payloadSha
            )
        }
        badUrlChecker.downloadUpdateInternal(
            activity,
            this,
            connectionOpener = { opened = true; FakeHttpURLConnection(it, 200, payload) },
            apkVerifier = { _, _ -> true },
            installerLauncher = { _, _ -> error("Installer must not launch") }
        )
        assertFalse(opened)
        assertFalse(apkFile.exists())
        assertEquals(activity.getString(R.string.update_invalid_url), ShadowToast.getTextOfLatestToast())

        // 3. Mismatched checksum deletes downloaded APK and does not run installer.
        val mismatchChecker = UpdateChecker(17, "geckoExcluded").apply {
            versionCheckResult = UpdateChecker.UpdateCheckResult(
                18, "1.2.8", "release", validUrl, arrayListOf(), arrayOf("release"), sha256 = "f".repeat(64)
            )
        }
        mismatchChecker.downloadUpdateInternal(
            activity,
            this,
            connectionOpener = { FakeHttpURLConnection(it, 200, payload) },
            apkVerifier = { _, _ -> error("Verifier must not run on checksum mismatch") },
            installerLauncher = { _, _ -> error("Installer must not launch") }
        )
        assertFalse(apkFile.exists())
        assertEquals(activity.getString(R.string.update_checksum_mismatch), ShadowToast.getTextOfLatestToast())

        // 4. Oversized Content-Length is rejected before streaming.
        val oversizedChecker = UpdateChecker(17, "geckoExcluded").apply {
            versionCheckResult = UpdateChecker.UpdateCheckResult(
                18, "1.2.8", "release", validUrl, arrayListOf(), arrayOf("release"), sha256 = payloadSha
            )
        }
        oversizedChecker.downloadUpdateInternal(
            activity,
            this,
            connectionOpener = { FakeHttpURLConnection(it, 200, payload, advertisedLength = 250L * 1024L * 1024L) },
            apkVerifier = { _, _ -> error("Verifier must not run on oversized download") },
            installerLauncher = { _, _ -> error("Installer must not launch") }
        )
        assertFalse(apkFile.exists())
        assertEquals(activity.getString(R.string.update_download_too_large), ShadowToast.getTextOfLatestToast())

        // 5. Matching checksum but failed APK verification deletes APK and does not launch installer.
        val verifyFailChecker = UpdateChecker(17, "geckoExcluded").apply {
            versionCheckResult = UpdateChecker.UpdateCheckResult(
                18, "1.2.8", "release", validUrl, arrayListOf(), arrayOf("release"), sha256 = payloadSha
            )
        }
        verifyFailChecker.downloadUpdateInternal(
            activity,
            this,
            connectionOpener = { FakeHttpURLConnection(it, 200, payload) },
            apkVerifier = { _, file ->
                assertTrue(file.readBytes().contentEquals(payload))
                false
            },
            installerLauncher = { _, _ -> error("Installer must not launch") }
        )
        assertFalse(apkFile.exists())
        assertEquals(activity.getString(R.string.update_verification_failed), ShadowToast.getTextOfLatestToast())

        // 6. Matching checksum and valid APK launches installer with internal cacheDir APK.
        var launchedFile: File? = null
        val okChecker = UpdateChecker(17, "geckoExcluded").apply {
            versionCheckResult = UpdateChecker.UpdateCheckResult(
                18, "1.2.8", "release", validUrl, arrayListOf(), arrayOf("release"), sha256 = payloadSha
            )
        }
        okChecker.downloadUpdateInternal(
            activity,
            this,
            connectionOpener = { FakeHttpURLConnection(it, 200, payload) },
            apkVerifier = { _, file -> file == apkFile && file.readBytes().contentEquals(payload) },
            installerLauncher = { _, file -> launchedFile = file }
        )
        assertEquals(apkFile, launchedFile)
        assertTrue(apkFile.exists())
    }

    @Test
    @Config(sdk = [30])
    fun verifyDownloadedApkChecksPackageVersionAndSignaturesOnApi28Plus() {
        runApkVerificationCases()
    }

    @Test
    @Config(sdk = [26])
    fun verifyDownloadedApkChecksPackageVersionAndSignaturesOnApi24To27() {
        runApkVerificationCases()
    }

    private fun runApkVerificationCases() {
        val context = RuntimeEnvironment.getApplication()
        val pm = context.packageManager
        val shadowPm = shadowOf(pm)
        val apkFile = UpdateChecker.updateApkFile(context).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val sigA = Signature("11223344")
        val sigB = Signature("55667788")
        val sigC = Signature("99aabbcc")

        shadowPm.installPackage(buildPackageInfo(context.packageName, 17L, arrayOf(sigA, sigB)))
        val checker = UpdateChecker(17, "geckoExcluded")

        // Valid upgrade with same certs in different order.
        shadowPm.setPackageArchiveInfo(
            apkFile.absolutePath,
            buildPackageInfo(context.packageName, 18L, arrayOf(sigB, sigA))
        )
        assertTrue(checker.verifyDownloadedApk(context, apkFile, pm, expectedVersionCode = 18))

        // Genuine APK that does not match the announced versionCode.
        assertFalse(checker.verifyDownloadedApk(context, apkFile, pm, expectedVersionCode = 19))

        // Null archive info.
        shadowPm.setPackageArchiveInfo(apkFile.absolutePath, null)
        assertFalse(checker.verifyDownloadedApk(context, apkFile, pm))

        // Wrong package name.
        shadowPm.setPackageArchiveInfo(
            apkFile.absolutePath,
            buildPackageInfo("com.evil.browser", 18L, arrayOf(sigA, sigB))
        )
        assertFalse(checker.verifyDownloadedApk(context, apkFile, pm))

        // Equal or older version code.
        shadowPm.setPackageArchiveInfo(
            apkFile.absolutePath,
            buildPackageInfo(context.packageName, 17L, arrayOf(sigA, sigB))
        )
        assertFalse(checker.verifyDownloadedApk(context, apkFile, pm))
        shadowPm.setPackageArchiveInfo(
            apkFile.absolutePath,
            buildPackageInfo(context.packageName, 16L, arrayOf(sigA, sigB))
        )
        assertFalse(checker.verifyDownloadedApk(context, apkFile, pm))

        // Mismatched signing cert.
        shadowPm.setPackageArchiveInfo(
            apkFile.absolutePath,
            buildPackageInfo(context.packageName, 18L, arrayOf(sigA, sigC))
        )
        assertFalse(checker.verifyDownloadedApk(context, apkFile, pm))

        // Missing signing cert.
        shadowPm.setPackageArchiveInfo(
            apkFile.absolutePath,
            buildPackageInfo(context.packageName, 18L, emptyArray())
        )
        assertFalse(checker.verifyDownloadedApk(context, apkFile, pm))
    }

    @Suppress("DEPRECATION")
    private fun buildPackageInfo(packageName: String, versionCode: Long, signatures: Array<Signature>): PackageInfo {
        val info = PackageInfo()
        info.packageName = packageName
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode = versionCode
            val signingInfo = SigningInfo()
            shadowOf(signingInfo).setSignatures(signatures)
            info.signingInfo = signingInfo
        } else {
            info.versionCode = versionCode.toInt()
            info.signatures = signatures
        }
        return info
    }

    private fun runOnMainLooper(block: suspend CoroutineScope.() -> Unit) {
        val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val done = AtomicBoolean(false)
        val error = AtomicReference<Throwable?>(null)
        mainScope.launch {
            try {
                block()
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                done.set(true)
            }
        }
        val deadline = System.currentTimeMillis() + 10_000L
        while (!done.get()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > deadline) {
                mainScope.cancel()
                throw AssertionError("Timed out waiting for coroutine on main looper")
            }
            Thread.sleep(5)
        }
        mainScope.cancel()
        error.get()?.let { throw it }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeHttpURLConnection(
        url: URL,
        private val status: Int,
        private val body: ByteArray = ByteArray(0),
        private val location: String? = null,
        private val advertisedLength: Long = body.size.toLong()
    ) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = status
        override fun getResponseMessage(): String = if (status == 200) "OK" else "Redirect"
        override fun getContentLengthLong(): Long = advertisedLength
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
        override fun getHeaderField(name: String?): String? =
            if ("Location".equals(name, ignoreCase = true)) location else null
    }
}
