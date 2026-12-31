package com.simplesoftware.browser.utils

import android.content.Context
import android.text.Spanned
import androidx.core.text.HtmlCompat
import java.util.Locale

/**
 * Formats user-facing release notes (from `WHATS_NEW*.md` or `latest_version.json`) into clean,
 * escaped HTML/Spanned text without leaking raw Markdown syntax or unescaped HTML into dialogs.
 */
object ReleaseNotesFormatter {
    private val HEADING_REGEX = Regex("^(#{1,6})\\s+(.+)$")
    private val BULLET_REGEX = Regex("^[-*]\\s+(.+)$")
    private val BOLD_REGEX = Regex("\\*\\*([^*\\n]+)\\*\\*")
    private val INLINE_CODE_REGEX = Regex("`([^`\\n]+)`")
    private val TRAILING_BR_REGEX = Regex("(?:<br>)+$")

    /** Formats a standalone Markdown document (such as `notices/WHATS_NEW.md`) into HTML. */
    fun formatMarkdownToHtml(markdown: String): String {
        val out = StringBuilder()
        var lastWasBreak = true
        var hasContent = false
        for (rawLine in markdown.split('\n')) {
            val line = rawLine.trimEnd('\r').trim()
            if (line.isEmpty()) {
                if (hasContent && !lastWasBreak) {
                    out.append("<br>")
                    lastWasBreak = true
                }
                continue
            }
            val heading = HEADING_REGEX.matchEntire(line)
            if (heading != null) {
                val level = heading.groupValues[1].length
                val title = heading.groupValues[2].trim()
                // Skip the top-level document title because the dialog already displays it.
                if (level == 1) continue
                if (hasContent && !lastWasBreak) {
                    out.append("<br>")
                }
                out.append("<b>").append(formatInline(escapeHtml(title))).append("</b><br>")
                hasContent = true
                lastWasBreak = true
                continue
            }
            val bullet = BULLET_REGEX.matchEntire(line)
            if (bullet != null) {
                out.append("&#8226;&nbsp;")
                    .append(formatInline(escapeHtml(bullet.groupValues[1].trim())))
                    .append("<br>")
                hasContent = true
                lastWasBreak = false
                continue
            }
            out.append(formatInline(escapeHtml(line))).append("<br>")
            hasContent = true
            lastWasBreak = false
        }
        return out.toString().replace(TRAILING_BR_REGEX, "")
    }

    fun formatMarkdownToSpanned(markdown: String): Spanned =
        HtmlCompat.fromHtml(formatMarkdownToHtml(markdown), HtmlCompat.FROM_HTML_MODE_LEGACY)

    /**
     * Formats all changelog entries newer than [currentVersionCode], newest first, using localized
     * text for [locale] when present.
     */
    fun formatChangelogHtml(
        entries: List<UpdateChecker.ChangelogEntry>,
        currentVersionCode: Int,
        locale: Locale = Locale.getDefault()
    ): String {
        val relevant = entries
            .filter { it.versionCode > currentVersionCode }
            .sortedByDescending { it.versionCode }
        if (relevant.isEmpty()) return ""
        val sections = relevant.mapNotNull { entry ->
            val body = formatMarkdownToHtml(entry.changesFor(locale))
            if (body.isEmpty()) return@mapNotNull null
            "<b>${escapeHtml(entry.versionName)}</b><br>$body"
        }
        return sections.joinToString("<br><br>")
    }

    fun formatChangelogToSpanned(
        entries: List<UpdateChecker.ChangelogEntry>,
        currentVersionCode: Int,
        locale: Locale = Locale.getDefault()
    ): Spanned =
        HtmlCompat.fromHtml(
            formatChangelogHtml(entries, currentVersionCode, locale),
            HtmlCompat.FROM_HTML_MODE_LEGACY
        )

    /**
     * Returns candidate asset paths ordered from most specific locale match to the default [basePath].
     * For example, `notices/WHATS_NEW.md` with `pt_BR` yields `WHATS_NEW.pt-br.md`, `WHATS_NEW.pt.md`,
     * and `WHATS_NEW.md`.
     */
    fun assetCandidatesForLocale(basePath: String, locale: Locale): List<String> {
        val dot = basePath.lastIndexOf('.')
        if (dot <= basePath.lastIndexOf('/')) return listOf(basePath)
        val prefix = basePath.substring(0, dot)
        val ext = basePath.substring(dot)
        val language = normalizeLanguage(locale.language.lowercase(Locale.ROOT))
        val country = locale.country.lowercase(Locale.ROOT)
        val candidates = ArrayList<String>(3)
        if (language.isNotEmpty() && country.isNotEmpty()) {
            candidates += "$prefix.$language-$country$ext"
        }
        if (language.isNotEmpty()) {
            candidates += "$prefix.$language$ext"
        }
        candidates += basePath
        return candidates.distinct()
    }

    /** Reads the best matching localized asset for [basePath], falling back to [basePath]. */
    fun loadAssetForLocale(
        context: Context,
        basePath: String,
        locale: Locale = Locale.getDefault()
    ): String {
        val slash = basePath.lastIndexOf('/')
        val dir = if (slash >= 0) basePath.substring(0, slash) else ""
        val available = runCatching { context.assets.list(dir)?.toSet() }.getOrNull().orEmpty()
        val chosen = assetCandidatesForLocale(basePath, locale).firstOrNull { candidate ->
            val fileName = if (slash >= 0) candidate.substring(slash + 1) else candidate
            available.isEmpty() || fileName in available
        } ?: basePath
        return context.assets.open(chosen).bufferedReader().use { it.readText() }
    }

    internal fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun formatInline(escapedLine: String): String = escapedLine
        .replace(BOLD_REGEX) { "<b>${it.groupValues[1]}</b>" }
        .replace(INLINE_CODE_REGEX) { it.groupValues[1] }

    private fun normalizeLanguage(language: String): String = when (language) {
        "in" -> "id"
        "iw" -> "he"
        "ji" -> "yi"
        else -> language
    }
}
