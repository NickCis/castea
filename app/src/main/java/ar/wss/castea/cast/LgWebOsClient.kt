package ar.wss.castea.cast

import ar.wss.castea.AppText
import ar.wss.castea.R

import ar.wss.castea.core.AppPreferences
import ar.wss.castea.model.StreamMime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import kotlin.coroutines.resume

enum class LgAction { MEDIA, BROWSER }

data class LgResult(val action: LgAction)

/**
 * LG webOS second-screen (SSAP) client.
 *
 * Tries the TV media player first and falls back to opening the web player in the
 * TV browser. Pairing is requested once; the client-key is stored on the phone.
 */
class LgWebOsClient(
    private val http: OkHttpClient,
    private val prefs: AppPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client: OkHttpClient = http.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    suspend fun open(
        host: String,
        hlsUrl: String?,
        tvUrl: String?,
        title: String,
        description: String?,
    ): Result<LgResult> = withContext(Dispatchers.IO) {
        if (hlsUrl == null && tvUrl == null) {
            return@withContext Result.failure(
                LgConnectionException(
                    AppText.get(
                        R.string.lg_no_video_or_page,
                        "Este enlace no tiene un video ni una página para abrir en la TV.",
                    ),
                ),
            )
        }

        val savedKey = prefs.lgClientKey(host)
        val first = attempt(host, hlsUrl, tvUrl, title, description, savedKey)
        val error = first.exceptionOrNull()
        if (error is LgAuthException && savedKey != null) {
            prefs.clearLgClientKey(host)
            attempt(host, hlsUrl, tvUrl, title, description, null)
        } else {
            first
        }
    }

    private suspend fun attempt(
        host: String,
        hlsUrl: String?,
        tvUrl: String?,
        title: String,
        description: String?,
        clientKey: String?,
    ): Result<LgResult> {
        val secure = when {
            SamsungRest.canReachTcp(host, 3000, timeoutMs = 700) -> false
            SamsungRest.canReachTcp(host, 3001, timeoutMs = 700) -> true
            else -> return Result.failure(
                LgConnectionException(
                    AppText.get(
                        R.string.lg_connect_failed,
                        "No pude conectar a la TV LG en $host. Revisá que esté encendida y en la misma red.",
                        host,
                    ),
                ),
            )
        }

        return try {
            withTimeout(60_000) {
                suspendCancellableCoroutine { continuation ->
                    val scheme = if (secure) "https" else "http"
                    val port = if (secure) 3001 else 3000
                    val wsUrl = "$scheme://$host:$port".toHttpUrl()
                    val request = Request.Builder()
                        .url(wsUrl)
                        .header("Origin", "$scheme://$host:$port")
                        .header("User-Agent", "CasteaTV/1.0")
                        .build()

                    var socket: WebSocket? = null
                    var finished = false
                    var registered = false
                    var registerSent = false
                    var mediaSent = false
                    var browserSent = false

                    fun finish(result: Result<LgResult>) {
                        if (finished) return
                        finished = true
                        if (continuation.isActive) continuation.resume(result)
                    }

                    fun fail(error: Exception) = finish(Result.failure(error))
                    fun closeSoon(webSocket: WebSocket) {
                        scope.launch {
                            delay(1_500)
                            runCatching { webSocket.close(1000, "done") }
                        }
                    }

                    fun send(webSocket: WebSocket, payload: JSONObject) {
                        webSocket.send(payload.toString())
                    }

                    fun sendRegister(webSocket: WebSocket) {
                        if (registerSent || registered) return
                        registerSent = true
                        val payload = JSONObject()
                            .put("forcePairing", false)
                            .put("pairingType", "PROMPT")
                            .put("manifest", manifest())
                            .apply { clientKey?.takeIf { it.isNotBlank() }?.let { put("client-key", it) } }
                        send(
                            webSocket,
                            JSONObject()
                                .put("id", "register_0")
                                .put("type", "register")
                                .put("payload", payload),
                        )
                    }

                    fun sendBrowser(webSocket: WebSocket) {
                        if (browserSent || tvUrl == null) {
                            fail(
                                LgConnectionException(
                                    AppText.get(
                                        R.string.lg_no_hls_or_page,
                                        "La TV no pudo reproducir el HLS y no hay una página web para abrir.",
                                    ),
                                ),
                            )
                            return
                        }
                        browserSent = true
                        send(
                            webSocket,
                            JSONObject()
                                .put("id", "browser_0")
                                .put("type", "request")
                                .put("uri", "ssap://system.launcher/launch")
                                .put(
                                    "payload",
                                    JSONObject()
                                        .put("id", "com.webos.app.browser")
                                        .put("params", JSONObject().put("target", tvUrl)),
                                ),
                        )
                    }

                    fun sendMedia(webSocket: WebSocket) {
                        if (mediaSent) return
                        if (hlsUrl == null) {
                            sendBrowser(webSocket)
                            return
                        }
                        mediaSent = true
                        send(
                            webSocket,
                            JSONObject()
                                .put("id", "media_0")
                                .put("type", "request")
                                .put("uri", "ssap://media.viewer/open")
                                .put(
                                    "payload",
                                    JSONObject()
                                        .put("target", hlsUrl)
                                        .put("title", title)
                                        .put("description", description ?: "")
                                        .put("mimeType", StreamMime.HLS),
                                ),
                        )
                    }

                    fun onRegistered(webSocket: WebSocket) {
                        registered = true
                        sendMedia(webSocket)
                    }

                    val listener = object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                            socket = webSocket
                            sendRegister(webSocket)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                            when (val type = json.optString("type")) {
                                "hello" -> sendRegister(webSocket)
                                "registered" -> {
                                    val key = json.optJSONObject("payload")
                                        ?.optString("client-key")
                                        ?.takeIf { it.isNotBlank() }
                                    if (key != null) prefs.saveLgClientKey(host, key)
                                    onRegistered(webSocket)
                                }
                                "response" -> {
                                    val id = json.optString("id")
                                    val payload = json.optJSONObject("payload")
                                    val ok = payload?.optBoolean("returnValue", true) ?: true
                                    when {
                                        id == "register_0" -> {
                                            val key = payload?.optString("client-key")
                                                ?.takeIf { it.isNotBlank() }
                                            if (key != null) prefs.saveLgClientKey(host, key)
                                            if (!ok) {
                                                fail(LgAuthException())
                                            } else {
                                                onRegistered(webSocket)
                                            }
                                        }
                                        id == "media_0" -> {
                                            if (ok) {
                                                finish(Result.success(LgResult(LgAction.MEDIA)))
                                                closeSoon(webSocket)
                                            } else {
                                                sendBrowser(webSocket)
                                            }
                                        }
                                        id == "browser_0" -> {
                                            if (ok) {
                                                finish(Result.success(LgResult(LgAction.BROWSER)))
                                                closeSoon(webSocket)
                                            } else {
                                                fail(
                                                    LgConnectionException(
                                                        AppText.get(
                                                            R.string.lg_browser_rejected,
                                                            "La TV LG rechazó la orden de abrir el navegador.",
                                                        ),
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }
                                "error" -> {
                                    val message = json.optString("error")
                                        .ifBlank {
                                            AppText.get(
                                                R.string.lg_error,
                                                "La TV LG devolvió un error.",
                                            )
                                        }
                                    val id = json.optString("id")
                                    if (id == "media_0" ||
                                        (mediaSent && !browserSent && tvUrl != null)
                                    ) {
                                        sendBrowser(webSocket)
                                    } else if (id == "register_0") {
                                        fail(LgAuthException(message))
                                    } else {
                                        fail(LgConnectionException(message))
                                    }
                                }
                                else -> {
                                    // Some firmware reports a bare "pairing" type.
                                    if (type == "pairing") sendRegister(webSocket)
                                }
                            }
                        }

                        override fun onFailure(
                            webSocket: WebSocket,
                            t: Throwable,
                            response: okhttp3.Response?,
                        ) {
                            fail(
                                LgConnectionException(
                                    AppText.get(
                                        R.string.lg_ws_failed,
                                        "No se pudo conectar con la TV LG: " +
                                            (t.message ?: t.javaClass.simpleName),
                                        t.message ?: t.javaClass.simpleName,
                                    ),
                                    t,
                                ),
                            )
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            if (!finished) {
                                fail(
                                    LgConnectionException(
                                        AppText.get(
                                            R.string.lg_ws_closed,
                                            "La TV LG cerró la conexión (${reason.ifBlank { code.toString() }}).",
                                            reason.ifBlank { code.toString() },
                                        ),
                                    ),
                                )
                            }
                        }
                    }

                    socket = client.newWebSocket(request, listener)
                    continuation.invokeOnCancellation {
                        runCatching { socket?.cancel() }
                    }
                }
            }
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            Result.failure(
                LgConnectionException(
                    AppText.get(
                        R.string.lg_no_response,
                        "La TV LG no respondió. Si apareció una solicitud de emparejamiento, aceptala y reintentá.",
                    ),
                ),
            )
        } catch (error: Exception) {
            Result.failure(
                LgConnectionException(
                    error.message ?: AppText.get(
                        R.string.lg_send_failed,
                        "No se pudo transmitir a la TV LG.",
                    ),
                    error,
                ),
            )
        }
    }

    private fun manifest(): JSONObject {
        val permissions = org.json.JSONArray(
            listOf(
                "LAUNCH",
                "LAUNCH_WEBAPP",
                "APP_TO_APP",
                "CLOSE",
                "TEST_OPEN",
                "TEST_PROTECTED",
                "CONTROL_AUDIO",
                "CONTROL_DISPLAY",
                "CONTROL_INPUT_JOYSTICK",
                "CONTROL_INPUT_MEDIA_RECORDING",
                "CONTROL_INPUT_MEDIA_PLAYBACK",
                "CONTROL_INPUT_TV",
                "CONTROL_INPUT_TEXT",
                "CONTROL_MOUSE_AND_KEYBOARD",
                "CONTROL_POWER",
                "READ_APP_STATUS",
                "READ_CURRENT_CHANNEL",
                "READ_INPUT_DEVICE_LIST",
                "READ_INSTALLED_APPS",
                "READ_INSTALLED_APPS_WITH_PAUSE",
                "READ_LGE_SDX",
                "READ_LGE_TV_INPUT_EVENTS",
                "READ_NOTIFICATIONS",
                "READ_POWER_STATE",
                "READ_RUNNING_APPS",
                "READ_TV_CURRENT_TIME",
                "READ_UPDATE_INFO",
                "SEARCH",
                "UPDATE_FROM_REMOTE_APP",
                "WRITE_NOTIFICATION_ALERT",
                "WRITE_SETTINGS",
            ),
        )

        val signed = JSONObject()
            .put("created", "2024-01-01T00:00:00.000Z")
            .put("appId", "ar.wss.castea")
            .put("vendorId", "ar.wss")
            .put(
                "localizedAppNames",
                JSONObject().put("", "Castea").put("es", "Castea"),
            )
            .put(
                "localizedVendorNames",
                JSONObject().put("", "Castea"),
            )
            .put("permissions", permissions)
            .put("serial", "castea-tv-0001")

        return JSONObject()
            .put("manifestVersion", 1)
            .put("appVersion", "1.0.0")
            .put("signed", signed)
            .put("permissions", permissions)
    }
}

class LgConnectionException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class LgAuthException(
    message: String = AppText.get(
        R.string.lg_pairing_rejected,
        "La TV LG rechazó el emparejamiento.",
    ),
) : Exception(message)
