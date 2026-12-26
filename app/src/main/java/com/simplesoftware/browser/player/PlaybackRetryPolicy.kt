package com.simplesoftware.browser.player

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource

/**
 * Decides when the built-in player tries a video again after an error of the playback.
 *
 * Errors that a new attempt can fix (the network, a timeout, the server, a live stream that moved past the
 * player) are tried again up to [MAX_RETRIES] times, waiting [BACKOFF_MS] before each attempt. Errors of the
 * media itself (the decoder, the container, DRM) fail at once. The attempts are counted again only after
 * [STABLE_PLAYBACK_MS] of playback without an error, so a stream that fails again and again ends in the error
 * instead of retrying forever. The player keeps the timers; this class only decides.
 */
internal class PlaybackRetryPolicy {
    /** How many attempts failed since the last stable playback */
    var attempts: Int = 0
        private set

    /**
     * The delay before the next attempt after [error], or null when the player gives up and shows the error.
     * Counts the attempt when it returns a delay.
     */
    fun delayAfter(error: PlaybackException): Long? {
        if (!isTransient(error) || attempts >= MAX_RETRIES) return null
        return BACKOFF_MS[attempts++]
    }

    /** The video played for [STABLE_PLAYBACK_MS] without an error: the next error gets all the attempts again */
    fun onStablePlayback() {
        attempts = 0
    }

    /** A new video, or the player is gone */
    fun reset() {
        attempts = 0
    }

    companion object {
        const val MAX_RETRIES = 3
        val BACKOFF_MS = longArrayOf(2_000, 4_000, 8_000)
        const val STABLE_PLAYBACK_MS = 10_000L

        /** Whether trying the same video again later can succeed */
        fun isTransient(error: PlaybackException): Boolean = when (error.errorCode) {
            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            -> true
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> isTransientHttpStatus(httpStatus(error))
            else -> false
        }

        /**
         * Server errors (5xx), a request timeout (408) and too many requests (429) can go away; the other
         * answers of the server (not found, forbidden) stay the same on the next attempt. An unknown status
         * is tried again.
         */
        private fun isTransientHttpStatus(status: Int?): Boolean =
            status == null || status >= 500 || status == 408 || status == 429

        /** The HTTP status in the causes of [error], if the server answered with one */
        private fun httpStatus(error: PlaybackException): Int? {
            var cause: Throwable? = error.cause
            while (cause != null) {
                if (cause is HttpDataSource.InvalidResponseCodeException) return cause.responseCode
                cause = cause.cause
            }
            return null
        }
    }
}
