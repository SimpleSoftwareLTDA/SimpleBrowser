package com.simplesoftware.browser

import android.annotation.SuppressLint
import android.content.SharedPreferences
import com.simplesoftware.browser.net.ProxySettings
import com.simplesoftware.browser.utils.Utils
import com.simplesoftware.browser.utils.observable.ObservableValue
import com.simplesoftware.browser.webengine.SiteView

/**
 * The settings of the app. [credentialsPrefs] keeps the secrets (the login of the proxy): its file is left out
 * of backups.
 */
class Config(
    val prefs: SharedPreferences,
    credentialsPrefsProvider: () -> SharedPreferences = { prefs }
) {
    constructor(prefs: SharedPreferences, credentialsPrefs: SharedPreferences) : this(prefs, { credentialsPrefs })

    private val credentialsPrefs: SharedPreferences by lazy(credentialsPrefsProvider)
    private val defaultAutoCheckUpdates: Boolean by lazy { Utils.isInstalledByAPK(AppContext.get()) }
    companion object {
        const val SEARCH_ENGINE_URL_PREF_KEY = "search_engine_url"
        const val SEARCH_ENGINE_AS_HOME_PAGE_KEY = "search_engine_as_home_page"
        const val HOME_PAGE_KEY = "home_page"
        /** The default site view of older versions: true for desktop, false for mobile */
        const val LEGACY_DEFAULT_SITE_VIEW_KEY = "default_desktop_view"
        const val DEFAULT_SITE_VIEW_KEY = "default_site_view"
        const val USER_AGENT_KEY = "user_agent"
        /** In the User-Agents of old versions, which should not be kept */
        private const val LEGACY_USER_AGENT_PREFIX = "Simple Browser/1.0 "
        const val THEME_KEY = "theme"
        const val INTERFACE_MODE_KEY = "interface_mode"
        const val LAST_UPDATE_USER_NOTIFICATION_TIME_KEY = "last_update_notif"
        const val AUTO_CHECK_UPDATES_KEY = "auto_check_updates"
        const val UPDATE_CHANNEL_KEY = "update_channel"
        const val HOME_URL_ALIAS = "about:home"
        const val KEEP_SCREEN_ON_KEY = "keep_screen_on"
        const val MATCH_FRAME_RATE_KEY = "match_frame_rate"
        const val PLAYER_PLAYBACK_SPEED_KEY = "player_playback_speed"
        const val PAGE_VIDEO_HINT_KEY = "page_video_hint"
        const val PHONE_TYPING_HINT_TIMES_SHOWN_KEY = "phone_typing_hint_times_shown"
        /** When true, analog stick / hat axes from generic motion events are not translated to DPAD keys. */
        const val DISABLE_MOTION_AXES_DPAD_NAVIGATION_KEY = "disable_motion_axes_dpad_navigation"
        /** Percent of built-in default (100 = default). Range [CURSOR_PHYSICS_PERCENT_MIN], [CURSOR_PHYSICS_PERCENT_MAX]. */
        const val CURSOR_MAX_SPEED_PERCENT_KEY = "cursor_max_speed_percent"
        const val CURSOR_ACCELERATION_PERCENT_KEY = "cursor_acceleration_percent"
        const val CURSOR_PHYSICS_PERCENT_MIN = 25
        const val CURSOR_PHYSICS_PERCENT_MAX = 200
        const val INCOGNITO_MODE_KEY = "incognito_mode"
        const val INCOGNITO_MODE_HINT_SUPPRESS_KEY = "incognito_mode_hint_suppress"
        const val DIRECT_NAVIGATION_MODE_HINT_SUPPRESS_KEY = "direct_navigation_mode_hint_suppress"
        const val HOME_PAGE_MODE = "home_page_mode"
        const val HOME_PAGE_SUGGESTIONS_MODE = "home_page_suggestions_mode"
        const val ALLOW_AUTOPLAY_MEDIA = "allow_autoplay_media"
        const val WEBVIEW_USE_ALGORITHMIC_DARKENING_WITH_DARK_UI_MODE_KEY =
            "webview_use_algorithmic_darkening_with_dark_ui_mode"
        const val WEB_ENGINE_DEBUG_KEY = "web_engine_debug"
        const val INITIAL_BOOKMARKS_SUGGESTIONS_LOADED = "initial_bookmarks_suggestions_loaded"
        const val ADBLOCK_ENABLED_PREF_KEY = "adblock_enabled"
        const val TRACKING_PROTECTION_KEY = "tracking_protection"
        const val APP_WEB_EXTENSION_VERSION_KEY = "app_web_extension_version"
        const val APP_VERSION_CODE_MARK_KEY = "app_version_code_mark"
        const val PROXY_ENABLED_KEY = "proxy_enabled"
        const val PROXY_TYPE_KEY = "proxy_type"
        const val PROXY_HOST_KEY = "proxy_host"
        const val PROXY_PORT_KEY = "proxy_port"
        const val PROXY_USERNAME_KEY = "proxy_username"
        const val PROXY_PASSWORD_KEY = "proxy_password"
        const val DOWNLOAD_FOLDER_URI_KEY = "download_folder_uri"
        const val DOWNLOAD_FOLDER_NAME_KEY = "download_folder_name"
        const val CHANNEL_BOOKMARKS_KEY = "channel_bookmarks"
        const val CHANNEL_BOOKMARKS_SOURCE_KEY = "channel_bookmarks_source"
        const val CHANNEL_BOOKMARKS_FOLDER_KEY = "channel_bookmarks_folder"
        const val CHANNEL_TABS_KEY = "channel_tabs"
        const val CHANNEL_DOWNLOADS_KEY = "channel_downloads"
        const val HOME_CHANNELS_MAY_EXIST_KEY = "home_channels_may_exist"
        const val LEGACY_INCOGNITO_CLEANUP_DONE_KEY = "legacy_incognito_cleanup_done"
        /** The prefs of [credentialsPrefs] (the file `credentials.xml`), left out of backups (`backup_rules.xml`) */
        const val CREDENTIALS_PREFS_NAME = "credentials"

        val SearchEnginesTitles = arrayOf("Google", "Bing", "Yahoo!", "DuckDuckGo", "Yandex", "Startpage", "Custom")
        val SearchEnginesNames = arrayOf("google", "bing", "yahoo", "ddg", "yandex", "startpage", "custom")
        val SearchEnginesURLs = listOf("https://www.google.com/search?q=[query]", "https://www.bing.com/search?q=[query]",
            "https://search.yahoo.com/search?p=[query]", "https://duckduckgo.com/?q=[query]",
            "https://yandex.com/search/?text=[query]", "https://www.startpage.com/sp/search?query=[query]", "")
        const val HOME_PAGE_URL = "https://sb.robsoncassiano.software/appcontent/home/"
    }

    enum class Theme {
        SYSTEM, WHITE, BLACK;
    }

    /** The look of the browser screen: picked from the device (Auto) or chosen */
    enum class InterfaceMode {
        AUTO, TV, PHONE
    }

    enum class HomePageMode {
        HOME_PAGE, SEARCH_ENGINE, CUSTOM, BLANK
    }

    enum class HomePageLinksMode {
        BOOKMARKS, LATEST_HISTORY, MOST_VISITED
    }

    /** The bookmarks the channel of the TV home screen shows */
    enum class ChannelBookmarksSource {
        /** The bookmarks of the built-in home page */
        HOME_PAGE,
        /** The bookmarks of [channelBookmarksFolder], without its folders */
        FOLDER,
        /** All bookmarks of all folders and of the home page */
        ALL
    }

    var incognitoMode: Boolean
        get() = prefs.getBoolean(INCOGNITO_MODE_KEY, false)
        @SuppressLint("ApplySharedPref")
        set(value) {
            prefs.edit().putBoolean(INCOGNITO_MODE_KEY, value).commit()
        }

    var incognitoModeHintSuppress: Boolean
        get() = prefs.getBoolean(INCOGNITO_MODE_HINT_SUPPRESS_KEY, false)
        set(value) {
            prefs.edit().putBoolean(INCOGNITO_MODE_HINT_SUPPRESS_KEY, value).apply()
        }

    var directNavigationModeHintSuppress: Boolean
        get() = prefs.getBoolean(DIRECT_NAVIGATION_MODE_HINT_SUPPRESS_KEY, false)
        set(value) {
            prefs.edit().putBoolean(DIRECT_NAVIGATION_MODE_HINT_SUPPRESS_KEY, value).apply()
        }

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEEP_SCREEN_ON_KEY, false)
        set(value) {
            prefs.edit().putBoolean(KEEP_SCREEN_ON_KEY, value).apply()
        }

    /** The built-in player switches the display to the frame rate of the video (the screen blanks for a moment) */
    var matchFrameRate: Boolean
        get() = prefs.getBoolean(MATCH_FRAME_RATE_KEY, false)
        set(value) {
            prefs.edit().putBoolean(MATCH_FRAME_RATE_KEY, value).apply()
        }

    /**
     * The playback speed the user chose last in the built-in player, as stored; null while none was chosen.
     * A value of another type (a damaged or foreign prefs file) counts as none.
     */
    var playerPlaybackSpeed: Float?
        get() = try {
            if (prefs.contains(PLAYER_PLAYBACK_SPEED_KEY)) prefs.getFloat(PLAYER_PLAYBACK_SPEED_KEY, 1f) else null
        } catch (e: ClassCastException) {
            null
        }
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(PLAYER_PLAYBACK_SPEED_KEY) else putFloat(PLAYER_PLAYBACK_SPEED_KEY, value)
            }.apply()
        }

    /** The TV tells about a found video of the page that starts to play in the page (the hint plate) */
    var pageVideoHint: Boolean
        get() = prefs.getBoolean(PAGE_VIDEO_HINT_KEY, true)
        set(value) {
            prefs.edit().putBoolean(PAGE_VIDEO_HINT_KEY, value).apply()
        }

    /** How many times the TV told how to type with the phone */
    var phoneTypingHintTimesShown: Int
        get() = prefs.getInt(PHONE_TYPING_HINT_TIMES_SHOWN_KEY, 0)
        set(value) {
            prefs.edit().putInt(PHONE_TYPING_HINT_TIMES_SHOWN_KEY, value).apply()
        }

    var disableMotionAxesDpadNavigation: Boolean
        get() = prefs.getBoolean(DISABLE_MOTION_AXES_DPAD_NAVIGATION_KEY, false)
        set(value) {
            prefs.edit().putBoolean(DISABLE_MOTION_AXES_DPAD_NAVIGATION_KEY, value).apply()
        }

    @Volatile
    private var cachedCursorMaxSpeedPercent: Int = prefs.getInt(CURSOR_MAX_SPEED_PERCENT_KEY, 100)
        .coerceIn(CURSOR_PHYSICS_PERCENT_MIN, CURSOR_PHYSICS_PERCENT_MAX)

    /** Virtual cursor max speed as a percent of the default (screen-width–based) cap. */
    var cursorMaxSpeedPercent: Int
        get() = cachedCursorMaxSpeedPercent
        set(value) {
            val coerced = value.coerceIn(CURSOR_PHYSICS_PERCENT_MIN, CURSOR_PHYSICS_PERCENT_MAX)
            cachedCursorMaxSpeedPercent = coerced
            prefs.edit().putInt(CURSOR_MAX_SPEED_PERCENT_KEY, coerced).apply()
        }

    @Volatile
    private var cachedCursorAccelerationPercent: Int = prefs.getInt(CURSOR_ACCELERATION_PERCENT_KEY, 100)
        .coerceIn(CURSOR_PHYSICS_PERCENT_MIN, CURSOR_PHYSICS_PERCENT_MAX)

    /** Virtual cursor acceleration as a percent of the default ramp-up per frame. */
    var cursorAccelerationPercent: Int
        get() = cachedCursorAccelerationPercent
        set(value) {
            val coerced = value.coerceIn(CURSOR_PHYSICS_PERCENT_MIN, CURSOR_PHYSICS_PERCENT_MAX)
            cachedCursorAccelerationPercent = coerced
            prefs.edit().putInt(CURSOR_ACCELERATION_PERCENT_KEY, coerced).apply()
        }

    var theme = object : ObservableValue<Theme>(Theme.SYSTEM) {
        override var value: Theme = Theme.entries[prefs.getInt(THEME_KEY, 0)]
            set(value) {
                prefs.edit().putInt(THEME_KEY, value.ordinal).apply()
                field = value
                notifyObservers()
            }
    }

    var interfaceMode: InterfaceMode
        get() = InterfaceMode.entries.getOrElse(prefs.getInt(INTERFACE_MODE_KEY, 0)) { InterfaceMode.AUTO }
        set(value) {
            prefs.edit().putInt(INTERFACE_MODE_KEY, value.ordinal).apply()
        }

    @Volatile
    private var cachedHomePageMode: HomePageMode? = null

    var homePageMode: HomePageMode
        get() = cachedHomePageMode ?: readHomePageMode().also { cachedHomePageMode = it }
        set(value) {
            cachedHomePageMode = value
            prefs.edit().putInt(HOME_PAGE_MODE, value.ordinal).apply()
        }

    private fun readHomePageMode(): HomePageMode {
        val ordinal = if (prefs.getBoolean(SEARCH_ENGINE_AS_HOME_PAGE_KEY, false)) {
            prefs.edit()
                .remove(SEARCH_ENGINE_AS_HOME_PAGE_KEY)
                .putInt(HOME_PAGE_MODE, HomePageMode.SEARCH_ENGINE.ordinal)
                .apply()
            HomePageMode.SEARCH_ENGINE.ordinal
        } else {
            prefs.getInt(HOME_PAGE_MODE, 0)
        }
        return HomePageMode.entries.getOrElse(ordinal) { HomePageMode.HOME_PAGE }
    }

    @Volatile
    private var cachedHomePageLinksMode: HomePageLinksMode? = null

    var homePageLinksMode: HomePageLinksMode
        get() = cachedHomePageLinksMode ?: HomePageLinksMode.entries
            .getOrElse(prefs.getInt(HOME_PAGE_SUGGESTIONS_MODE, 0)) { HomePageLinksMode.BOOKMARKS }
            .also { cachedHomePageLinksMode = it }
        set(value) {
            cachedHomePageLinksMode = value
            prefs.edit().putInt(HOME_PAGE_SUGGESTIONS_MODE, value.ordinal).apply()
        }

    var homePage: String
        get() = prefs.getString(HOME_PAGE_KEY, HOME_URL_ALIAS)!!
        set(value) {
            prefs.edit().putString(HOME_PAGE_KEY, value).apply()
        }

    var searchEngineURL = ObservableStringPreference(SearchEnginesURLs[0], SEARCH_ENGINE_URL_PREF_KEY)

    var allowAutoplayMedia: Boolean
        get() = prefs.getBoolean(ALLOW_AUTOPLAY_MEDIA, false)
        set(value) {
            prefs.edit().putBoolean(ALLOW_AUTOPLAY_MEDIA, value).apply()
        }

    var webviewUseAlgorithmicDarkeningWithDarkUiMode: Boolean
        get() = prefs.getBoolean(WEBVIEW_USE_ALGORITHMIC_DARKENING_WITH_DARK_UI_MODE_KEY, true)
        set(value) {
            prefs.edit().putBoolean(WEBVIEW_USE_ALGORITHMIC_DARKENING_WITH_DARK_UI_MODE_KEY, value).apply()
        }

    var webEngineDebug: Boolean
        get() = prefs.getBoolean(WEB_ENGINE_DEBUG_KEY, false)
        set(value) {
            prefs.edit().putBoolean(WEB_ENGINE_DEBUG_KEY, value).apply()
        }

    var initialBookmarksSuggestionsLoaded: Boolean
        get() = prefs.getBoolean(INITIAL_BOOKMARKS_SUGGESTIONS_LOADED, false)
        set(value) {
            prefs.edit().putBoolean(INITIAL_BOOKMARKS_SUGGESTIONS_LOADED, value).apply()
        }

    /**
     * The site view of sites without their own; null follows the interface (mobile on TV and on phones).
     * The choice of older versions (desktop or mobile) is kept. Can be read from any thread.
     */
    var defaultSiteView: SiteView?
        get() = when {
            prefs.contains(DEFAULT_SITE_VIEW_KEY) -> SiteView.ofCode(prefs.getInt(DEFAULT_SITE_VIEW_KEY, -1))
            prefs.contains(LEGACY_DEFAULT_SITE_VIEW_KEY) ->
                if (prefs.getBoolean(LEGACY_DEFAULT_SITE_VIEW_KEY, true)) SiteView.DESKTOP else SiteView.MOBILE
            else -> null
        }
        set(value) {
            val editor = prefs.edit().remove(LEGACY_DEFAULT_SITE_VIEW_KEY)
            if (value == null) editor.remove(DEFAULT_SITE_VIEW_KEY) else editor.putInt(DEFAULT_SITE_VIEW_KEY, value.code)
            editor.apply()
        }

    /**
     * The User-Agent of all pages in place of the one of their site view; null (Auto): the one of the view.
     * Blank strings are null.
     */
    var userAgent: String?
        get() = prefs.getString(USER_AGENT_KEY, null)
            ?.takeIf { it.isNotBlank() && !it.contains(LEGACY_USER_AGENT_PREFIX) }
        set(value) {
            val userAgent = value?.trim()?.ifEmpty { null }
            if (userAgent == null) prefs.edit().remove(USER_AGENT_KEY).apply()
            else prefs.edit().putString(USER_AGENT_KEY, userAgent).apply()
        }

    var adBlockEnabled: Boolean
        get() = prefs.getBoolean(ADBLOCK_ENABLED_PREF_KEY, true)
        set(value) {
            prefs.edit().putBoolean(ADBLOCK_ENABLED_PREF_KEY, value).apply()
        }

    /** The engine's own tracker blocking, apart from ad blocking. WebView does not provide it. */
    var trackingProtection: Boolean
        get() = prefs.getBoolean(TRACKING_PROTECTION_KEY, true)
        set(value) {
            prefs.edit().putBoolean(TRACKING_PROTECTION_KEY, value).apply()
        }

    @Volatile
    private var proxyInitialized = false
    @Volatile
    private var cachedProxy: ProxySettings? = null

    var proxyEnabled: Boolean
        get() = prefs.getBoolean(PROXY_ENABLED_KEY, false)
        set(value) {
            proxyInitialized = false
            prefs.edit().putBoolean(PROXY_ENABLED_KEY, value).apply()
        }

    @Volatile
    private var cachedProxyType: ProxySettings.Type? = null

    var proxyType: ProxySettings.Type
        get() = cachedProxyType ?: (prefs.getString(PROXY_TYPE_KEY, null)
            ?.let { name -> ProxySettings.Type.entries.find { it.name == name } } ?: ProxySettings.Type.HTTP)
            .also { cachedProxyType = it }
        set(value) {
            cachedProxyType = value
            proxyInitialized = false
            prefs.edit().putString(PROXY_TYPE_KEY, value.name).apply()
        }

    var proxyHost: String
        get() = prefs.getString(PROXY_HOST_KEY, "")!!
        set(value) {
            proxyInitialized = false
            prefs.edit().putString(PROXY_HOST_KEY, value).apply()
        }

    /** 0 while the user has not given one */
    var proxyPort: Int
        get() = prefs.getInt(PROXY_PORT_KEY, 0)
        set(value) {
            proxyInitialized = false
            prefs.edit().putInt(PROXY_PORT_KEY, value).apply()
        }

    var proxyUsername: String
        get() = credentialsPrefs.getString(PROXY_USERNAME_KEY, "")!!
        set(value) {
            proxyInitialized = false
            credentialsPrefs.edit().putString(PROXY_USERNAME_KEY, value).apply()
        }

    var proxyPassword: String
        get() = credentialsPrefs.getString(PROXY_PASSWORD_KEY, "")!!
        set(value) {
            proxyInitialized = false
            credentialsPrefs.edit().putString(PROXY_PASSWORD_KEY, value).apply()
        }

    /**
     * The proxy to go through: null while it is off or its address is not complete. Only an HTTP proxy has
     * a login.
     */
    val proxy: ProxySettings?
        get() {
            if (!proxyInitialized) {
                cachedProxy = if (!proxyEnabled) null else
                    ProxySettings.of(true, proxyType, proxyHost, proxyPort, proxyUsername, proxyPassword)
                proxyInitialized = true
            }
            return cachedProxy
        }

    /**
     * The folder the user chose for downloads (a tree uri of the Storage Access Framework), null for the public
     * Downloads directory
     */
    val downloadFolderUri: String?
        get() = prefs.getString(DOWNLOAD_FOLDER_URI_KEY, null)

    /** How the settings show [downloadFolderUri], taken when it was chosen */
    val downloadFolderName: String?
        get() = prefs.getString(DOWNLOAD_FOLDER_NAME_KEY, null)

    /** null [uri] goes back to the public Downloads directory */
    fun setDownloadFolder(uri: String?, name: String?) {
        prefs.edit().apply {
            if (uri == null) remove(DOWNLOAD_FOLDER_URI_KEY).remove(DOWNLOAD_FOLDER_NAME_KEY)
            else putString(DOWNLOAD_FOLDER_URI_KEY, uri).putString(DOWNLOAD_FOLDER_NAME_KEY, name)
        }.apply()
    }

    /** The bookmarks are a channel of the Android TV home screen */
    var channelBookmarks: Boolean
        get() = prefs.getBoolean(CHANNEL_BOOKMARKS_KEY, false)
        set(value) {
            prefs.edit().putBoolean(CHANNEL_BOOKMARKS_KEY, value).apply()
        }

    @Volatile
    private var cachedChannelBookmarksSource: ChannelBookmarksSource? = null

    var channelBookmarksSource: ChannelBookmarksSource
        get() = cachedChannelBookmarksSource ?: (prefs.getString(CHANNEL_BOOKMARKS_SOURCE_KEY, null)
            ?.let { name -> ChannelBookmarksSource.entries.find { it.name == name } } ?: ChannelBookmarksSource.HOME_PAGE)
            .also { cachedChannelBookmarksSource = it }
        set(value) {
            cachedChannelBookmarksSource = value
            prefs.edit().putString(CHANNEL_BOOKMARKS_SOURCE_KEY, value.name).apply()
        }

    /** The folder of [ChannelBookmarksSource.FOLDER]; 0 is the top level */
    var channelBookmarksFolder: Long
        get() = prefs.getLong(CHANNEL_BOOKMARKS_FOLDER_KEY, 0L)
        set(value) {
            prefs.edit().putLong(CHANNEL_BOOKMARKS_FOLDER_KEY, value).apply()
        }

    /** The open tabs are a channel of the Android TV home screen */
    var channelTabs: Boolean
        get() = prefs.getBoolean(CHANNEL_TABS_KEY, false)
        set(value) {
            prefs.edit().putBoolean(CHANNEL_TABS_KEY, value).apply()
        }

    /** The finished downloads are a channel of the Android TV home screen */
    var channelDownloads: Boolean
        get() = prefs.getBoolean(CHANNEL_DOWNLOADS_KEY, false)
        set(value) {
            prefs.edit().putBoolean(CHANNEL_DOWNLOADS_KEY, value).apply()
        }

    @Volatile
    private var cachedHomeChannelsMayExist: Boolean? = null

    /**
     * Whether any Android TV home screen channel may currently exist in TvProvider.
     * Defaults to true so a fresh install or cleared prefs performs one cleanup check.
     */
    var homeChannelsMayExist: Boolean
        get() = cachedHomeChannelsMayExist ?: prefs.getBoolean(HOME_CHANNELS_MAY_EXIST_KEY, true)
            .also { cachedHomeChannelsMayExist = it }
        set(value) {
            if (homeChannelsMayExist != value) {
                cachedHomeChannelsMayExist = value
                prefs.edit().putBoolean(HOME_CHANNELS_MAY_EXIST_KEY, value).apply()
            }
        }

    @Volatile
    private var cachedLegacyIncognitoCleanupDone: Boolean? = null

    /** Whether leftover process-isolation incognito directories have already been cleaned up */
    var legacyIncognitoCleanupDone: Boolean
        get() = cachedLegacyIncognitoCleanupDone ?: prefs.getBoolean(LEGACY_INCOGNITO_CLEANUP_DONE_KEY, false)
            .also { cachedLegacyIncognitoCleanupDone = it }
        set(value) {
            if (legacyIncognitoCleanupDone != value) {
                cachedLegacyIncognitoCleanupDone = value
                prefs.edit().putBoolean(LEGACY_INCOGNITO_CLEANUP_DONE_KEY, value).apply()
            }
        }

    var appWebExtensionVersion: Int
        get() = prefs.getInt(APP_WEB_EXTENSION_VERSION_KEY, 0)
        set(value) {
            prefs.edit().putInt(APP_WEB_EXTENSION_VERSION_KEY, value).apply()
        }

    var autoCheckUpdates: Boolean
        get() = if (prefs.contains(AUTO_CHECK_UPDATES_KEY)) {
            prefs.getBoolean(AUTO_CHECK_UPDATES_KEY, false)
        } else {
            defaultAutoCheckUpdates
        }
        set(value) {
            prefs.edit().putBoolean(AUTO_CHECK_UPDATES_KEY, value).apply()
        }

    var updateChannel: String
        get() = prefs.getString(UPDATE_CHANNEL_KEY, "release")!!
        set(value) {
            prefs.edit().putString(UPDATE_CHANNEL_KEY, value).apply()
        }

    var appVersionCodeMark: Int
        get() = prefs.getInt(APP_VERSION_CODE_MARK_KEY, 0)
        set(value) {
            prefs.edit().putInt(APP_VERSION_CODE_MARK_KEY, value).apply()
        }

    fun guessSearchEngineName(): String {
        val url = searchEngineURL.value
        val index = SearchEnginesURLs.indexOf(url)
        return if (index != -1 && index < SearchEnginesNames.size)
            SearchEnginesNames[index] else SearchEnginesNames[SearchEnginesNames.size - 1]
    }

    inner class ObservableStringPreference(default: String, private val prefsKey: String) : ObservableValue<String>(default) {
        override var value: String = prefs.getString(prefsKey, default)!!
            set(value) {
                prefs.edit().putString(prefsKey, value).apply()
                field = value
                notifyObservers()
            }
    }
}
