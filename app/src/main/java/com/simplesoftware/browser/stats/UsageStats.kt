package com.simplesoftware.browser.stats

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** All that can be told about the use of the app. An event carries no text, address or file name. */
enum class UsageEvent(val id: String) {
    /** The browser was shown; at most once a day */
    APP_OPENED("app_opened"),
    /** A video started in the built-in player */
    VIDEO_PLAYED("video_played"),
    DOWNLOAD_STARTED("download_started"),
    /** A search by voice gave a text */
    VOICE_SEARCH_USED("voice_search_used")
}

/** What goes with every event: the app and the kind of interface, nothing about the user or the device model */
data class UsageContext(
    val versionName: String,
    /** The app store flavor */
    val build: String,
    val debug: Boolean,
    /** "tv" or "phone" */
    val interfaceMode: String,
    val androidApi: Int
)

/**
 * The usage statistics: on by default, after a notice that tells what is sent and can turn them off, and never
 * in the `foss` build. They can be changed at any time (Settings, About).
 *
 * Nothing is sent or stored before the notice is answered ([noticeNeeded]). [prefs] hold a random id while the
 * statistics are on; turning them off deletes it and keeps only that they are off, so that the notice does not
 * come back. The file is left out of backups (`backup_rules.xml`): another device shows the notice itself.
 * Nothing is recorded in incognito mode. An event that can not be sent is dropped: the device keeps no list of
 * what was used.
 *
 * @param available whether this build has the statistics at all
 * @param send sends the body of a request, throws [IOException] when it fails
 */
class UsageStats(
    private val available: Boolean,
    private val token: String,
    private val scope: CoroutineScope,
    prefsProvider: () -> SharedPreferences,
    private val isIncognito: () -> Boolean,
    private val usageContext: () -> UsageContext,
    private val send: (ByteArray) -> Unit,
    private val today: () -> Long = { TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()) },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    companion object {
        const val PREFS_NAME = "usage_stats"
        private const val ID_KEY = "id"
        private const val OFF_KEY = "off"
        private const val LAST_OPENED_DAY_KEY = "last_opened_day"
    }

    private val prefs by lazy(prefsProvider)

    /** The notice was not answered yet: nothing is sent until it is */
    val noticeNeeded: Boolean
        get() = available && !prefs.contains(ID_KEY) && !prefs.contains(OFF_KEY)

    /** The statistics are sent. False until the notice is answered; setting it is an answer too. */
    var enabled: Boolean
        get() = available && prefs.contains(ID_KEY)
        set(value) {
            if (!available || (value == enabled && !noticeNeeded)) return
            val edit = prefs.edit().clear()
            if (value) edit.putString(ID_KEY, UUID.randomUUID().toString()) else edit.putBoolean(OFF_KEY, true)
            edit.apply()
        }

    /** Sends the [event] if they are on and this is not incognito mode. Returns at once. */
    fun record(event: UsageEvent) {
        if (!available || isIncognito()) return
        scope.launch(dispatcher) {
            val id = prefs.getString(ID_KEY, null) ?: return@launch
            if (event == UsageEvent.APP_OPENED && !takeToday()) return@launch
            try {
                send(body(event, id))
            } catch (_: IOException) {
                //offline or refused: dropped; the opening is told the next time the browser is shown
                if (event == UsageEvent.APP_OPENED) prefs.edit().remove(LAST_OPENED_DAY_KEY).apply()
            }
        }
    }

    /** Whether the app was not opened yet today; it was after this call */
    @Synchronized
    private fun takeToday(): Boolean {
        val day = today()
        if (prefs.getLong(LAST_OPENED_DAY_KEY, -1) == day) return false
        prefs.edit().putLong(LAST_OPENED_DAY_KEY, day).apply()
        return true
    }

    private fun body(event: UsageEvent, id: String): ByteArray {
        val context = usageContext()
        val properties = JSONObject()
            .put("app_version", context.versionName)
            .put("build", context.build)
            .put("debug", context.debug)
            .put("interface", context.interfaceMode)
            .put("android_api", context.androidApi)
            //no profile of a person, and no place looked up from the IP address
            .put("\$process_person_profile", false)
            .put("\$geoip_disable", true)
        return JSONObject()
            .put("api_key", token)
            .put("event", event.id)
            .put("distinct_id", id)
            .put("properties", properties)
            .toString().toByteArray()
    }
}
