package com.simplesoftware.browser.utils

import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class ReleaseNotesFormatterTest {
    @Test
    fun markdownIsFormattedCleanlyAndHtmlIsEscaped() {
        val markdown = """
            # What's new

            ## 1.2.5 (2026-12-29)

            - **Faster** startup using `cache` & video/*
            * Fixed <tag> rendering
        """.trimIndent()

        val html = ReleaseNotesFormatter.formatMarkdownToHtml(markdown)
        assertFalse("Top-level title should be skipped: $html", html.contains("What's new"))
        assertTrue(html.contains("<b>1.2.5 (2026-12-29)</b><br>"))
        assertTrue(html.contains("&#8226;&nbsp;<b>Faster</b> startup using cache &amp; video/*"))
        assertTrue(html.contains("&#8226;&nbsp;Fixed &lt;tag&gt; rendering"))
        assertFalse("Raw backticks must not appear: $html", html.contains('`'))
        assertFalse("Raw bold markers must not appear: $html", html.contains("**"))
    }

    @Test
    fun changelogEntriesAreSortedNewestFirstFilteredAndLocalized() {
        val entries = listOf(
            UpdateChecker.ChangelogEntry(
                versionCode = 10,
                versionName = "1.2.2",
                changes = "- Old version"
            ),
            UpdateChecker.ChangelogEntry(
                versionCode = 12,
                versionName = "1.2.3",
                changes = "- English 1.2.3",
                localizedChanges = mapOf("pt" to "- Português 1.2.3")
            ),
            UpdateChecker.ChangelogEntry(
                versionCode = 14,
                versionName = "1.2.5",
                changes = "- English 1.2.5",
                localizedChanges = mapOf("pt" to "- Português 1.2.5", "es" to "- Español 1.2.5")
            )
        )

        val ptText = ReleaseNotesFormatter.formatChangelogToSpanned(
            entries,
            currentVersionCode = 10,
            locale = Locale.forLanguageTag("pt-BR")
        ).toString()

        assertFalse("Already installed version must be omitted", ptText.contains("1.2.2"))
        val idx125 = ptText.indexOf("1.2.5")
        val idx123 = ptText.indexOf("1.2.3")
        assertTrue("Expected 1.2.5 before 1.2.3: $ptText", idx125 in 0 until idx123)
        assertTrue(ptText.contains("Português 1.2.5"))
        assertTrue(ptText.contains("Português 1.2.3"))
    }

    @Test
    fun assetCandidatesPreferExactTagThenLanguageThenDefault() {
        assertEquals(
            listOf("notices/WHATS_NEW.pt-br.md", "notices/WHATS_NEW.pt.md", "notices/WHATS_NEW.md"),
            ReleaseNotesFormatter.assetCandidatesForLocale("notices/WHATS_NEW.md", Locale.forLanguageTag("pt-BR"))
        )
        assertEquals(
            listOf("notices/WHATS_NEW.id-id.md", "notices/WHATS_NEW.id.md", "notices/WHATS_NEW.md"),
            ReleaseNotesFormatter.assetCandidatesForLocale("notices/WHATS_NEW.md", Locale.forLanguageTag("in-ID"))
        )
    }

    @Test
    fun bundledWhatsNewAssetsLoadForSupportedLocales() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup().get()
        val pt = ReleaseNotesFormatter.loadAssetForLocale(activity, "notices/WHATS_NEW.md", Locale.forLanguageTag("pt-BR"))
        val es = ReleaseNotesFormatter.loadAssetForLocale(activity, "notices/WHATS_NEW.md", Locale.forLanguageTag("es-MX"))
        val fr = ReleaseNotesFormatter.loadAssetForLocale(activity, "notices/WHATS_NEW.md", Locale.FRANCE)
        assertTrue(pt.contains("Novidades"))
        assertTrue(es.contains("Novedades"))
        assertTrue(fr.contains("What's new"))
    }
}
