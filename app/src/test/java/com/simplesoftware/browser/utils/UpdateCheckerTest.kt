package com.simplesoftware.browser.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Each update-channel variant key gets only its own APKs from the version file.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {
    private val versionFile = """
        {
          "channels": [
            {
              "name": "release",
              "latestVersionName": "v3.0.0",
              "latestVersionCode": 80,
              "minAPI": 24,
              "url": "https://example.com/simple-browser-3.0.0-generic-geckoExcluded.apk",
              "variants": {
                "geckoIncluded": {
                  "minAPI": 26,
                  "url": "https://example.com/simple-browser-3.0.0-generic-geckoIncluded-armeabi-v7a.apk",
                  "urls": [
                    "https://example.com/simple-browser-3.0.0-generic-geckoIncluded-arm64-v8a.apk",
                    "https://example.com/simple-browser-3.0.0-generic-geckoIncluded-x86_64.apk"
                  ]
                }
              }
            },
            {
              "name": "beta",
              "latestVersionName": "v3.1.0",
              "latestVersionCode": 81,
              "minAPI": 24,
              "url": "https://example.com/simple-browser-3.1.0-generic-geckoExcluded.apk"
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
        assertEquals("https://example.com/simple-browser-3.0.0-generic-geckoExcluded.apk", result.url)
    }

    @Test
    fun geckoVariantGetsItsOwnApkForTheAbi() {
        val result = parse("geckoIncluded", "release")
        assertEquals(80, result.latestVersionCode)
        assertEquals("https://example.com/simple-browser-3.0.0-generic-geckoIncluded-arm64-v8a.apk", result.url)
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
        assertEquals(listOf("release", "beta"), result.availableChannels.toList())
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
                  "url": "https://example.com/simple-browser-1.2.5-generic.apk"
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
        assertEquals("- Inicialização mais rápida", entry.changesFor(java.util.Locale.forLanguageTag("pt-BR")))
        assertEquals("- Inicio más rápido", entry.changesFor(java.util.Locale.forLanguageTag("es-AR")))
        assertEquals("- Faster startup", entry.changesFor(java.util.Locale.GERMANY))
    }

    @Test
    fun showUpdateDialogDisplaysVersionSummaryLocalizedNotesAndFallback() {
        val activity = org.robolectric.Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java)
            .also { it.get().setTheme(com.simplesoftware.browser.R.style.AppTheme) }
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
                  "url": "https://example.com/simple-browser-1.2.5-generic.apk"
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
            locale = java.util.Locale.forLanguageTag("pt-BR")
        )!!
        val summary = dialog.findViewById<android.widget.TextView>(com.simplesoftware.browser.R.id.tvVersionSummary)!!
        val changes = dialog.findViewById<android.widget.TextView>(com.simplesoftware.browser.R.id.tvChanges)!!
        assertEquals(android.view.View.VISIBLE, summary.visibility)
        assertEquals("Version 1.2.5 (installed: 1.2.3)", summary.text.toString())
        assertEquals("1.2.5\n•\u00A0Notas em português", changes.text.toString())
        dialog.dismiss()

        // Fallback when no changelog entry has versionCode > currentVersionCode
        checker.versionCheckResult = UpdateChecker.UpdateCheckResult(
            14, "1.2.5", "release", "https://example.com/app.apk", arrayListOf(), arrayOf("release")
        )
        val fallbackDialog = checker.showUpdateDialog(activity, callback, currentVersionName = "1.2.3")!!
        val fallbackText = fallbackDialog.findViewById<android.widget.TextView>(com.simplesoftware.browser.R.id.tvChanges)!!.text.toString()
        assertEquals(activity.getString(com.simplesoftware.browser.R.string.update_default_notes), fallbackText)
        fallbackDialog.dismiss()
    }
}
