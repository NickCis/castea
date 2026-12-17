package ar.wss.castea.cast

import android.util.Log
import ar.wss.castea.core.DiagnosticsLog
import ar.wss.castea.model.StreamInfo
import ar.wss.castea.model.TvDevice
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class DlnaResult(
    val state: String?,
    val accepted: Boolean,
    val positionAdvanced: Boolean = false,
    val ambiguous: Boolean = false,
) {
    val playing: Boolean get() = state == "PLAYING"
}

data class DlnaPlaybackStatus(
    val state: String?,
    val positionMs: Long?,
    val durationMs: Long?,
)

class DlnaPlaybackException(
    message: String,
    val state: String? = null,
) : Exception(message)

internal data class DlnaMedia(
    val url: String,
    val mimeType: String,
    val label: String,
    val seekable: Boolean = false,
    val timeSeek: Boolean = false,
    val verifyPlayback: Boolean = false,
)

private data class MediaProbe(
    val sizeBytes: Long?,
    val durationSec: Int?,
    val acceptRanges: Boolean,
)

private data class PositionInfo(
    val relTimeMs: Long?,
    val trackDurationMs: Long?,
)

private data class DlnaMediaInfo(
    val durationMs: Long?,
    val uri: String?,
)

internal object DlnaPlaybackRules {
    fun isFailure(state: String?): Boolean =
        state == "STOPPED" || state == "NO_MEDIA_PRESENT"

    fun isConfirmed(state: String?, advanced: Boolean): Boolean =
        advanced || state == "PLAYING"

    fun isAmbiguous(verify: Boolean, state: String?, advanced: Boolean): Boolean =
        verify && !advanced && !isFailure(state) &&
            (state == null || state == "TRANSITIONING")
}

class DlnaController(private val http: OkHttpClient) {
    private val client: OkHttpClient = http.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    private val quickClient: OkHttpClient = http.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    private val probeClient: OkHttpClient = http.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(32, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()

    suspend fun play(
        device: TvDevice,
        stream: StreamInfo,
        localHlsUrl: String? = null,
        localTsUrl: String? = null,
        localFileUrl: String? = null,
        localFileMime: String? = null,
    ): DlnaResult =
        withContext(Dispatchers.IO) {
            val controlUrl = device.avTransportUrl
                ?: throw DlnaPlaybackException("La TV no expone AVTransport.")
            val candidates = mediaCandidates(
                stream,
                localHlsUrl,
                localTsUrl,
                localFileUrl,
                localFileMime,
            )
            if (candidates.isEmpty()) {
                throw DlnaPlaybackException(
                    "La TV necesita un HLS o un MP4; este enlace solo tiene DASH.",
                )
            }

            val failures = mutableListOf<String>()
            for ((index, media) in candidates.withIndex()) {
                try {
                    return@withContext playOnce(controlUrl, stream, media)
                } catch (error: DlnaPlaybackException) {
                    failures += "${media.label}: ${error.message}"
                    if (index < candidates.lastIndex) delay(700)
                } catch (error: Exception) {
                    failures += "${media.label}: ${error.message ?: error.javaClass.simpleName}"
                    if (index < candidates.lastIndex) delay(700)
                }
            }

            val detail = failures.takeLast(3).joinToString(" · ")
            throw DlnaPlaybackException(
                "La TV no pudo abrir el video por DLNA. $detail",
            )
        }

    suspend fun playCandidate(
        device: TvDevice,
        stream: StreamInfo,
        url: String,
        mimeType: String,
        seekable: Boolean,
        timeSeek: Boolean = false,
        verifyPlayback: Boolean,
    ): DlnaResult = withContext(Dispatchers.IO) {
        val controlUrl = device.avTransportUrl
            ?: throw DlnaPlaybackException("La TV no expone AVTransport.")
        playOnce(
            controlUrl = controlUrl,
            stream = stream,
            media = DlnaMedia(
                url = url,
                mimeType = mimeType,
                label = "candidato",
                seekable = seekable,
                timeSeek = timeSeek,
                verifyPlayback = verifyPlayback,
            ),
        )
    }

    suspend fun capabilities(device: TvDevice): DlnaCapabilities? =
        withContext(Dispatchers.IO) {
            val controlUrl = device.connectionManagerUrl
            if (controlUrl == null) {
                DiagnosticsLog.add("caps ${device.name}: no ConnectionManager URL")
                return@withContext null
            }
            try {
                val body = call(
                    controlUrl = controlUrl,
                    serviceType = CONNECTION_MANAGER,
                    action = "GetProtocolInfo",
                    args = emptyList(),
                )
                val sink = Soap.parseSinkProtocolInfo(body)
                if (sink.isEmpty()) {
                    DiagnosticsLog.add(
                        "caps ${device.name}: empty url=$controlUrl body=" +
                            body.replace(Regex("\\s+"), " ").take(280),
                    )
                    Log.w("DlnaPlayer", "GetProtocolInfo empty: $controlUrl")
                    null
                } else {
                    val caps = DlnaCapabilities.from(sink)
                    DiagnosticsLog.add(
                        "caps ${device.name}: hls=${caps.supportsHls} ts=${caps.supportsTs} " +
                            "mp4=${caps.supportsMp4} mkv=${caps.supportsMkv} " +
                            "https=${caps.supportsHttps} entries=${caps.sinkProtocols.size} " +
                            "sample=${caps.sinkProtocols.take(4)}",
                    )
                    caps
                }
            } catch (error: Exception) {
                DiagnosticsLog.add("caps ${device.name}: ${error.message}")
                Log.w("DlnaPlayer", "GetProtocolInfo failed: ${error.message}")
                null
            }
        }

    suspend fun isResponsive(device: TvDevice): Boolean = withContext(Dispatchers.IO) {
        val controlUrl = device.avTransportUrl ?: return@withContext false
        runCatching {
            call(
                controlUrl = controlUrl,
                serviceType = SERVICE,
                action = "GetTransportInfo",
                args = listOf("InstanceID" to "0"),
                httpClient = quickClient,
            )
        }.isSuccess
    }

    suspend fun playbackStatus(device: TvDevice): DlnaPlaybackStatus? =
        withContext(Dispatchers.IO) {
            val controlUrl = device.avTransportUrl ?: return@withContext null
            val state = getTransportState(controlUrl, quickClient)
            val info = getPositionInfo(controlUrl, quickClient)
            if (state == null && info == null) return@withContext null
            DlnaPlaybackStatus(
                state = state,
                positionMs = info?.relTimeMs,
                durationMs = info?.trackDurationMs,
            )
        }

    suspend fun stop(device: TvDevice) = withContext(Dispatchers.IO) {
        val controlUrl = device.avTransportUrl ?: return@withContext
        runCatching {
            call(
                controlUrl = controlUrl,
                serviceType = SERVICE,
                action = "Stop",
                args = listOf("InstanceID" to "0"),
            )
        }
    }

    private suspend fun playOnce(
        controlUrl: String,
        stream: StreamInfo,
        media: DlnaMedia,
    ): DlnaResult {
        // Stop whatever was playing. Some renderers reject a new URI while busy.
        runCatching {
            call(
                controlUrl = controlUrl,
                serviceType = SERVICE,
                action = "Stop",
                args = listOf("InstanceID" to "0"),
            )
        }

        val probe = if (media.seekable) probeMedia(media.url) else null
        val effectiveDuration = probe?.durationSec ?: stream.durationSec
        val effectiveSeekable = probe?.acceptRanges ?: media.seekable
        val effectiveTimeSeek = media.timeSeek &&
            probe?.durationSec != null &&
            probe.sizeBytes != null
        Log.i(
            "DlnaPlayer",
            "candidate=${media.label} url=${media.url} mime=${media.mimeType} " +
                "probe=$probe duration=$effectiveDuration seekable=$effectiveSeekable",
        )
        DiagnosticsLog.add(
            "try ${media.label} ${DiagnosticsLog.redactUrl(media.url)} mime=${media.mimeType} " +
                "probe=$probe duration=$effectiveDuration seekable=$effectiveSeekable",
        )
        val metadata = Didl.metadata(
            title = stream.title,
            url = media.url,
            mimeType = media.mimeType,
            posterUrl = stream.posterUrl,
            durationSeconds = effectiveDuration,
            sizeBytes = probe?.sizeBytes,
            seekable = effectiveSeekable,
            timeSeek = effectiveTimeSeek,
        )
        DiagnosticsLog.add(
            "didl duration=$effectiveDuration size=${probe?.sizeBytes} " +
                "seekable=$effectiveSeekable timeSeek=$effectiveTimeSeek " +
                "mime=${media.mimeType}",
        )

        try {
            call(
                controlUrl = controlUrl,
                serviceType = SERVICE,
                action = "SetAVTransportURI",
                args = listOf(
                    "InstanceID" to "0",
                    "CurrentURI" to media.url,
                    "CurrentURIMetaData" to metadata,
                ),
            )

            call(
                controlUrl = controlUrl,
                serviceType = SERVICE,
                action = "Play",
                args = listOf(
                    "InstanceID" to "0",
                    "Speed" to "1",
                ),
            )
        } catch (error: DlnaPlaybackException) {
            throw DlnaPlaybackException(
                "${media.label}: ${error.message}",
                error.state,
            )
        }

        delay(1_200)

        val mediaInfo = getMediaInfo(controlUrl)
        DiagnosticsLog.add(
            if (mediaInfo == null) {
                "mediaInfo=null"
            } else {
                "mediaInfo duration=${mediaInfo.durationMs} uri=" +
                    DiagnosticsLog.redactUrl(mediaInfo.uri)
            },
        )
        val transportActions = getCurrentTransportActions(controlUrl)
        DiagnosticsLog.add("transport actions=${transportActions ?: "null"}")

        var state: String? = null
        var lastPosition: Long? = null
        var advanced = false
        var attempt = 0
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt +
            if (media.verifyPlayback) VERIFY_PLAYBACK_MS else SHORT_PLAYBACK_MS
        while (attempt < 20 && System.currentTimeMillis() - startedAt <= deadline) {
            if (attempt > 0) delay(900)
            state = getTransportState(controlUrl)
            val positionInfo = getPositionInfo(controlUrl)
            val position = positionInfo?.relTimeMs
            if (position != null) {
                if (lastPosition != null && position > lastPosition + 400) {
                    advanced = true
                }
                lastPosition = position
            }
            Log.i(
                "DlnaPlayer",
                "${media.label} attempt=$attempt state=$state position=$lastPosition " +
                    "trackDuration=${positionInfo?.trackDurationMs} advanced=$advanced",
            )
            DiagnosticsLog.add(
                "${media.label} state=$state position=$lastPosition " +
                    "trackDuration=${positionInfo?.trackDurationMs} advanced=$advanced",
            )
            if (DlnaPlaybackRules.isFailure(state)) break
            if (DlnaPlaybackRules.isConfirmed(state, advanced)) break
            attempt += 1
        }

        if (DlnaPlaybackRules.isFailure(state)) {
            Log.w("DlnaPlayer", "${media.label} failed with state=$state")
            throw DlnaPlaybackException(
                "${media.label}: la TV no pudo abrirlo (estado $state).",
                state,
            )
        }

        val ambiguous = DlnaPlaybackRules.isAmbiguous(
            verify = media.verifyPlayback,
            state = state,
            advanced = advanced,
        )

        DiagnosticsLog.add(
            "${media.label} result state=$state advanced=$advanced ambiguous=$ambiguous",
        )
        return DlnaResult(
            state = state,
            accepted = true,
            positionAdvanced = advanced,
            ambiguous = ambiguous,
        )
    }

    private fun getTransportState(
        controlUrl: String,
        httpClient: OkHttpClient = client,
    ): String? = runCatching {
        val body = call(
            controlUrl = controlUrl,
            serviceType = SERVICE,
            action = "GetTransportInfo",
            args = listOf("InstanceID" to "0"),
            httpClient = httpClient,
        )
        Soap.parseState(body)
    }.getOrNull()

    private fun getPositionInfo(
        controlUrl: String,
        httpClient: OkHttpClient = client,
    ): PositionInfo? = runCatching {
        val body = call(
            controlUrl = controlUrl,
            serviceType = SERVICE,
            action = "GetPositionInfo",
            args = listOf("InstanceID" to "0"),
            httpClient = httpClient,
        )
        PositionInfo(
            relTimeMs = Soap.parseRelTime(body),
            trackDurationMs = Soap.parseTrackDuration(body),
        )
    }.getOrNull()

    private fun getMediaInfo(controlUrl: String): DlnaMediaInfo? = runCatching {
        val body = call(
            controlUrl = controlUrl,
            serviceType = SERVICE,
            action = "GetMediaInfo",
            args = listOf("InstanceID" to "0"),
        )
        DlnaMediaInfo(
            durationMs = Soap.parseMediaDuration(body),
            uri = Regex("""<CurrentURI>\s*([^<]*?)\s*</CurrentURI>""")
                .find(body)?.groupValues?.getOrNull(1)?.trim(),
        )
    }.onFailure {
        DiagnosticsLog.add("mediaInfo failed: ${it.message}")
    }.getOrNull()

    private fun getCurrentTransportActions(controlUrl: String): String? = runCatching {
        val body = call(
            controlUrl = controlUrl,
            serviceType = SERVICE,
            action = "GetCurrentTransportActions",
            args = listOf("InstanceID" to "0"),
        )
        Soap.parseCurrentTransportActions(body)
    }.onFailure {
        DiagnosticsLog.add("transport actions failed: ${it.message}")
    }.getOrNull()

    private fun probeMedia(url: String): MediaProbe? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .head()
            .build()
        probeClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w("DlnaPlayer", "HEAD $url -> ${response.code}")
                DiagnosticsLog.add("HEAD ${DiagnosticsLog.redactUrl(url)} -> ${response.code}")
                null
            } else {
                val probe = MediaProbe(
                    sizeBytes = response.header("Content-Length")?.toLongOrNull(),
                    durationSec = (
                        response.header("X-Duration")
                            ?: response.header("Content-Duration")
                        )?.toDoubleOrNull()?.roundToInt(),
                    acceptRanges = response.header("Accept-Ranges")
                        ?.equals("bytes", ignoreCase = true) == true,
                )
                Log.i("DlnaPlayer", "HEAD $url -> ${response.code} $probe")
                DiagnosticsLog.add("HEAD ${DiagnosticsLog.redactUrl(url)} -> ${response.code} $probe")
                probe
            }
        }
    }.onFailure {
        Log.w("DlnaPlayer", "HEAD failed $url", it)
        DiagnosticsLog.add("HEAD failed ${DiagnosticsLog.redactUrl(url)}: ${it.message}")
    }.getOrNull()

    private fun call(
        controlUrl: String,
        serviceType: String,
        action: String,
        args: List<Pair<String, String>>,
        httpClient: OkHttpClient = client,
    ): String {
        val body = Soap.envelope(serviceType, action, args)
        val request = Request.Builder()
            .url(controlUrl)
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .header("SOAPACTION", "\"$serviceType#$action\"")
            .header("User-Agent", "Android/14 UPnP/1.1 CasteaTV/1.0")
            .header("X-AV-Client-Info", "av=5.0; cn=\"Castea\"; mn=\"Castea\"; mv=\"1.0\"")
            .post(body.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = Soap.parseError(text)
                throw DlnaPlaybackException(
                    "La TV rechazó $action${detail?.let { ": $it" }.orEmpty()}",
                )
            }
            // Some renderers return a SOAP fault with HTTP 200.
            if (text.contains("<s:Fault", ignoreCase = true) ||
                text.contains("<Fault", ignoreCase = true)
            ) {
                val detail = Soap.parseError(text)
                throw DlnaPlaybackException(
                    "La TV rechazó $action${detail?.let { ": $it" }.orEmpty()}",
                )
            }
            return text
        }
    }

    companion object {
        private const val SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val CONNECTION_MANAGER = "urn:schemas-upnp-org:service:ConnectionManager:1"
        private const val HLS_APPLE = "application/vnd.apple.mpegurl"

        // Some Samsung renderers only recognize the legacy HLS MIME spelling.
        private const val HLS_LEGACY = "application/x-mpegURL"

        // Give a direct HTTPS file enough time to show position progress.
        private const val VERIFY_PLAYBACK_MS = 12_000L
        private const val SHORT_PLAYBACK_MS = 4_000L

        /**
         * Samsung QLED DLNA renderers do not advertise HLS, but they do play a
         * chunked MPEG-TS stream served as video/mpeg. Other renderers may accept
         * HLS/MP4/direct files.
         */
        internal fun mediaCandidates(
            stream: StreamInfo,
            localHlsUrl: String? = null,
            localTsUrl: String? = null,
            localFileUrl: String? = null,
            localFileMime: String? = null,
        ): List<DlnaMedia> = buildList {
            val direct = stream.directHlsUrl

            localFileUrl?.takeIf { it.isNotBlank() }?.let {
                add(
                    DlnaMedia(
                        it,
                        localFileMime ?: "video/mpeg",
                        "proxy HTTP de archivo",
                        seekable = true,
                    ),
                )
            }
            localTsUrl?.takeIf { it.isNotBlank() }?.let {
                add(DlnaMedia(it, "video/mpeg", "TS local"))
            }
            localHlsUrl?.takeIf { it.isNotBlank() }?.let {
                add(DlnaMedia(it, HLS_LEGACY, "proxy local"))
                add(DlnaMedia(it, HLS_APPLE, "proxy local (MIME Apple)"))
            }
            // A server-side MPEG-TS/MP4 URL avoids using the phone as a server.
            stream.fileUrl?.takeIf { it.isNotBlank() }?.let {
                add(
                    DlnaMedia(
                        it,
                        dlnaMime(stream.fileMimeType),
                        "archivo directo",
                        seekable = true,
                        verifyPlayback = it.startsWith("https://", ignoreCase = true),
                    ),
                )
            }
            stream.mp4Url?.let {
                add(
                    DlnaMedia(
                        it,
                        "video/mp4",
                        "MP4 directo",
                        seekable = true,
                        verifyPlayback = it.startsWith("https://", ignoreCase = true),
                    ),
                )
            }
            direct?.let {
                add(DlnaMedia(it, HLS_APPLE, "HLS directo"))
                add(DlnaMedia(it, HLS_LEGACY, "HLS directo (MIME legacy)"))
            }
        }.distinctBy { it.url to it.mimeType }

        private fun dlnaMime(mime: String?): String = when {
            mime == null -> "video/mpeg"
            mime.contains("mp2t", ignoreCase = true) ||
                mime.contains("mpeg", ignoreCase = true) -> "video/mpeg"
            else -> mime
        }
    }
}
