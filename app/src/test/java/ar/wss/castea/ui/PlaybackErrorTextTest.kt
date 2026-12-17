package ar.wss.castea.ui

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackErrorTextTest {
    @Test
    fun explainsExpiredOrForbiddenLink() {
        val text = PlaybackErrorText.describe(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpStatus = 403,
        )

        assertTrue(text.contains("403"))
        assertTrue(text.contains("caduc", ignoreCase = true))
        assertFalse(text.contains("Source error"))
    }

    @Test
    fun explainsMissingVideo() {
        val text = PlaybackErrorText.describe(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpStatus = 404,
        )

        assertTrue(text.contains("404"))
        assertTrue(text.contains("no está disponible", ignoreCase = true))
    }

    @Test
    fun explainsServerFailure() {
        val text = PlaybackErrorText.describe(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpStatus = 503,
        )

        assertTrue(text.contains("503"))
        assertTrue(text.contains("servidor", ignoreCase = true))
    }

    @Test
    fun explainsNetworkFailure() {
        val text = PlaybackErrorText.describe(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )

        assertTrue(text.contains("conectar", ignoreCase = true))
    }

    @Test
    fun explainsInvalidManifest() {
        val text = PlaybackErrorText.describe(
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        )

        assertTrue(text.contains("HLS", ignoreCase = true))
    }

    @Test
    fun includesCauseForOtherErrors() {
        val text = PlaybackErrorText.describe(
            errorCode = PlaybackException.ERROR_CODE_UNSPECIFIED,
            cause = IllegalStateException("detalle interno"),
        )

        assertTrue(text.contains("detalle interno"))
        assertTrue(text.contains(PlaybackException.getErrorCodeName(PlaybackException.ERROR_CODE_UNSPECIFIED)))
    }
}
