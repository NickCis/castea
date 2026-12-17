package ar.wss.castea.cast

import ar.wss.castea.AppText
import ar.wss.castea.R

import android.util.Log
import ar.wss.castea.core.DiagnosticsLog
import ar.wss.castea.core.HttpClients
import ar.wss.castea.model.StreamInfo
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class LocalProxySession(
    val baseUrl: String,
    val masterUrl: String,
    val sessionId: String,
)

data class LocalTsSession(
    val baseUrl: String,
    val tsUrl: String,
    val hlsUrl: String,
    val sessionId: String,
    val segmentCount: Int,
)

class LocalProxyException(message: String) : Exception(message)

data class LocalProxyStatus(
    val sessionId: String? = null,
    val running: Boolean = false,
    val activeClients: Int = 0,
    val bytesSent: Long = 0,
    val lastEndReason: String? = null,
    val lastEndAt: Long = 0,
)

/**
 * Small HTTP HLS/media proxy that runs on the phone.
 *
 * Some DLNA renderers reject long/tokenized HTTPS URLs, or do not support HLS
 * at all. This proxy gives the TV a short local URL and can serve:
 *  - a rewritten HLS playlist or a chunked MPEG-TS stream,
 *  - a direct file pass-through (MP4/TS/WebM/...) with Range forwarding.
 *
 * The proxy is intentionally session based and LAN-only; it is not a general
 * purpose internet proxy.
 */
class LocalHlsProxy(
    private val http: OkHttpClient = HttpClients.streaming,
    private val hostProvider: () -> String? = { defaultLocalIpv4() },
) {
    private val executor = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var session: Session? = null

    @Volatile
    private var running = false

    @Volatile
    private var activeClient: Socket? = null

    @Volatile
    private var activeFileClient: Socket? = null

    private val activeClients = AtomicInteger(0)
    private val streamGeneration = AtomicInteger(0)
    private val segmentClient = http.newBuilder()
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
    private val _status = MutableStateFlow(LocalProxyStatus())
    val status: StateFlow<LocalProxyStatus> = _status.asStateFlow()

    suspend fun start(stream: StreamInfo): LocalProxySession = withContext(Dispatchers.IO) {
        val upstream = stream.directHlsUrl
            ?: throw LocalProxyException(
                AppText.get(R.string.proxy_no_hls, "El video no tiene un HLS que se pueda proxear."),
            )
        val host = hostProvider()?.takeIf { it.isNotBlank() }
            ?: throw LocalProxyException(
                AppText.get(
                    R.string.proxy_no_wifi_ip,
                    "No encontré la IP Wi-Fi del teléfono. La TV tiene que estar en la misma red.",
                ),
            )

        synchronized(this@LocalHlsProxy) {
            stopLocked("new-session")

            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(0), 50)
            val sessionId = UUID.randomUUID().toString().replace("-", "").take(12)
            val proxySession = Session(sessionId)
            val masterKey = proxySession.register(upstream, "m.m3u8")
            val baseUrl = "http://$host:${socket.localPort}/s/$sessionId"

            server = socket
            session = proxySession
            running = true
            resetStatus(sessionId)
            acceptThread = Thread(
                { acceptLoop(socket, proxySession, baseUrl) },
                "lanzar-hls-proxy",
            ).apply {
                isDaemon = true
                start()
            }

            DiagnosticsLog.add(
                "proxy HLS start $baseUrl url=${DiagnosticsLog.redactUrl(upstream)}",
            )
            LocalProxySession(
                baseUrl = baseUrl,
                masterUrl = "$baseUrl/$masterKey",
                sessionId = sessionId,
            )
        }
    }

    /**
     * Start a local MPEG-TS stream. This is the path that works on Samsung
     * QLED DLNA renderers: they do not advertise HLS, but they play a chunked
     * `video/mpeg` TS stream.
     *
     * The same server also exposes the rewritten HLS playlist for renderers
     * that do support HLS.
     */
    suspend fun startTs(stream: StreamInfo, startSeconds: Int = 0): LocalTsSession =
        withContext(Dispatchers.IO) {
        val upstream = stream.directHlsUrl
            ?: throw LocalProxyException(
                AppText.get(
                    R.string.proxy_no_hls_remux,
                    "El video no tiene un HLS que se pueda remuxear.",
                ),
            )
        val host = hostProvider()?.takeIf { it.isNotBlank() }
            ?: throw LocalProxyException(
                AppText.get(
                    R.string.proxy_no_wifi_ip,
                    "No encontré la IP Wi-Fi del teléfono. La TV tiene que estar en la misma red.",
                ),
            )
        val segments = resolveTsSegments(upstream, startSeconds)

        synchronized(this@LocalHlsProxy) {
            stopLocked("new-session")

            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(0), 50)
            val sessionId = UUID.randomUUID().toString().replace("-", "").take(12)
            val proxySession = Session(sessionId)
            proxySession.urls["m.m3u8"] = upstream
            proxySession.tsSegments = segments
            val baseUrl = "http://$host:${socket.localPort}/s/$sessionId"

            server = socket
            session = proxySession
            running = true
            resetStatus(sessionId)
            acceptThread = Thread(
                { acceptLoop(socket, proxySession, baseUrl) },
                "lanzar-media-proxy",
            ).apply {
                isDaemon = true
                start()
            }

            DiagnosticsLog.add(
                "proxy TS start $baseUrl segments=${segments.size} start=$startSeconds " +
                    "upstream=${DiagnosticsLog.redactUrl(upstream)}",
            )
            LocalTsSession(
                baseUrl = baseUrl,
                tsUrl = "$baseUrl/movie.ts",
                hlsUrl = "$baseUrl/m.m3u8",
                sessionId = sessionId,
                segmentCount = segments.size,
            )
        }
    }

    /**
     * Pass-through proxy for a direct file (MP4/TS/WebM/MKV/...). It keeps the
     * upstream format and relays Range, Content-Length and Content-Range, so
     * renderers that reject HTTPS or need byte seeking can use a local HTTP
     * URL without remuxing.
     */
    suspend fun startFile(url: String, mimeType: String): LocalProxySession =
        withContext(Dispatchers.IO) {
            val host = hostProvider()?.takeIf { it.isNotBlank() }
                ?: throw LocalProxyException(
                    AppText.get(
                    R.string.proxy_no_wifi_ip,
                    "No encontré la IP Wi-Fi del teléfono. La TV tiene que estar en la misma red.",
                ),
                )

            synchronized(this@LocalHlsProxy) {
                stopLocked("new-session")

                val socket = ServerSocket()
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(0), 50)
                val sessionId = UUID.randomUUID().toString().replace("-", "").take(12)
                val proxySession = Session(sessionId)
                val fileName = "media${extensionForMime(url, mimeType)}"
                proxySession.urls[fileName] = url
                proxySession.contentTypes[fileName] = mimeType
                proxySession.timeSeek = true
                proxySession.directFile = true
                val baseUrl = "http://$host:${socket.localPort}/s/$sessionId"

                server = socket
                session = proxySession
                running = true
                resetStatus(sessionId)
                acceptThread = Thread(
                    { acceptLoop(socket, proxySession, baseUrl) },
                    "lanzar-file-proxy",
                ).apply {
                    isDaemon = true
                    start()
                }

                DiagnosticsLog.add(
                    "proxy file start $baseUrl/$fileName url=" +
                        DiagnosticsLog.redactUrl(url),
                )
                LocalProxySession(
                    baseUrl = baseUrl,
                    masterUrl = "$baseUrl/$fileName",
                    sessionId = sessionId,
                )
            }
        }

    fun stop(reason: String = "stop-called") {
        synchronized(this) {
            stopLocked(reason = reason)
        }
    }

    private fun stopLocked(reason: String = "stopped") {
        if (running) {
            DiagnosticsLog.add("proxy stop reason=$reason")
            _status.update {
                it.copy(
                    running = false,
                    activeClients = 0,
                    lastEndReason = reason,
                    lastEndAt = System.currentTimeMillis(),
                )
            }
            activeClients.set(0)
        }
        running = false
        runCatching { activeClient?.close() }
        activeClient = null
        runCatching { activeFileClient?.close() }
        activeFileClient = null
        runCatching { server?.close() }
        server = null
        acceptThread = null
        session = null
    }

    private fun resetStatus(sessionId: String) {
        activeClients.set(0)
        _status.value = LocalProxyStatus(
            sessionId = sessionId,
            running = true,
        )
    }

    private fun acceptLoop(
        serverSocket: ServerSocket,
        proxySession: Session,
        baseUrl: String,
    ) {
        while (running) {
            val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
            val count = activeClients.incrementAndGet()
            _status.update { it.copy(activeClients = count) }
            DiagnosticsLog.add(
                "proxy socket open ${client.inetAddress?.hostAddress}:${client.port} " +
                    "session=${proxySession.id} clients=$count",
            )
            executor.execute {
                try {
                    handleClient(client, proxySession, baseUrl)
                } finally {
                    runCatching { client.close() }
                    val left = activeClients.decrementAndGet().coerceAtLeast(0)
                    _status.update { it.copy(activeClients = left) }
                    DiagnosticsLog.add(
                        "proxy socket close ${client.inetAddress?.hostAddress}:${client.port} " +
                            "session=${proxySession.id} clients=$left",
                    )
                }
            }
        }
    }

    private fun handleClient(client: Socket, proxySession: Session, baseUrl: String) {
        client.soTimeout = 20_000
        val request = readRequest(client.getInputStream()) ?: return respond(
            client,
            400,
            "Bad Request",
            "Solicitud inválida",
        )

        val interestingRequest =
            request.headers["range"] != null ||
                request.headers["timeseekrange.dlna.org"] != null ||
                request.path.contains("/movie.ts") ||
                request.path.endsWith(".m3u8") ||
                request.path.contains("/media.")
        if (interestingRequest) {
            DiagnosticsLog.add(
                "proxy ${request.method} ${request.path} " +
                    "range=${request.headers["range"] ?: "-"} " +
                    "timeSeek=${request.headers["timeseekrange.dlna.org"] ?: "-"}",
            )
        }

        if (request.method == "OPTIONS") {
            writeHeaders(client, 204, "No Content", emptyMap())
            return
        }

        if (request.method != "GET" && request.method != "HEAD") {
            return respond(client, 405, "Method Not Allowed", "Solo GET/HEAD")
        }

        val parts = request.path.substringBefore('?').split('/').filter { it.isNotBlank() }
        if (parts.size < 3 || parts[0] != "s" || parts[1] != proxySession.id) {
            return respond(client, 404, "Not Found", "Sesión desconocida")
        }
        val key = parts[2]
        val tsSegments = proxySession.tsSegments
        if (key == "movie.ts" && tsSegments != null) {
            handleTs(client, request, tsSegments)
            return
        }

        val upstream = proxySession.urls[key]
            ?: return respond(client, 404, "Not Found", "Recurso desconocido")

        val requestBuilder = Request.Builder()
            .url(upstream)
            .header("User-Agent", HttpClients.USER_AGENT)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
        var timeSeekStart: Double? = null
        var timeSeekDuration: Double? = null
        var timeSeekOffset: Long? = null
        if (proxySession.timeSeek && request.headers["range"] == null) {
            val timeSeekHeader = request.headers["timeseekrange.dlna.org"]
            val startSeconds = parseNptStart(timeSeekHeader)
            if (startSeconds != null) {
                val meta = ensureUpstreamMeta(proxySession, upstream)
                if (meta != null) {
                    val (durationSeconds, sizeBytes) = meta
                    val safeStart = startSeconds.coerceIn(
                        0.0,
                        (durationSeconds - 0.1).coerceAtLeast(0.0),
                    )
                    var offset = ((safeStart / durationSeconds) * sizeBytes)
                        .toLong()
                        .coerceIn(0, (sizeBytes - 1).coerceAtLeast(0))
                    if (upstream.substringBefore('?').endsWith(".ts", ignoreCase = true)) {
                        offset -= offset % 188L
                    }
                    requestBuilder.header("Range", "bytes=$offset-")
                    timeSeekStart = safeStart
                    timeSeekDuration = durationSeconds
                    timeSeekOffset = offset
                    DiagnosticsLog.add(
                        "proxy timeSeek ${formatNpt(safeStart)} -> bytes=$offset",
                    )
                }
            }
        }
        request.headers["range"]?.let { requestBuilder.header("Range", it) }

        val upstreamResponse = try {
            http.newCall(
                if (request.method == "HEAD") requestBuilder.head().build()
                else requestBuilder.get().build(),
            ).execute()
        } catch (error: Exception) {
            return respond(client, 502, "Bad Gateway", error.message ?: "Error de red")
        }

        upstreamResponse.use { response ->
            if (!response.isSuccessful && response.code != 206) {
                return respond(
                    client,
                    502,
                    "Bad Gateway",
                    "El origen respondió ${response.code}",
                )
            }

            if (interestingRequest) {
                DiagnosticsLog.add(
                    "proxy upstream ${response.code} " +
                        "len=${response.header("Content-Length") ?: "-"} " +
                        "range=${response.header("Content-Range") ?: "-"} " +
                        "duration=${response.header("X-Duration") ?: "-"}",
                )
            }
            val finalUrl = response.request.url.toString()
            val contentType = response.header("Content-Type").orEmpty()
            val isPlaylist = contentType.contains("mpegurl", ignoreCase = true) ||
                upstream.substringBefore('?').lowercase().endsWith(".m3u8")

            if (isPlaylist) {
                val body = response.body?.string().orEmpty()
                val rewritten = rewritePlaylist(body, finalUrl, proxySession, baseUrl)
                val bytes = rewritten.toByteArray(Charsets.UTF_8)
                writeHeaders(
                    client,
                    200,
                    "OK",
                    mapOf(
                        "Content-Type" to "application/vnd.apple.mpegurl",
                        "Content-Length" to bytes.size.toString(),
                        "Cache-Control" to "no-store",
                    ),
                )
                if (request.method != "HEAD") {
                    client.getOutputStream().use { it.write(bytes) }
                }
            } else {
                val contentLength = response.header("Content-Length")
                val headers = buildMap {
                    put(
                        "Content-Type",
                        proxySession.contentTypes[key]
                            ?: contentType.ifBlank { "application/octet-stream" },
                    )
                    put("Cache-Control", "no-store")
                    contentLength?.let { put("Content-Length", it) }
                    response.header("Content-Range")?.let { put("Content-Range", it) }
                    response.header("Accept-Ranges")?.let { put("Accept-Ranges", it) }
                    response.header("X-Duration")?.let { put("X-Duration", it) }
                    response.header("Content-Duration")?.let { put("Content-Duration", it) }
                }.toMutableMap()
                if (timeSeekStart != null && timeSeekDuration != null) {
                    headers["TimeSeekRange.dlna.org"] =
                        "npt=${formatNpt(timeSeekStart)}-" +
                            "${formatNpt(timeSeekDuration)}/${formatNpt(timeSeekDuration)}"
                }
                writeHeaders(client, response.code, reasonFor(response.code), headers)
                if (request.method != "HEAD") {
                    if (proxySession.directFile) {
                        val responseStart = if (response.code == 206) {
                            parseRangeStart(request.headers["range"]) ?: timeSeekOffset ?: 0L
                        } else {
                            0L
                        }
                        val previous = activeFileClient
                        activeFileClient = client
                        if (previous != null && previous !== client) {
                            DiagnosticsLog.add("proxy file closing previous client")
                            runCatching { previous.close() }
                        }
                        streamFileBody(
                            client = client,
                            request = request,
                            upstream = upstream,
                            proxySession = proxySession,
                            initialResponse = response,
                            initialStart = responseStart,
                        )
                        if (activeFileClient === client) activeFileClient = null
                    } else {
                        val input = response.body?.byteStream()
                        if (input != null) {
                            client.getOutputStream().use { output ->
                                input.use { copy(input, output) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun parseRangeStart(value: String?): Long? {
        val match = Regex("""bytes=(\d+)""").find(value ?: return null) ?: return null
        return match.groupValues.getOrNull(1)?.toLongOrNull()
    }

    private fun streamFileBody(
        client: Socket,
        request: HttpRequest,
        upstream: String,
        proxySession: Session,
        initialResponse: Response,
        initialStart: Long,
    ) {
        val output = client.getOutputStream()
        var response = initialResponse
        var sent = 0L
        var reconnects = 0
        var reason = "completed"
        val expectedLength = initialResponse.header("Content-Length")?.toLongOrNull()
        val startedAt = System.currentTimeMillis()
        val generation = streamGeneration.incrementAndGet()
        _status.update {
            it.copy(
                bytesSent = 0,
                lastEndReason = null,
                lastEndAt = 0,
            )
        }
        try {
            while (true) {
                var upstreamError: Exception? = null
                val input = response.body?.byteStream()
                if (input == null) {
                    reason = "upstream-empty"
                    break
                }
                try {
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = try {
                            input.read(buffer)
                        } catch (error: Exception) {
                            upstreamError = error
                            break
                        }
                        if (read <= 0) break
                        try {
                            output.write(buffer, 0, read)
                            output.flush()
                        } catch (error: Exception) {
                            reason = if (expectedLength != null && sent >= expectedLength) {
                                "completed"
                            } else {
                                "tv-disconnected"
                            }
                            DiagnosticsLog.add(
                                "proxy file write failed after ${sent}B " +
                                    "expected=${expectedLength ?: "-"}: ${error.message}",
                            )
                            return
                        }
                        sent += read
                        if (streamGeneration.get() == generation) {
                            _status.update { it.copy(bytesSent = sent) }
                        }
                    }
                } finally {
                    runCatching { input.close() }
                }

                if (upstreamError == null &&
                    expectedLength != null &&
                    sent < expectedLength
                ) {
                    upstreamError = Exception(
                        "upstream EOF at $sent/$expectedLength bytes",
                    )
                }
                if (upstreamError == null) {
                    reason = "completed"
                    break
                }
                if (reconnects >= 2) {
                    reason = "upstream-error"
                    DiagnosticsLog.add(
                        "proxy file upstream failed after ${sent}B and 2 reconnects: " +
                            upstreamError.message,
                    )
                    break
                }
                reconnects += 1
                val resumeAt = initialStart + sent
                DiagnosticsLog.add(
                    "proxy file reconnect attempt=$reconnects at byte=$resumeAt " +
                        "reason=${upstreamError.message}",
                )
                runCatching { response.close() }
                Thread.sleep(500L * reconnects)
                val reconnect = Request.Builder()
                    .url(upstream)
                    .header("User-Agent", HttpClients.USER_AGENT)
                    .header("Accept", "*/*")
                    .header("Accept-Encoding", "identity")
                    .header("Range", "bytes=$resumeAt-")
                    .get()
                    .build()
                val next = runCatching { http.newCall(reconnect).execute() }.getOrNull()
                if (next == null) {
                    reason = "upstream-error"
                    break
                }
                if (next.code != 206) {
                    DiagnosticsLog.add(
                        "proxy file reconnect failed: HTTP ${next.code}",
                    )
                    runCatching { next.close() }
                    reason = "upstream-reconnect-http-${next.code}"
                    break
                }
                response = next
            }
        } catch (error: Exception) {
            reason = "stream-error"
            DiagnosticsLog.add("proxy file stream failed: ${error.message}")
        } finally {
            runCatching { response.close() }
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1)
            val kbps = sent * 8 / elapsed
            DiagnosticsLog.add(
                "proxy file stream end session=${proxySession.id} reason=$reason " +
                    "bytes=$sent elapsed=${elapsed}ms avg=$kbps kbps",
            )
            if (streamGeneration.get() == generation) {
                _status.update {
                    it.copy(
                        bytesSent = sent,
                        lastEndReason = reason,
                        lastEndAt = System.currentTimeMillis(),
                    )
                }
            }
        }
    }

    private fun handleTs(client: Socket, request: HttpRequest, segments: List<String>) {
        if (request.method == "HEAD") {
            writeTsHeaders(client, chunked = false)
            return
        }
        val previous = activeClient
        activeClient = client
        if (previous != null && previous !== client) {
            DiagnosticsLog.add("proxy TS closing previous client")
            runCatching { previous.close() }
        }
        val generation = streamGeneration.incrementAndGet()
        val startedAt = System.currentTimeMillis()
        var sent = 0L
        var reason = "completed"
        _status.update {
            it.copy(
                bytesSent = 0,
                lastEndReason = null,
                lastEndAt = 0,
            )
        }
        try {
            writeTsHeaders(client, chunked = true)
            val output = client.getOutputStream()
            var consecutiveFailures = 0
            var skipped = 0
            for ((index, segmentUrl) in segments.withIndex()) {
                if (!running) {
                    reason = "stopped"
                    break
                }
                val data = fetchSegmentWithRetry(segmentUrl, index + 1, segments.size)
                if (data == null) {
                    consecutiveFailures += 1
                    skipped += 1
                    DiagnosticsLog.add(
                        "TS seg ${index + 1}/${segments.size} skipped " +
                            "(consecutive=$consecutiveFailures totalSkipped=$skipped)",
                    )
                    if (consecutiveFailures >= 3) {
                        reason = "segment-failures"
                        break
                    }
                    if (skipped >= 8) {
                        reason = "too-many-skips"
                        break
                    }
                    continue
                }
                consecutiveFailures = 0
                try {
                    output.write("${data.size.toString(16)}\r\n".toByteArray(Charsets.ISO_8859_1))
                    output.write(data)
                    output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                    output.flush()
                } catch (error: Exception) {
                    reason = "tv-disconnected"
                    DiagnosticsLog.add(
                        "TS write failed after ${sent}B: ${error.message}",
                    )
                    break
                }
                sent += data.size
                _status.update { it.copy(bytesSent = sent) }
                Log.d("LocalHlsProxy", "TS ${index + 1}/${segments.size}: ${data.size} bytes")
            }
            if (reason == "completed") {
                output.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
            }
        } catch (error: Exception) {
            reason = "tv-disconnected"
            Log.w("LocalHlsProxy", "TS stream ended: ${error.message}")
        } finally {
            if (activeClient === client) activeClient = null
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1)
            DiagnosticsLog.add(
                "TS stream end generation=$generation reason=$reason bytes=$sent " +
                    "elapsed=${elapsed}ms avg=${sent * 8 / elapsed} kbps",
            )
            if (streamGeneration.get() == generation) {
                _status.update {
                    it.copy(
                        bytesSent = sent,
                        lastEndReason = reason,
                        lastEndAt = System.currentTimeMillis(),
                    )
                }
            }
        }
    }

    private fun fetchSegmentWithRetry(
        url: String,
        index: Int,
        total: Int,
    ): ByteArray? {
        var lastError: String? = null
        repeat(3) { attempt ->
            val startedAt = System.currentTimeMillis()
            try {
                val response = segmentClient.newCall(
                    Request.Builder()
                        .url(url)
                        .header("User-Agent", HttpClients.USER_AGENT)
                        .header("Accept", "*/*")
                        .header("Accept-Encoding", "identity")
                        .get()
                        .build(),
                ).execute()
                response.use {
                    if (!it.isSuccessful) {
                        lastError = "HTTP ${it.code}"
                        DiagnosticsLog.add(
                            "TS seg $index/$total attempt=${attempt + 1} HTTP ${it.code}",
                        )
                    } else {
                        val bytes = it.body?.bytes() ?: ByteArray(0)
                        if (bytes.isEmpty()) {
                            lastError = "empty body"
                            DiagnosticsLog.add(
                                "TS seg $index/$total attempt=${attempt + 1} empty body",
                            )
                        } else {
                            val elapsed = (System.currentTimeMillis() - startedAt)
                                .coerceAtLeast(1)
                            DiagnosticsLog.add(
                                "TS seg $index/$total attempt=${attempt + 1} ok " +
                                    "bytes=${bytes.size} ms=$elapsed " +
                                    "kbps=${bytes.size * 8 / elapsed}",
                            )
                            return bytes
                        }
                    }
                }
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
                DiagnosticsLog.add(
                    "TS seg $index/$total attempt=${attempt + 1} error=$lastError",
                )
            }
            if (attempt < 2) {
                Thread.sleep(500L * (attempt + 1))
            }
        }
        DiagnosticsLog.add("TS seg $index/$total failed after 3 attempts: $lastError")
        return null
    }

    private fun writeTsHeaders(client: Socket, chunked: Boolean) {
        val text = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: video/mpeg\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Range\r\n")
            append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, X-Duration, TimeSeekRange.dlna.org\r\n")
            if (chunked) append("Transfer-Encoding: chunked\r\n")
            append("\r\n")
        }
        client.getOutputStream().apply {
            write(text.toByteArray(Charsets.ISO_8859_1))
            flush()
        }
    }

    private fun parseNptStart(value: String?): Double? {
        val raw = value?.substringAfter("npt=", "")?.substringBefore('-')?.trim()
            ?: return null
        if (raw.isBlank()) return null
        val parts = raw.split(':').map { it.toDoubleOrNull() ?: return null }
        return when (parts.size) {
            1 -> parts[0]
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    private fun formatNpt(seconds: Double): String {
        val totalMillis = (seconds * 1000).toLong().coerceAtLeast(0)
        val hours = totalMillis / 3_600_000
        val minutes = (totalMillis % 3_600_000) / 60_000
        val secs = (totalMillis % 60_000) / 1000
        val millis = totalMillis % 1000
        return String.format(
            java.util.Locale.US,
            "%02d:%02d:%02d.%03d",
            hours,
            minutes,
            secs,
            millis,
        )
    }

    private fun ensureUpstreamMeta(
        proxySession: Session,
        url: String,
    ): Pair<Double, Long>? {
        proxySession.durationSeconds?.let { duration ->
            proxySession.sizeBytes?.let { size -> return duration to size }
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", HttpClients.USER_AGENT)
            .header("Accept", "*/*")
            .head()
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val size = response.header("Content-Length")?.toLongOrNull()
                    ?: return null
                val duration = (
                    response.header("X-Duration")
                        ?: response.header("Content-Duration")
                    )?.toDoubleOrNull() ?: return null
                if (duration <= 0 || size <= 0) return null
                proxySession.durationSeconds = duration
                proxySession.sizeBytes = size
                duration to size
            }
        } catch (error: Exception) {
            Log.w("LocalHlsProxy", "TimeSeek probe failed: ${error.message}")
            null
        }
    }

    private fun fetchSegment(url: String): ByteArray? = try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", HttpClients.USER_AGENT)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w("LocalHlsProxy", "Segment HTTP ${response.code}")
                null
            } else {
                response.body?.bytes()
            }
        }
    } catch (error: Exception) {
        Log.w("LocalHlsProxy", "Segment failed: ${error.message}")
        null
    }

    private fun fetchText(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", HttpClients.USER_AGENT)
            .header("Accept", "*/*")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw LocalProxyException(
                    AppText.get(
                        R.string.proxy_hls_http_error,
                        "El HLS respondió HTTP ${response.code}.",
                        response.code,
                    ),
                )
            }
            return response.body?.string().orEmpty()
        }
    }

    private fun resolveTsSegments(upstream: String, startSeconds: Int): List<String> {
        val master = fetchText(upstream)
        val isMediaPlaylist = master.contains("#EXTINF") ||
            master.contains("#EXT-X-TARGETDURATION")

        val playlist: String
        val playlistUrl: String
        if (isMediaPlaylist) {
            playlist = master
            playlistUrl = upstream
        } else {
            val variants = mutableListOf<Pair<String, String>>()
            var awaitingVariant: String? = null
            master.split(Regex("\\r?\\n")).forEach { line ->
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("#EXT-X-STREAM-INF") -> awaitingVariant = trimmed
                    awaitingVariant != null && trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
                        variants += resolve(upstream, trimmed) to awaitingVariant!!
                        awaitingVariant = null
                    }
                }
            }
            if (variants.isEmpty()) {
                throw LocalProxyException(
                AppText.get(R.string.proxy_hls_no_variants, "El master HLS no tiene variantes."),
            )
            }
            val (firstUrl, attributes) = variants.first()
            DiagnosticsLog.add("proxy HLS variant=$attributes")
            if (Regex("""AUDIO="[^"]+"""").containsMatchIn(attributes)) {
                throw LocalProxyException(
                    AppText.get(
                        R.string.proxy_hls_separate_audio,
                        "El HLS tiene audio separado. El remux TS no puede " +
                            "unir audio y video; se puede ver en el teléfono o Chromecast.",
                    ),
                )
            }
            playlistUrl = firstUrl
            playlist = fetchText(playlistUrl)
        }

        if (Regex("""#EXT-X-(?:SESSION-)?KEY:METHOD=(?!NONE)""", RegexOption.IGNORE_CASE)
                .containsMatchIn(playlist)
        ) {
            throw LocalProxyException(
                AppText.get(
                    R.string.proxy_hls_encrypted,
                    "El HLS está cifrado; el remux TS no puede descifrarlo.",
                ),
            )
        }

        val segments = playlist.split(Regex("\\r?\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolve(playlistUrl, it) }

        if (segments.isEmpty()) {
            throw LocalProxyException(
                AppText.get(R.string.proxy_hls_no_segments, "La variante HLS no tiene segmentos."),
            )
        }
        if (segments.any { segment ->
                val path = segment.substringBefore('?').lowercase()
                path.endsWith(".m4s") || path.endsWith(".mp4")
            }
        ) {
            throw LocalProxyException(
                AppText.get(
                    R.string.proxy_hls_fmp4,
                    "El HLS usa fMP4, no MPEG-TS; el remux TS no sirve para este video.",
                ),
            )
        }

        val startIndex = segmentIndexForStart(playlist, startSeconds)
        if (startIndex >= segments.size) {
            throw LocalProxyException(
                AppText.get(R.string.proxy_start_out_of_range, "El tiempo de inicio está fuera del video."),
            )
        }
        val selected = segments.drop(startIndex)
        Log.d("LocalHlsProxy", "TS segments: ${selected.size} (start index $startIndex)")
        return selected
    }

    private fun segmentIndexForStart(playlist: String, startSeconds: Int): Int {
        if (startSeconds <= 0) return 0
        var elapsed = 0.0
        var pendingDuration = 0.0
        var index = 0
        for (line in playlist.split(Regex("\\r?\\n"))) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXTINF:")) {
                pendingDuration = trimmed.removePrefix("#EXTINF:")
                    .substringBefore(',')
                    .toDoubleOrNull() ?: 0.0
            } else if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                if (startSeconds < elapsed + pendingDuration) return index
                elapsed += pendingDuration
                pendingDuration = 0.0
                index++
            }
        }
        return index
    }

    private fun rewritePlaylist(
        playlist: String,
        upstreamUrl: String,
        proxySession: Session,
        baseUrl: String,
    ): String = playlist
        .split(Regex("\\r?\\n"))
        .joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> line.replace(URI_ATTRIBUTE) { match ->
                    val raw = match.groupValues[1]
                    if (raw.startsWith("data:", ignoreCase = true) || raw.isBlank()) {
                        match.value
                    } else {
                        val absolute = resolve(upstreamUrl, raw)
                        val key = proxySession.register(absolute)
                        """URI="$baseUrl/$key""""
                    }
                }
                else -> {
                    val absolute = resolve(upstreamUrl, trimmed)
                    val key = proxySession.register(absolute)
                    "$baseUrl/$key"
                }
            }
        } + "\n"

    private fun resolve(baseUrl: String, value: String): String = runCatching {
        URI(baseUrl).resolve(value.trim()).toString()
    }.getOrDefault(value.trim())

    private fun extensionForMime(url: String, mimeType: String): String {
        val mime = mimeType.lowercase()
        return when {
            mime.contains("mp4") -> ".mp4"
            mime.contains("mp2t") || mime.contains("mpeg") -> ".ts"
            mime.contains("webm") -> ".webm"
            mime.contains("matroska") -> ".mkv"
            mime.contains("quicktime") -> ".mov"
            else -> {
                val path = runCatching { URI(url).path }.getOrNull().orEmpty().lowercase()
                when {
                    path.endsWith(".mp4") -> ".mp4"
                    path.endsWith(".m4v") -> ".m4v"
                    path.endsWith(".ts") -> ".ts"
                    path.endsWith(".mts") -> ".mts"
                    path.endsWith(".m2ts") -> ".m2ts"
                    path.endsWith(".webm") -> ".webm"
                    path.endsWith(".mkv") -> ".mkv"
                    path.endsWith(".mov") -> ".mov"
                    else -> ".bin"
                }
            }
        }
    }

    private fun readRequest(input: InputStream): HttpRequest? {
        val buffer = ByteArrayOutputStream()
        var tail = 0
        while (buffer.size() < 32 * 1024) {
            val byte = input.read()
            if (byte == -1) return null
            buffer.write(byte)
            tail = (tail shl 8) or byte
            if (tail == 0x0D0A0D0A) break
        }
        val lines = buffer.toString("ISO-8859-1").split("\r\n")
        val first = lines.firstOrNull()?.split(' ') ?: return null
        if (first.size < 2) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val index = line.indexOf(':')
            if (index <= 0) null
            else line.substring(0, index).trim().lowercase() to line.substring(index + 1).trim()
        }.toMap()
        return HttpRequest(
            method = first[0].uppercase(),
            path = first[1],
            version = first.getOrNull(2) ?: "HTTP/1.0",
            headers = headers,
        )
    }

    private fun writeHeaders(
        client: Socket,
        code: Int,
        reason: String,
        headers: Map<String, String>,
    ) {
        val output = client.getOutputStream()
        val text = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            headers.forEach { (key, value) ->
                append(key).append(": ").append(value).append("\r\n")
            }
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Range\r\n")
            append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, X-Duration, TimeSeekRange.dlna.org\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(text.toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private fun respond(client: Socket, code: Int, reason: String, message: String) {
        runCatching {
            val body = message.toByteArray(Charsets.UTF_8)
            writeHeaders(
                client,
                code,
                reason,
                mapOf(
                    "Content-Type" to "text/plain; charset=utf-8",
                    "Content-Length" to body.size.toString(),
                ),
            )
            client.getOutputStream().use { it.write(body) }
        }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
        output.flush()
    }

    private fun reasonFor(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        404 -> "Not Found"
        else -> "OK"
    }

    private class Session(val id: String) {
        val urls = ConcurrentHashMap<String, String>()
        val contentTypes = ConcurrentHashMap<String, String>()
        @Volatile
        var tsSegments: List<String>? = null
        @Volatile
        var timeSeek = false
        @Volatile
        var directFile = false
        @Volatile
        var durationSeconds: Double? = null
        @Volatile
        var sizeBytes: Long? = null
        private val counter = AtomicInteger(0)

        @Synchronized
        fun register(upstream: String, preferredName: String? = null): String {
            val existing = urls.entries.firstOrNull { it.value == upstream }?.key
            if (existing != null) return existing
            val name = preferredName ?: "${counter.incrementAndGet()}${extensionFor(upstream)}"
            urls[name] = upstream
            return name
        }

        private fun extensionFor(url: String): String {
            val path = runCatching { URI(url).path }.getOrNull().orEmpty().lowercase()
            return when {
                path.endsWith(".m3u8") -> ".m3u8"
                path.endsWith(".ts") -> ".ts"
                path.endsWith(".m4s") -> ".m4s"
                path.endsWith(".mp4") -> ".mp4"
                path.endsWith(".aac") -> ".aac"
                path.endsWith(".vtt") -> ".vtt"
                path.endsWith(".key") -> ".key"
                else -> ".bin"
            }
        }
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val version: String,
        val headers: Map<String, String>,
    )

    companion object {
        private val URI_ATTRIBUTE = Regex("""URI="([^"]+)"""")

        fun defaultLocalIpv4(): String? {
            val interfaces = runCatching { NetworkInterface.getNetworkInterfaces().toList() }
                .getOrDefault(emptyList())

            fun ipv4Of(networkInterface: NetworkInterface?): String? =
                networkInterface?.inetAddresses?.toList()
                    ?.filterIsInstance<Inet4Address>()
                    ?.firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                    ?.hostAddress

            val wifi = interfaces.firstOrNull {
                it.isUp && (it.name == "wlan0" || it.name.startsWith("wlan"))
            }
            return ipv4Of(wifi)
                ?: interfaces.asSequence()
                    .filter { it.isUp && !it.isLoopback }
                    .mapNotNull { ipv4Of(it) }
                    .firstOrNull()
        }
    }
}
