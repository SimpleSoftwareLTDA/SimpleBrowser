package com.simplesoftware.browser.player

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Which playback errors the built-in player tries again, and how long it waits before each attempt */
@RunWith(RobolectricTestRunner::class)
class PlaybackRetryPolicyTest {
    private fun error(code: Int, cause: Throwable? = null) = PlaybackException("test", cause, code)

    private fun httpError(status: Int): PlaybackException {
        val response = HttpDataSource.InvalidResponseCodeException(
            status, null, null, emptyMap(), DataSpec(Uri.parse("https://example.com/v.mp4")), ByteArray(0),
        )
        return error(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, IOException("wrapper", response))
    }

    @Test
    fun networkTimeoutAndLiveWindowErrorsAreTransient() {
        listOf(
            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
        ).forEach { assertTrue(PlaybackException.getErrorCodeName(it), PlaybackRetryPolicy.isTransient(error(it))) }
    }

    @Test
    fun serverErrorsTimeoutsAndTooManyRequestsAreTransient() {
        listOf(500, 502, 503, 504, 408, 429).forEach {
            assertTrue("HTTP $it", PlaybackRetryPolicy.isTransient(httpError(it)))
        }
        //no status in the causes: tried again
        assertTrue(PlaybackRetryPolicy.isTransient(error(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)))
    }

    @Test
    fun answersOfTheServerThatStayTheSameAreNotTransient() {
        listOf(400, 401, 403, 404, 410).forEach {
            assertFalse("HTTP $it", PlaybackRetryPolicy.isTransient(httpError(it)))
        }
    }

    @Test
    fun decoderParsingDrmAndOtherErrorsAreNotTransient() {
        listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
            PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
            PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        ).forEach { assertFalse(PlaybackException.getErrorCodeName(it), PlaybackRetryPolicy.isTransient(error(it))) }
    }

    @Test
    fun waitsTwoFourAndEightSecondsThenGivesUp() {
        val policy = PlaybackRetryPolicy()
        val network = error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        assertEquals(2_000L, policy.delayAfter(network))
        assertEquals(4_000L, policy.delayAfter(network))
        assertEquals(8_000L, policy.delayAfter(network))
        assertNull(policy.delayAfter(network))
        assertNull(policy.delayAfter(network))
        assertEquals(3, policy.attempts)
    }

    @Test
    fun aNonTransientErrorGetsNoAttemptAndDoesNotCount() {
        val policy = PlaybackRetryPolicy()
        assertNull(policy.delayAfter(error(PlaybackException.ERROR_CODE_DECODING_FAILED)))
        assertNull(policy.delayAfter(httpError(404)))
        assertEquals(0, policy.attempts)
        assertEquals(2_000L, policy.delayAfter(error(PlaybackException.ERROR_CODE_TIMEOUT)))
    }

    @Test
    fun stablePlaybackGivesAllTheAttemptsAgain() {
        val policy = PlaybackRetryPolicy()
        val timeout = error(PlaybackException.ERROR_CODE_TIMEOUT)
        policy.delayAfter(timeout)
        policy.delayAfter(timeout)
        policy.onStablePlayback()
        assertEquals(0, policy.attempts)
        assertEquals(2_000L, policy.delayAfter(timeout))
    }

    @Test
    fun resetForgetsTheAttempts() {
        val policy = PlaybackRetryPolicy()
        policy.delayAfter(error(PlaybackException.ERROR_CODE_TIMEOUT))
        policy.reset()
        assertEquals(0, policy.attempts)
    }
}
