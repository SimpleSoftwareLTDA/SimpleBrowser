package com.simplesoftware.browser.player

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.net.ReferrerPolicy
import com.simplesoftware.browser.utils.ExternalVideoPlayer
import com.simplesoftware.browser.webengine.MediaState
import com.simplesoftware.browser.webengine.PageVideo
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The built-in player of the videos of pages ([PageVideo]), on ExoPlayer (Media3), without views: it requests
 * the video with the headers of the page (the Referer of its frame, the User-Agent and the cookies of the engine,
 * as [ExternalVideoPlayer] gives them to other apps) and tells its [state]. It lives on the main thread; [release]
 * it when its screen closes or stops. After an error that a new attempt can fix it tries the video again
 * ([PlaybackRetryPolicy]), and [State.error] stays null until it gives up.
 */
@OptIn(markerClass = [UnstableApi::class])
class NativePlayer(
    private val context: Context,
    private val lowRam: Boolean = isLowRamDevice(context),
    /** Where the positions of the videos are kept ([PlaybackPositions]); null keeps none (incognito) */
    private val positions: PlaybackPositions? = defaultPositions(context),
) {
    /** What the screen of the player shows */
    data class State(
        val video: PageVideo,
        /** Where it plays; the duration is null until it is known, and for a live stream */
        val media: MediaState,
        val buffering: Boolean,
        val ended: Boolean,
        /** The error that stopped the playback; null while it plays */
        val error: PlaybackException? = null,
        val tracks: Tracks = Tracks.EMPTY,
        /** Frames per second of the video track playing; null while unknown */
        val frameRate: Float? = null,
    )

    private var player: ExoPlayer? = null
    private val _state = MutableStateFlow<State?>(null)
    /** Null while no video is open */
    val state: StateFlow<State?> = _state.asStateFlow()
    private var video: PageVideo? = null
    private var session: MediaSession? = null
    /** The id of the session of this player: Media3 refuses two sessions with the same id in the process */
    private val sessionId = "$SESSION_ID-${nextSessionId.incrementAndGet()}"
    /**
     * The activity is resumed: the session exists only then, so nothing can start the video in the background.
     * False until the view tells it ([setResumed]), so no session exists before the first resume.
     */
    private var resumed = false
    private val handler = Handler(Looper.getMainLooper())
    private val retryPolicy = PlaybackRetryPolicy()
    /** The attempt waiting for its delay ([PlaybackRetryPolicy]), while one is scheduled */
    private var pendingRetry: Runnable? = null
    /** Tells that the video played for [PlaybackRetryPolicy.STABLE_PLAYBACK_MS] without an error */
    private var stablePlayback: Runnable? = null
    /** Where the video was when the last error happened, to go on from there (milliseconds) */
    private var positionBeforeError = 0L
    /** The next attempt goes to the live edge: a live stream, or the player fell behind its window */
    private var liveEdgeAfterError = false
    /** The user sought while an attempt was waiting: the attempt goes to that position, not to the error's */
    private var soughtWhileRetryPending = false
    /** Saves the position every [PlaybackPositions.SAVE_INTERVAL_MS] while the video plays */
    private val periodicSave = object : Runnable {
        override fun run() {
            savePosition()
            if (player?.isPlaying == true) handler.postDelayed(this, PlaybackPositions.SAVE_INTERVAL_MS)
        }
    }
    /**
     * A position restored from [positions]: checked against the duration of the player once it is known, even if
     * the page gave a duration, unless the user seeks before
     */
    private var uncheckedResumeMs: Long? = null
    private var lastSavedVideo: PageVideo? = null
    private var lastSavedPositionMs: Long = Long.MIN_VALUE
    private var lastSavedEnded: Boolean = false

    /** The Media3 session of the open video, while the activity is resumed; null otherwise */
    val mediaSession: MediaSession? get() = session

    /** The ExoPlayer of the open video, for the view that shows it; null while no video is open */
    val exoPlayer: Player? get() = player

    /** Current playback position in seconds, or 0.0 when no player is active. */
    val currentPositionSeconds: Double get() = (player?.currentPosition ?: 0L) / 1000.0

    /**
     * Plays [video] from [startPosition] seconds; [cookies]: of the engine, asked on any thread through
     * [AppProxyHttpDataSource] only when the initial video host matches [PageVideo.pageUrl]'s host and
     * no `https` -> `http` downgrade occurred.
     * [ownFrameRate]: the app switches the mode of the display itself ([FrameRateSwitcher]), so the player does
     * not ask the surface for the frame rate (Media3 does it where the switch is seamless).
     * From the beginning ([startPosition] 0) it goes on from the position saved for this video, if there is one
     * ([PlaybackPositions]); [resumeSaved] false never does (a player restored after the activity stopped)
     */
    fun open(
        video: PageVideo,
        cookies: ((url: String) -> String?)?,
        startPosition: Double = 0.0,
        ownFrameRate: Boolean = false,
        playWhenReady: Boolean = true,
        resumeSaved: Boolean = true,
    ) {
        release()
        this.video = video
        lastSavedVideo = null
        lastSavedPositionMs = Long.MIN_VALUE
        lastSavedEnded = false
        val headers = ExternalVideoPlayer.headers(video, cookies = null)
        val userAgent = headers[USER_AGENT]
        val defaultHeaders = headers.filterKeys {
            !it.equals(USER_AGENT, ignoreCase = true) &&
                !it.equals(COOKIE, ignoreCase = true) &&
                !it.equals(REFERER, ignoreCase = true)
        }
        val refererSource = video.pageUrl?.takeIf { it.isNotBlank() }
        val allowCookies = refererSource != null && ReferrerPolicy.isSameHost(video.url, refererSource)
        val http = AppProxyHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(defaultHeaders)
            .setRefererSource(refererSource)
            .setCookiesOf(if (allowCookies) cookies else null)
            .setAllowCookies(allowCookies)
        val sources = DefaultDataSource.Factory(context, http)
        val player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources))
            .setLoadControl(createLoadControl(lowRam))
            //the player takes the audio focus (other apps pause) and pauses when the audio output goes away
            //(a Bluetooth headset disconnects, for example)
            .setAudioAttributes(AUDIO_ATTRIBUTES, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        this.player = player
        if (ownFrameRate) player.videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        player.addListener(listener)
        val item = MediaItem.Builder().setUri(video.url).setMimeType(mimeType(video.kind)).build()
        var startMs = (startPosition * 1000).toLong().coerceAtLeast(0)
        if (startMs == 0L && resumeSaved && positions != null) {
            val durationMs = video.duration?.takeIf { it > 0 }?.let { (it * 1000).toLong() }
            val resumeMs = PlaybackPositions.resumePosition(positions.load(video), durationMs)
            if (resumeMs != null) {
                startMs = resumeMs
                //checked against the duration of the player once it is known, even if the page gave one
                uncheckedResumeMs = resumeMs
            }
        }
        player.setMediaItem(item, startMs)
        //the speed the user chose last, for this video and the next ones
        val speed = PlayerTracks.supportedSpeed(AppContext.provideConfig().playerPlaybackSpeed)
        if (speed != PlayerTracks.NORMAL_SPEED) player.setPlaybackSpeed(speed)
        player.playWhenReady = playWhenReady
        player.prepare()
        startSession()
        update()
    }

    /**
     * The activity is paused ([resumed] false) or resumed again. The session is released while paused: media
     * keys and controllers that the system sends to the session can not start the video in the background
     * (TV-NP). The media keys of the remote reach the app itself while it is in the foreground.
     */
    fun setResumed(resumed: Boolean) {
        this.resumed = resumed
        if (resumed) startSession() else stopSession()
    }

    private fun startSession() {
        val player = player ?: return
        if (!resumed || session != null) return
        session = MediaSession.Builder(context, player).setId(sessionId).build()
    }

    private fun stopSession() {
        session?.release()
        session = null
    }

    fun togglePlayback() {
        val player = player ?: return
        // An attempt is waiting: the user asks for it now
        pendingRetry?.let {
            cancelRetry()
            it.run()
            // OK asks to play: a video that failed while paused (restored paused, for example) goes on too
            player.play()
            return
        }
        when {
            player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0)
                player.play()
            }
            player.playerError != null -> {
                player.prepare()
                player.play()
            }
            player.playWhenReady -> player.pause()
            else -> player.play()
        }
    }

    fun pause() {
        player?.pause()
        savePosition()
    }

    fun seekTo(position: Double) {
        val player = player ?: return
        if (pendingRetry != null) soughtWhileRetryPending = true
        uncheckedResumeMs = null
        player.seekTo((position * 1000).toLong().coerceAtLeast(0))
    }

    fun seekBy(delta: Double) {
        val player = player ?: return
        seekTo(player.currentPosition / 1000.0 + delta)
    }

    /** The selection of the tracks the user made (none: the choices of the player) */
    val trackSelection: TrackSelectionParameters? get() = player?.trackSelectionParameters

    fun setTrackSelection(parameters: TrackSelectionParameters) {
        player?.trackSelectionParameters = parameters
    }

    val speed: Float get() = player?.playbackParameters?.speed ?: 1f

    /** A choice of the menu ([PlayerTracks]) for the tracks of [type] (C.TRACK_TYPE_VIDEO, AUDIO or TEXT) */
    fun choose(type: Int, choice: PlayerTracks.Choice) {
        val player = player ?: return
        val parameters = player.trackSelectionParameters.buildUpon()
        when (choice) {
            PlayerTracks.Choice.Auto -> parameters.clearOverridesOfType(type)
            PlayerTracks.Choice.Off -> parameters.setTrackTypeDisabled(type, true)
            is PlayerTracks.Choice.Track -> parameters.setTrackTypeDisabled(type, false)
                .setOverrideForType(TrackSelectionOverride(choice.group, choice.index))
            is PlayerTracks.Choice.Group -> parameters.setTrackTypeDisabled(type, false)
                .setOverrideForType(TrackSelectionOverride(choice.group, (0 until choice.group.length).toList()))
        }
        player.trackSelectionParameters = parameters.build()
    }

    /** Sets the speed of the open video and keeps it ([PlayerTracks.SPEEDS]) for the videos opened afterwards */
    fun setSpeed(speed: Float) {
        val player = player ?: return
        player.setPlaybackSpeed(speed)
        if (speed in PlayerTracks.SPEEDS) AppContext.provideConfig().playerPlaybackSpeed = speed
    }

    /**
     * Sets the speed of the open video only, without keeping it for the next videos: for a video restored after
     * the activity stopped ([PlayerScreenView] restores the speed it had)
     */
    fun restoreSpeed(speed: Float) {
        player?.setPlaybackSpeed(speed)
    }

    /** The video starts again from the beginning when it ends; off for each video [open]ed */
    var looping: Boolean
        get() = player?.repeatMode == Player.REPEAT_MODE_ONE
        set(value) {
            player?.repeatMode = if (value) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        }

    /** Stops the playback and frees the decoders; [state] becomes null */
    fun release() {
        cancelRetry()
        cancelStablePlayback()
        retryPolicy.reset()
        savePosition()
        stopPeriodicSave()
        uncheckedResumeMs = null
        lastSavedVideo = null
        lastSavedPositionMs = Long.MIN_VALUE
        lastSavedEnded = false
        stopSession()
        player?.removeListener(listener)
        player?.release()
        player = null
        video = null
        _state.value = null
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!hasRelevantEvent(events)) return
            checkRestoredPosition()
            update()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            onPlayingChanged(isPlaying)
            stopPeriodicSave()
            if (isPlaying) {
                handler.postDelayed(periodicSave, PlaybackPositions.SAVE_INTERVAL_MS)
            } else {
                //paused, buffering, ended or stopped
                savePosition()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) savePosition()
        }

        override fun onPlayerError(error: PlaybackException) = onPlaybackError(error)
    }

    private fun stopPeriodicSave() {
        handler.removeCallbacks(periodicSave)
    }

    private fun hasRelevantEvent(events: Player.Events): Boolean =
        events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
            events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
            events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
            events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
            events.contains(Player.EVENT_TIMELINE_CHANGED) ||
            events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
            events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED) ||
            events.contains(Player.EVENT_PLAYER_ERROR) ||
            events.contains(Player.EVENT_TRACKS_CHANGED) ||
            events.contains(Player.EVENT_VIDEO_SIZE_CHANGED)

    /**
     * Keeps the position of the open video ([PlaybackPositions.updateFor]): saves it, forgets it when the video
     * ended or is watched, or leaves it as it is (live streams, the first seconds)
     */
    private fun savePosition() {
        val positions = positions ?: return
        val player = player ?: return
        val video = video ?: return
        val live = player.isCurrentMediaItemLive
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 && !live }
        val positionMs = player.currentPosition
        checkResume(player, positionMs, durationMs, live)
        val ended = player.playbackState == Player.STATE_ENDED
        when (PlaybackPositions.updateFor(positionMs, durationMs, live, ended)) {
            PlaybackPositions.Update.SAVE -> {
                if (lastSavedVideo === video && !lastSavedEnded && lastSavedPositionMs == positionMs) return
                lastSavedVideo = video
                lastSavedPositionMs = positionMs
                lastSavedEnded = false
                positions.save(video, positionMs)
            }
            PlaybackPositions.Update.REMOVE -> {
                if (lastSavedVideo === video && lastSavedEnded) return
                lastSavedVideo = video
                lastSavedPositionMs = positionMs
                lastSavedEnded = true
                positions.remove(video)
            }
            PlaybackPositions.Update.KEEP -> {}
        }
    }

    /** Checks a restored position as soon as the duration of the player is known, not only at the next save */
    private fun checkRestoredPosition() {
        if (uncheckedResumeMs == null) return
        val player = player ?: return
        val live = player.isCurrentMediaItemLive
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 && !live }
        if (durationMs == null && !live) return
        checkResume(player, player.currentPosition, durationMs, live)
    }

    /** A restored position past the end or in the watched part of the video starts it again from the beginning */
    private fun checkResume(player: ExoPlayer, positionMs: Long, durationMs: Long?, live: Boolean) {
        val resumeMs = uncheckedResumeMs ?: return
        if (live) {
            uncheckedResumeMs = null
            return
        }
        if (durationMs == null) return
        uncheckedResumeMs = null
        if (PlaybackPositions.resumePosition(resumeMs, durationMs) == null &&
            (positionMs >= resumeMs || player.playbackState == Player.STATE_ENDED || positionMs >= durationMs - 1_000)
        ) {
            player.seekTo(0)
            positions?.remove(video ?: return)
        }
    }

    /** Tries the video again later when [error] can go away and attempts are left; else shows the error */
    internal fun onPlaybackError(error: PlaybackException) {
        val player = player ?: return
        cancelRetry()
        cancelStablePlayback()
        positionBeforeError = player.currentPosition.coerceAtLeast(0)
        soughtWhileRetryPending = false
        liveEdgeAfterError = player.isCurrentMediaItemLive ||
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        val delay = retryPolicy.delayAfter(error) ?: return
        val retry = Runnable {
            pendingRetry = null
            retryPlayback()
        }
        pendingRetry = retry
        handler.postDelayed(retry, delay)
    }

    /**
     * Prepares the video again: a live stream from its live edge (its old position may be out of the window),
     * a video on demand from where it stopped
     */
    private fun retryPlayback() {
        val player = player ?: return
        if (player.playerError == null) return
        when {
            //a seek made while the attempt waited stays, also for a live stream
            soughtWhileRetryPending -> {}
            liveEdgeAfterError -> player.seekToDefaultPosition()
            else -> player.seekTo(positionBeforeError)
        }
        soughtWhileRetryPending = false
        player.prepare()
        update()
    }

    private fun cancelRetry() {
        pendingRetry?.let(handler::removeCallbacks)
        pendingRetry = null
    }

    /** Playback started: the attempts count again after [PlaybackRetryPolicy.STABLE_PLAYBACK_MS]; stopped before: not */
    internal fun onPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) watchStablePlayback() else cancelStablePlayback()
    }

    private fun watchStablePlayback() {
        if (player == null) return
        if (stablePlayback != null) return
        val stable = Runnable {
            stablePlayback = null
            retryPolicy.onStablePlayback()
        }
        stablePlayback = stable
        handler.postDelayed(stable, PlaybackRetryPolicy.STABLE_PLAYBACK_MS)
    }

    private fun cancelStablePlayback() {
        stablePlayback?.let(handler::removeCallbacks)
        stablePlayback = null
    }

    /** An attempt is scheduled after an error: the screen shows the buffering, not the error */
    internal val isRetryPending: Boolean get() = pendingRetry != null

    /** Attempts after errors since the last stable playback, for the tests */
    internal val retryAttempts: Int get() = retryPolicy.attempts

    private fun update() {
        val player = player ?: return
        val video = video ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 && !player.isCurrentMediaItemLive }
        val ended = player.playbackState == Player.STATE_ENDED
        _state.value = State(
            video = video,
            media = MediaState(
                playing = player.playWhenReady && !ended,
                position = player.currentPosition / 1000.0,
                duration = duration?.let { it / 1000.0 },
                fullscreen = true,
                rate = if (player.isPlaying) player.playbackParameters.speed.toDouble() else 0.0,
                at = SystemClock.elapsedRealtime(),
            ),
            buffering = isRetryPending || player.playbackState == Player.STATE_BUFFERING,
            ended = ended,
            error = if (isRetryPending) null else player.playerError,
            tracks = player.currentTracks,
            frameRate = player.videoFormat?.frameRate?.takeIf { it > 0 },
        )
    }

    companion object {
        private const val USER_AGENT = "User-Agent"
        private const val COOKIE = "Cookie"
        private const val REFERER = "Referer"
        private const val SESSION_ID = "SimpleBrowserPlayer"
        private val nextSessionId = AtomicInteger()

        // Low-RAM Android TV buffer targets (~24 MB cap, well inside the 40-60 MB 1 GB / 1080p guidance)
        internal const val LOW_RAM_MIN_BUFFER_MS = 10_000
        internal const val LOW_RAM_MAX_BUFFER_MS = 20_000
        internal const val LOW_RAM_BUFFER_FOR_PLAYBACK_MS = 2_000
        internal const val LOW_RAM_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 4_000
        internal const val LOW_RAM_TARGET_BUFFER_BYTES = 24 * 1024 * 1024
        internal const val LOW_RAM_BACK_BUFFER_MS = 0
        /** Devices with <= 2 GiB total RAM (common on Android TVs without ro.config.low_ram) use bounded buffers. */
        internal const val LOW_RAM_TOTAL_MEM_BYTES = 2L * 1024 * 1024 * 1024

        private val AUDIO_ATTRIBUTES = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        /** The saved positions, except in incognito mode, which leaves nothing behind */
        private fun defaultPositions(context: Context): PlaybackPositions? {
            if (AppContext.provideConfig().incognitoMode) return null
            return PlaybackPositions.open(context)
        }

        @Volatile
        private var cachedLowRam: Boolean? = null

        internal fun isLowRamMemory(isLowRamFlag: Boolean, totalMemBytes: Long): Boolean =
            isLowRamFlag || (totalMemBytes in 1..LOW_RAM_TOTAL_MEM_BYTES)

        internal fun isLowRamDevice(context: Context): Boolean {
            cachedLowRam?.let { return it }
            val am = (context.applicationContext ?: context).getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            return isLowRamMemory(am.isLowRamDevice, memInfo.totalMem).also { cachedLowRam = it }
        }

        internal fun createLoadControl(lowRam: Boolean): DefaultLoadControl {
            val builder = DefaultLoadControl.Builder()
            if (lowRam) {
                builder
                    .setBufferDurationsMs(
                        LOW_RAM_MIN_BUFFER_MS,
                        LOW_RAM_MAX_BUFFER_MS,
                        LOW_RAM_BUFFER_FOR_PLAYBACK_MS,
                        LOW_RAM_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                    )
                    .setTargetBufferBytes(LOW_RAM_TARGET_BUFFER_BYTES)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .setBackBuffer(LOW_RAM_BACK_BUFFER_MS, false)
            }
            return builder.build()
        }

        /** Streams by their manifests; files by what the server says */
        fun mimeType(kind: PageVideo.Kind): String? = when (kind) {
            PageVideo.Kind.HLS -> MimeTypes.APPLICATION_M3U8
            PageVideo.Kind.DASH -> MimeTypes.APPLICATION_MPD
            PageVideo.Kind.FILE -> null
        }
    }
}
