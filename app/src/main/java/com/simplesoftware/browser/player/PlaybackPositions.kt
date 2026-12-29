package com.simplesoftware.browser.player

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.simplesoftware.browser.webengine.PageVideo
import org.json.JSONArray

/**
 * Where the built-in player stopped in each video, so that the same video goes on from there when it is opened
 * again. The positions live in a [SharedPreferences] file of their own, one entry per video, and only the
 * [MAX_ENTRIES] videos used last are kept.
 *
 * A video is known by the host of its page, the address of its frame without the fragment, the title of its
 * frame and the path of its address without the query, which stay the same when the address of the stream
 * changes only in its query (signed or expiring addresses of a CDN). The address of the frame and the path
 * tell apart two videos of the same frame, or of different pages with the same title. When the host or the
 * title is missing, the address of the page, else the address of the video, is used instead.
 */
class PlaybackPositions(private val prefs: SharedPreferences) {
    /** What to do with the saved position of a video at [positionMs] */
    enum class Update { SAVE, REMOVE, KEEP }

    private var cachedRecent: MutableList<String>? = null

    /** The saved position of [video] in milliseconds, or null if there is none */
    fun load(video: PageVideo): Long? {
        val key = keyOf(video)
        if (!prefs.contains(entryKey(key))) return null
        return prefs.getLong(entryKey(key), 0L).takeIf { it > 0 }
    }

    /** Saves [positionMs] for [video]; the video least recently used goes away when there are more than [MAX_ENTRIES] */
    fun save(video: PageVideo, positionMs: Long) {
        val key = keyOf(video)
        val entry = entryKey(key)
        val recent = ensureRecentKeys()
        val alreadyLast = recent.lastOrNull() == key
        val orderNeedsWrite = !alreadyLast || recent.size > MAX_ENTRIES
        if (!orderNeedsWrite && prefs.contains(entry) && prefs.getLong(entry, Long.MIN_VALUE) == positionMs) {
            return
        }
        val edit = prefs.edit().putLong(entry, positionMs)
        if (orderNeedsWrite) {
            if (!alreadyLast) {
                recent.remove(key)
                recent.add(key)
            }
            if (recent.size > MAX_ENTRIES) {
                val excess = recent.size - MAX_ENTRIES
                for (i in 0 until excess) {
                    edit.remove(entryKey(recent[i]))
                }
                recent.subList(0, excess).clear()
            }
            edit.putString(KEY_RECENT, JSONArray(recent).toString())
        }
        edit.apply()
    }

    /** Forgets the saved position of [video] */
    fun remove(video: PageVideo) {
        val key = keyOf(video)
        val entry = entryKey(key)
        if (!prefs.contains(entry)) return
        val recent = ensureRecentKeys()
        val removedFromRecent = recent.remove(key)
        val edit = prefs.edit().remove(entry)
        if (removedFromRecent) {
            edit.putString(KEY_RECENT, JSONArray(recent).toString())
        }
        edit.apply()
    }

    private fun ensureRecentKeys(): MutableList<String> {
        cachedRecent?.let { return it }
        val raw = prefs.getString(KEY_RECENT, null)
        val loaded = if (raw == null) {
            ArrayList()
        } else {
            val array = try { JSONArray(raw) } catch (e: org.json.JSONException) { null }
            if (array == null) {
                ArrayList()
            } else {
                val list = ArrayList<String>(array.length())
                for (i in 0 until array.length()) {
                    val k = array.getString(i)
                    if (prefs.contains(entryKey(k))) list.add(k)
                }
                list
            }
        }
        cachedRecent = loaded
        return loaded
    }

    /** The keys of the saved videos, the least recently used first */
    internal fun recentKeys(): List<String> = ArrayList(ensureRecentKeys())

    companion object {
        const val PREFS_NAME = "playback_positions"
        internal const val MAX_ENTRIES = 100
        private const val KEY_RECENT = "recent"
        private const val ENTRY_PREFIX = "position:"

        /** Only from this position on is a video worth going on with */
        const val MIN_POSITION_MS = 5_000L
        /** From this share of the duration on the video counts as watched */
        const val WATCHED_FRACTION = 0.95
        /** How often the position is saved while the video plays */
        const val SAVE_INTERVAL_MS = 20_000L

        fun open(context: Context): PlaybackPositions =
            PlaybackPositions(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        private fun entryKey(key: String) = ENTRY_PREFIX + key

        private fun hostOf(url: String?): String? =
            url?.takeIf { it.isNotBlank() }?.let { Uri.parse(it).host }?.takeIf { it.isNotBlank() }?.lowercase()

        fun keyOf(video: PageVideo): String {
            val pageUrl = video.pageUrl?.trim()?.takeIf { it.isNotEmpty() }
            val host = hostOf(pageUrl) ?: hostOf(video.url)
            val title = video.title?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                host != null && title != null ->
                    "host-title:$host|${pageUrl?.let(::pageOf) ?: ""}|$title|${pathOf(video.url)}"
                pageUrl != null -> "page:$pageUrl"
                else -> "media:${video.url}"
            }
        }

        /** The address of the frame without its fragment, its scheme and host in lower case */
        private fun pageOf(pageUrl: String): String {
            val page = pageUrl.substringBefore('#')
            val schemeEnd = page.indexOf("://")
            if (schemeEnd < 0) return page
            val authorityEnd = page.indexOf('/', schemeEnd + 3).takeIf { it >= 0 } ?: page.length
            return page.substring(0, authorityEnd).lowercase() + page.substring(authorityEnd)
        }

        /** The address of the video without its query and fragment: the part a signed address keeps */
        private fun pathOf(url: String): String = url.substringBefore('#').substringBefore('?')

        /**
         * Live streams are not saved. A video that ended, or reached [WATCHED_FRACTION] of its duration, is
         * forgotten, so that it starts again from the beginning. Before [MIN_POSITION_MS] nothing changes.
         */
        fun updateFor(positionMs: Long, durationMs: Long?, live: Boolean, ended: Boolean): Update = when {
            live -> Update.KEEP
            ended -> Update.REMOVE
            durationMs != null && durationMs > 0 && positionMs >= durationMs * WATCHED_FRACTION -> Update.REMOVE
            positionMs >= MIN_POSITION_MS -> Update.SAVE
            else -> Update.KEEP
        }

        /**
         * The position to start [savedMs] from, or null to start at the beginning: a saved position before
         * [MIN_POSITION_MS], at or past the end, or in the watched part of a video of known [durationMs].
         */
        fun resumePosition(savedMs: Long?, durationMs: Long?, live: Boolean = false): Long? {
            if (savedMs == null || live || savedMs < MIN_POSITION_MS) return null
            if (durationMs != null && durationMs > 0 &&
                (savedMs >= durationMs || savedMs >= durationMs * WATCHED_FRACTION)) return null
            return savedMs
        }
    }
}
