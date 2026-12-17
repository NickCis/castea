package ar.wss.castea.cast

import ar.wss.castea.R
import android.content.Context
import android.net.Uri
import android.util.Log
import ar.wss.castea.core.DiagnosticsLog
import ar.wss.castea.model.StreamInfo
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastState
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class CastUiState(
    val available: Boolean = false,
    val unavailableReason: String? = null,
    val castState: Int = CastState.NO_DEVICES_AVAILABLE,
    val connected: Boolean = false,
    val deviceName: String? = null,
    val isPlaying: Boolean = false,
    val mediaTitle: String? = null,
    val error: String? = null,
) {
    val hasDevices: Boolean get() = castState != CastState.NO_DEVICES_AVAILABLE
}

object CastManager {
    private const val TAG = "CastManager"

    private var initialized = false
    private var castContext: CastContext? = null
    private var appContext: Context? = null

    private fun tr(id: Int, vararg args: Any): String =
        appContext?.getString(id, *args) ?: ""
    private var pendingStream: StreamInfo? = null
    private var remoteCallback: RemoteMediaClient.Callback? = null
    private var retriedDirect = false
    private var lastLoadedUrl: String? = null

    private val _state = MutableStateFlow(CastUiState())
    val state: StateFlow<CastUiState> = _state.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        try {
            val ctx = context.applicationContext
            appContext = ctx
            val contextCast = CastContext.getSharedInstance(ctx)
            castContext = contextCast
            contextCast.addCastStateListener { castState ->
                _state.update {
                    it.copy(
                        available = true,
                        castState = castState,
                        connected = castState == CastState.CONNECTED,
                    )
                }
            }
            contextCast.sessionManager.addSessionManagerListener(
                sessionListener,
                CastSession::class.java,
            )
            _state.update {
                it.copy(
                    available = true,
                    castState = contextCast.castState,
                    connected = contextCast.castState == CastState.CONNECTED,
                )
            }
            contextCast.sessionManager.currentCastSession?.let { session ->
                attachSession(session)
            }
        } catch (error: Exception) {
            Log.w(TAG, "Cast no disponible", error)
            _state.update {
                it.copy(
                    available = false,
                    unavailableReason = tr(R.string.cast_unavailable_services),
                )
            }
        }
    }

    fun setPending(stream: StreamInfo?) {
        pendingStream = stream
        retriedDirect = false
        if (stream != null &&
            castContext?.sessionManager?.currentCastSession != null &&
            stream.castUrl != lastLoadedUrl
        ) {
            loadPending()
        }
    }

    fun retryPending() {
        retriedDirect = false
        loadPending()
    }

    fun togglePlayPause() {
        val client = currentClient() ?: return
        when (client.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING,
            MediaStatus.PLAYER_STATE_BUFFERING,
            -> client.pause()
            else -> client.play()
        }
    }

    fun seekBy(deltaMs: Long) {
        val client = currentClient() ?: return
        val target = (client.approximateStreamPosition + deltaMs).coerceAtLeast(0)
        client.seek(target)
    }

    fun stopCasting() {
        DiagnosticsLog.add("chromecast stop")
        val client = currentClient()
        runCatching { client?.stop() }
        runCatching { castContext?.sessionManager?.endCurrentSession(true) }
        lastLoadedUrl = null
        clearSessionState()
    }

    fun disconnect() {
        runCatching { castContext?.sessionManager?.endCurrentSession(true) }
        clearSessionState()
    }

    fun routeSelector(): androidx.mediarouter.media.MediaRouteSelector? =
        castContext?.mergedSelector

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            attachSession(session)
            loadPending()
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            attachSession(session)
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            _state.update {
                it.copy(
                    castState = CastState.NOT_CONNECTED,
                    connected = false,
                    error = tr(R.string.cast_session_start_failed, error),
                )
            }
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            _state.update {
                it.copy(
                    castState = CastState.NOT_CONNECTED,
                    connected = false,
                    error = tr(R.string.cast_session_resume_failed, error),
                )
            }
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            DiagnosticsLog.add("chromecast session ended error=$error")
            clearSessionState()
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit

        override fun onSessionStarting(session: CastSession) {
            _state.update { it.copy(connected = true, deviceName = session.castDevice?.friendlyName) }
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) {
            _state.update { it.copy(connected = true, deviceName = session.castDevice?.friendlyName) }
        }

        override fun onSessionEnding(session: CastSession) = Unit
    }

    private fun attachSession(session: CastSession) {
        detachCallback()
        _state.update {
            it.copy(
                available = true,
                connected = true,
                deviceName = session.castDevice?.friendlyName,
                error = null,
            )
        }
        val client = session.remoteMediaClient ?: return
        val callback = object : RemoteMediaClient.Callback() {
            override fun onStatusUpdated() {
                updateFromStatus(client.mediaStatus)
            }
        }
        remoteCallback = callback
        client.registerCallback(callback)
        client.mediaStatus?.let { updateFromStatus(it) }
    }

    private fun detachCallback() {
        val client = castContext?.sessionManager?.currentCastSession?.remoteMediaClient
        remoteCallback?.let { runCatching { client?.unregisterCallback(it) } }
        remoteCallback = null
    }

    private fun updateFromStatus(status: MediaStatus?) {
        if (status == null) return
        val idleError = status.idleReason == MediaStatus.IDLE_REASON_ERROR
        val playing = status.playerState == MediaStatus.PLAYER_STATE_PLAYING ||
            status.playerState == MediaStatus.PLAYER_STATE_BUFFERING
        _state.update {
            it.copy(
                connected = true,
                isPlaying = playing,
                mediaTitle = status.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE) ?: it.mediaTitle,
                error = if (idleError) tr(R.string.cast_error) else it.error,
            )
        }

        if (idleError) {
            DiagnosticsLog.add("chromecast idle error")
            val stream = pendingStream
            if (!retriedDirect &&
                stream != null &&
                stream.hlsProxyUrl != null &&
                stream.hlsUrl != null
            ) {
                retriedDirect = true
                DiagnosticsLog.add("chromecast proxy failed; retrying direct HLS")
                Log.i(TAG, "Proxy de Chromecast falló; reintentando HLS directo")
                loadUrl(stream, stream.hlsUrl)
            }
        }
    }

    private fun loadPending() {
        val stream = pendingStream ?: return
        val session = castContext?.sessionManager?.currentCastSession ?: return
        if (session.remoteMediaClient == null) return
        loadUrl(stream, stream.castUrl)
    }

    private fun loadUrl(stream: StreamInfo, url: String) {
        val session = castContext?.sessionManager?.currentCastSession ?: return
        val client = session.remoteMediaClient ?: return
        lastLoadedUrl = url
        DiagnosticsLog.add(
            "chromecast load url=${DiagnosticsLog.redactUrl(url)} mime=${stream.castMimeType}",
        )

        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, stream.title)
            putString(MediaMetadata.KEY_SUBTITLE, "Castea")
            stream.posterUrl?.let { poster ->
                runCatching { addImage(WebImage(Uri.parse(poster))) }
            }
        }

        val mediaInfo = MediaInfo.Builder(url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(stream.castMimeType)
            .setMetadata(metadata)
            .build()

        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(mediaInfo)
            .setAutoplay(true)
            .build()

        client.load(request)
        _state.update {
            it.copy(
                connected = true,
                mediaTitle = stream.title,
                deviceName = session.castDevice?.friendlyName,
                error = null,
            )
        }
    }

    private fun currentClient(): RemoteMediaClient? =
        castContext?.sessionManager?.currentCastSession?.remoteMediaClient

    private fun clearSessionState() {
        detachCallback()
        lastLoadedUrl = null
        _state.update {
            it.copy(
                castState = CastState.NOT_CONNECTED,
                connected = false,
                isPlaying = false,
                deviceName = null,
                mediaTitle = null,
            )
        }
    }
}
