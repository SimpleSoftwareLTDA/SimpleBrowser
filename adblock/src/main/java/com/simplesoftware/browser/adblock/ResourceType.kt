package com.simplesoftware.browser.adblock

/**
 * Types of requests as bits of a mask. A filter has the mask of the types it applies to; a request has its
 * type, or the types it may be when the engine does not tell (WebView).
 */
object ResourceType {
    const val OTHER = 1
    const val SCRIPT = 1 shl 1
    const val IMAGE = 1 shl 2
    const val STYLESHEET = 1 shl 3
    const val OBJECT = 1 shl 4
    /** A frame inside a page */
    const val SUBDOCUMENT = 1 shl 5
    const val XHR = 1 shl 6
    const val PING = 1 shl 7
    const val MEDIA = 1 shl 8
    const val FONT = 1 shl 9
    const val WEBSOCKET = 1 shl 10
    /** The page itself (main frame); filters apply to it only with the `document` option */
    const val DOCUMENT = 1 shl 11

    /** The types of filters without type options: all except the page itself (as in Adblock Plus) */
    const val DEFAULT = (1 shl 11) - 1
    const val ALL = (1 shl 12) - 1

    /** The type of a request of the WebExtensions API (`webRequest.ResourceType`, as GeckoView gives it) */
    fun fromWebExtension(type: String?): Int = when (type) {
        "main_frame" -> DOCUMENT
        "sub_frame" -> SUBDOCUMENT
        "stylesheet" -> STYLESHEET
        "script" -> SCRIPT
        "image", "imageset" -> IMAGE
        "font" -> FONT
        "object", "object_subrequest" -> OBJECT
        "xmlhttprequest" -> XHR
        "ping", "beacon", "csp_report" -> PING
        "media" -> MEDIA
        "websocket" -> WEBSOCKET
        else -> OTHER
    }

    /**
     * The types a request may be when the engine does not tell (WebView): from its Accept header and the
     * extension of its path. A filter applies when one of its types is among them, an exception too, so a
     * guess that is wider than the truth blocks less than one wrong single type. `*` / `*` (scripts, fetch,
     * fonts, beacons…) without a known extension is a script, an XHR or other: never a ping, or
     * `*$ping,third-party` would block every third-party script.
     */
    fun guessFromAccept(accept: String?, url: String, isMainFrame: Boolean): Int {
        if (isMainFrame) return DOCUMENT
        if (!accept.isNullOrEmpty()) {
            when {
                accept.startsWith("text/html", ignoreCase = true) ||
                    accept.contains("application/xhtml", ignoreCase = true) -> return SUBDOCUMENT
                accept.startsWith("image/", ignoreCase = true) ||
                    accept.contains("image/webp", ignoreCase = true) ||
                    accept.contains("image/avif", ignoreCase = true) -> return IMAGE
                accept.startsWith("text/css", ignoreCase = true) -> return STYLESHEET
                accept.startsWith("video/", ignoreCase = true) ||
                    accept.startsWith("audio/", ignoreCase = true) -> return MEDIA
                accept.startsWith("application/json", ignoreCase = true) -> return XHR
            }
        }
        return typeFromExtension(url)
    }

    /** Infers candidate request types from the extension of the last path segment without allocating */
    private fun typeFromExtension(url: String): Int {
        var end = url.length
        for (i in 0 until end) {
            val c = url[i]
            if (c == '?' || c == '#') {
                end = i
                break
            }
        }
        val slash = url.lastIndexOf('/', end - 1)
        val dot = url.lastIndexOf('.', end - 1)
        val extStart = dot + 1
        val extLen = end - extStart
        if (dot <= slash || extLen !in 2..5) return SCRIPT or XHR or OTHER
        return when (extLen) {
            2 -> when {
                url.regionMatches(extStart, "js", 0, 2, ignoreCase = true) -> SCRIPT
                url.regionMatches(extStart, "ts", 0, 2, ignoreCase = true) -> MEDIA
                else -> SCRIPT or XHR or OTHER
            }
            3 -> when {
                url.regionMatches(extStart, "css", 0, 3, ignoreCase = true) -> STYLESHEET
                url.regionMatches(extStart, "mjs", 0, 3, ignoreCase = true) -> SCRIPT
                url.regionMatches(extStart, "ttf", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "otf", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "eot", 0, 3, ignoreCase = true) -> FONT
                url.regionMatches(extStart, "png", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "jpg", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "gif", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "svg", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "ico", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "bmp", 0, 3, ignoreCase = true) -> IMAGE
                url.regionMatches(extStart, "mp4", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "mpd", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "m4s", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "mp3", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "aac", 0, 3, ignoreCase = true) ||
                    url.regionMatches(extStart, "ogg", 0, 3, ignoreCase = true) -> MEDIA
                url.regionMatches(extStart, "htm", 0, 3, ignoreCase = true) -> SUBDOCUMENT or XHR
                else -> SCRIPT or XHR or OTHER
            }
            4 -> when {
                url.regionMatches(extStart, "woff", 0, 4, ignoreCase = true) -> FONT
                url.regionMatches(extStart, "jpeg", 0, 4, ignoreCase = true) ||
                    url.regionMatches(extStart, "webp", 0, 4, ignoreCase = true) ||
                    url.regionMatches(extStart, "avif", 0, 4, ignoreCase = true) -> IMAGE
                url.regionMatches(extStart, "webm", 0, 4, ignoreCase = true) ||
                    url.regionMatches(extStart, "m3u8", 0, 4, ignoreCase = true) -> MEDIA
                url.regionMatches(extStart, "json", 0, 4, ignoreCase = true) -> XHR
                url.regionMatches(extStart, "html", 0, 4, ignoreCase = true) -> SUBDOCUMENT or XHR
                else -> SCRIPT or XHR or OTHER
            }
            5 -> if (url.regionMatches(extStart, "woff2", 0, 5, ignoreCase = true)) FONT else SCRIPT or XHR or OTHER
            else -> SCRIPT or XHR or OTHER
        }
    }

    /** The type options of filters (and the aliases of uBlock Origin) */
    val byOption: Map<String, Int> = mapOf(
        "other" to OTHER,
        "script" to SCRIPT,
        "image" to IMAGE,
        "stylesheet" to STYLESHEET,
        "css" to STYLESHEET,
        "object" to OBJECT,
        "subdocument" to SUBDOCUMENT,
        "frame" to SUBDOCUMENT,
        "xmlhttprequest" to XHR,
        "xhr" to XHR,
        "ping" to PING,
        "beacon" to PING,
        "media" to MEDIA,
        "font" to FONT,
        "websocket" to WEBSOCKET,
        "document" to DOCUMENT,
        "doc" to DOCUMENT,
    )
}
