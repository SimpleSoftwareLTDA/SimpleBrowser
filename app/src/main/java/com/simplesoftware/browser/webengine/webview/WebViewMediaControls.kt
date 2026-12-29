package com.simplesoftware.browser.webengine.webview

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.simplesoftware.browser.BuildConfig
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.simplesoftware.browser.webengine.MediaFrames
import com.simplesoftware.browser.webengine.MediaReports
import com.simplesoftware.browser.webengine.PageVideoMatch
import com.simplesoftware.browser.webengine.MediaSource
import com.simplesoftware.browser.webengine.MediaState
import com.simplesoftware.browser.webengine.PageVideo
import com.simplesoftware.browser.webengine.PageVideoList
import com.simplesoftware.browser.webengine.PageVideoReports
import com.simplesoftware.browser.webengine.MediaCommand
import org.json.JSONException
import org.json.JSONObject

/**
 * The media keys of the remote. `media_controls.js` runs in every frame (players of other sites are mostly in
 * iframes, `webview_media.js` starts it) and reports the media of the frame that its commands go to, to
 * [CHANNEL]; a command goes to the frame [MediaFrames] chooses, through the reply proxy of that frame, so pages
 * can not send commands to the players of other frames. WebViews without these features get the script in the
 * main frame only, after the page loads, and report no state.
 */
internal class WebViewMediaControls(
    private val webView: WebView,
    private val onStateChanged: (MediaState?) -> Unit,
    private val onVideosChanged: (List<PageVideo>) -> Unit,
    private val onMediaVideoChanged: (PageVideo?) -> Unit,
    private val detectPageVideos: Boolean = true,
    private val allFrames: Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER),
) {
    private val frames = MediaFrames<JavaScriptReplyProxy>()
    /** What the media of each frame plays, for [mediaVideo] */
    private val sources = HashMap<JavaScriptReplyProxy, MediaSource>()
    private var mediaVideo: PageVideo? = null
    /** The videos other apps can play, also reported by the script of each frame (page_videos.js) */
    private val videos = PageVideoList<JavaScriptReplyProxy>()
    private var state: MediaState? = null
    private var cachedUserAgent: String? = null

    init {
        if (allFrames) {
            //the object is there before the script of a new document runs
            WebViewCompat.addWebMessageListener(webView, CHANNEL, setOf("*")) { _, message, _, _, replyProxy ->
                onState(message.data, replyProxy)
            }
            WebViewCompat.addDocumentStartJavaScript(webView, script(webView.context, detectPageVideos), setOf("*"))
        }
    }

    internal fun onState(data: String?, frame: JavaScriptReplyProxy) {
        val json = try {
            JSONObject(data ?: return)
        } catch (e: JSONException) {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "Bad media state: $data")
            } else {
                Log.w(TAG, "Bad media state")
            }
            return
        }
        if (json.has("videos")) {
            if (!detectPageVideos) return
            val parsed = PageVideoReports.parse(json)
            val withUa = if (parsed.isEmpty()) {
                parsed
            } else {
                val ua = cachedUserAgent ?: webView.settings.userAgentString?.also { cachedUserAgent = it }
                if (ua.isNullOrBlank()) parsed else parsed.map { if (it.userAgent == null) it.copy(userAgent = ua) else it }
            }
            onVideosChanged(videos.onFrameVideos(frame, withUa))
            updateMediaVideo()
            return
        }
        frames.onState(frame, MediaReports.parse(json, SystemClock.elapsedRealtime()))
        val source = MediaReports.source(json)
        if (source == null) sources.remove(frame) else sources[frame] = source
        updateState()
        if (detectPageVideos) updateMediaVideo()
    }

    /** The video of the page the media the keys control plays ([PageVideoMatch]) */
    private fun updateMediaVideo() {
        val frame = frames.target()
        val video = frame?.let { PageVideoMatch.of(sources[it], videos.videosOf(it)) }
        if (video == mediaVideo) return
        mediaVideo = video
        onMediaVideoChanged(video)
    }

    private fun updateState() {
        val target = frames.targetMedia()
        if (target == state) return
        state = target
        onStateChanged(target)
    }

    fun command(command: MediaCommand) = send(command.js)

    fun seekTo(position: Double) = send(MediaCommand.seekTo(position))

    fun seekBy(delta: Double) = send(MediaCommand.seekBy(delta))

    private fun send(command: String) {
        val frame = frames.target()
        if (frame != null) {
            frame.postMessage(command)
        } else {
            webView.evaluateJavascript("window.tvBroMediaCommand && tvBroMediaCommand('$command')", null)
        }
    }

    /** The main frame starts another page */
    fun onPageStarted() {
        cachedUserAgent = null
        frames.clear()
        sources.clear()
        updateState()
        if (detectPageVideos) {
            videos.clear()
            onVideosChanged(emptyList())
            updateMediaVideo()
        }
    }

    fun onPageFinished() {
        // Without WEB_MESSAGE_LISTENER, window.tvBroMedia is absent so page_videos.js cannot report anything
        if (!allFrames) webView.evaluateJavascript(script(webView.context, includePageVideos = false), null)
    }

    /** Detaches the web message listener and drops frame reply proxies before the WebView is destroyed. */
    fun detach() {
        frames.clear()
        sources.clear()
        videos.clear()
        mediaVideo = null
        state = null
        if (allFrames) {
            WebViewCompat.removeWebMessageListener(webView, CHANNEL)
        }
    }

    companion object {
        private const val TAG = "WebViewMediaControls"
        /** The object the script finds in every frame */
        private const val CHANNEL = "tvBroMedia"
        @Volatile
        private var scriptWithVideos: String? = null
        @Volatile
        private var scriptMediaOnly: String? = null

        /** The shared scripts first: webview_media.js starts them */
        internal fun script(context: Context, includePageVideos: Boolean): String {
            if (includePageVideos) {
                return scriptWithVideos ?: buildScript(context, includePageVideos = true).also { scriptWithVideos = it }
            }
            return scriptMediaOnly ?: buildScript(context, includePageVideos = false).also { scriptMediaOnly = it }
        }

        private fun buildScript(context: Context, includePageVideos: Boolean): String {
            val files = if (includePageVideos) {
                listOf("page_videos.js", "media_controls.js", "webview_media.js")
            } else {
                listOf("media_controls.js", "webview_media.js")
            }
            return files.joinToString("\n") { name ->
                context.assets.open(name).bufferedReader().use { it.readText() }
            }
        }
    }
}
