package ar.wss.castea.ui

import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import ar.wss.castea.R

/**
 * ExoPlayer reports every source failure as "Source error" in
 * [PlaybackException.message]. That hides the useful part (HTTP status,
 * network failure, bad manifest), so build a message from the error code and
 * the underlying cause instead.
 */
object PlaybackErrorText {
    fun describe(context: Context, error: PlaybackException): String =
        describe(context, error.errorCode, httpStatus(error), deepestCause(error))

    internal fun describe(
        errorCode: Int,
        httpStatus: Int? = null,
        cause: Throwable? = null,
    ): String = describe(null, errorCode, httpStatus, cause)

    private fun describe(
        context: Context?,
        errorCode: Int,
        httpStatus: Int? = null,
        cause: Throwable? = null,
    ): String {
        fun t(id: Int, vararg args: Any): String =
            if (context != null) context.getString(id, *args) else spanish(id, args)
        if (httpStatus != null) {
            return when (httpStatus) {
                401, 403 -> t(R.string.playback_http_forbidden, httpStatus)
                404, 410 -> t(R.string.playback_http_not_found, httpStatus)
                in 500..599 -> t(R.string.playback_http_server, httpStatus)
                else -> t(R.string.playback_http_other, httpStatus)
            }
        }

        return when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT,
            -> t(R.string.playback_network_failed)

            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
            -> t(R.string.playback_cleartext_blocked)

            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            -> t(R.string.playback_invalid_manifest)

            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            -> t(R.string.playback_decoder_failed)

            else -> buildString {
                append(t(R.string.playback_generic))
                cause?.message?.takeIf { it.isNotBlank() && it != "Source error" }?.let {
                    append(": ").append(it.take(160))
                }
                append(" (").append(PlaybackException.getErrorCodeName(errorCode)).append(')')
            }
        }
    }

    private fun spanish(id: Int, args: Array<out Any>): String = when (id) {
        R.string.playback_http_forbidden ->
            "El servidor rechazó el enlace (HTTP ${args[0]}). " +
                "Puede haber caducado o necesitar una sesión; volvé a copiar el link " +
                "desde la página e intentá de nuevo."
        R.string.playback_http_not_found ->
            "El video ya no está disponible (HTTP ${args[0]})."
        R.string.playback_http_server ->
            "El servidor de video falló (HTTP ${args[0]}). Probá de nuevo en unos minutos."
        R.string.playback_http_other ->
            "El servidor respondió HTTP ${args[0]} al pedir el video."
        R.string.playback_network_failed ->
            "No se pudo conectar con el servidor de video. Revisá la conexión e intentá de nuevo."
        R.string.playback_cleartext_blocked ->
            "Android bloqueó la conexión con ese enlace (permiso o HTTP sin cifrar)."
        R.string.playback_invalid_manifest ->
            "El enlace no parece un HLS/DASH/MP4 válido o usa un formato no compatible."
        R.string.playback_decoder_failed ->
            "El teléfono no puede decodificar el formato de este video."
        else -> "No se pudo reproducir el video"
    }

    private fun httpStatus(error: PlaybackException): Int? =
        generateSequence<Throwable>(error) { it.cause }
            .take(8)
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
            ?.responseCode

    private fun deepestCause(error: Throwable): Throwable =
        generateSequence(error) { it.cause }
            .take(8)
            .last()
}
