package ar.wss.castea.cast

import ar.wss.castea.AppText
import ar.wss.castea.R

import ar.wss.castea.core.AppPreferences
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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

/**
 * Samsung Tizen remote-control WebSocket.
 *
 * Opening the TV browser is an undocumented-but-stable Tizen command:
 * ms.channel.emit / ed.apps.launch with appId org.tizen.browser and the URL in metaTag.
 */
class SamsungTvClient(
    private val http: OkHttpClient,
    private val prefs: AppPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client: OkHttpClient = http.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    suspend fun openBrowser(host: String, url: String): Result<Unit> = withContext(Dispatchers.IO) {
        val savedToken = prefs.samsungToken(host)
        val first = attempt(host, url, savedToken)
        val error = first.exceptionOrNull()
        if (error is SamsungUnauthorizedException && savedToken != null) {
            prefs.clearSamsungToken(host)
            attempt(host, url, null)
        } else {
            first
        }
    }

    private suspend fun attempt(host: String, url: String, token: String?): Result<Unit> {
        val port = when {
            SamsungRest.canReachTcp(host, 8002, timeoutMs = 700) -> 8002
            SamsungRest.canReachTcp(host, 8001, timeoutMs = 700) -> 8001
            else -> return Result.failure(
                SamsungConnectionException(
                    AppText.get(
                        R.string.samsung_connect_failed,
                        "No pude conectar a la TV Samsung en $host. Revisá que esté encendida.",
                        host,
                    ),
                ),
            )
        }

        return try {
            withTimeout(45_000) {
                suspendCancellableCoroutine { continuation ->
                    val scheme = if (port == 8002) "https" else "http"
                    val wsUrl = "$scheme://$host:$port/api/v2/channels/samsung.remote.control"
                        .toHttpUrl()
                        .newBuilder()
                        .addQueryParameter(
                            "name",
                            Base64.getEncoder().encodeToString(APP_NAME.toByteArray(Charsets.UTF_8)),
                        )
                        .apply { token?.takeIf { it.isNotBlank() }?.let { addQueryParameter("token", it) } }
                        .build()

                    val request = Request.Builder()
                        .url(wsUrl)
                        .header("Origin", "$scheme://$host:$port")
                        .build()

                    var socket: WebSocket? = null
                    val finished = AtomicBoolean(false)
                    val connected = AtomicBoolean(false)
                    val sentAny = AtomicBoolean(false)

                    fun finish(result: Result<Unit>) {
                        if (!finished.compareAndSet(false, true)) return
                        if (continuation.isActive) continuation.resume(result)
                    }

                    fun fail(message: String) = finish(Result.failure(SamsungConnectionException(message)))

                    val listener = object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                            socket = webSocket
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                            when (json.optString("event")) {
                                "ms.channel.connect" -> {
                                    val newToken = json.optJSONObject("data")?.optString("token")
                                        ?.takeIf { it.isNotBlank() }
                                    if (newToken != null) prefs.saveSamsungToken(host, newToken)

                                    if (!connected.compareAndSet(false, true)) return
                                    scope.launch {
                                        for ((index, variant) in BROWSER_VARIANTS.withIndex()) {
                                            if (finished.get()) return@launch
                                            val sent = webSocket.send(
                                                browserCommand(url, variant),
                                            )
                                            if (!sent) break
                                            sentAny.set(true)
                                            delay(if (index == 0) 1_000L else 900L)
                                        }
                                        if (sentAny.get()) {
                                            finish(Result.success(Unit))
                                        } else {
                                            fail(
                                                AppText.get(
                                                    R.string.samsung_browser_rejected,
                                                    "La TV no aceptó la orden de abrir el navegador.",
                                                ),
                                            )
                                        }
                                        delay(800)
                                        runCatching { webSocket.close(1000, "done") }
                                    }
                                }

                                "ms.channel.unauthorized" -> finish(
                                    Result.failure(SamsungUnauthorizedException()),
                                )

                                "ms.error" -> {
                                    // Some TVs answer unsupported app ids with ms.error
                                    // but still accept another browser variant.
                                    if (!connected.get()) {
                                        val message = json.optJSONObject("data")
                                            ?.optString("message")
                                            ?.takeIf { it.isNotBlank() }
                                        fail(
                                            message ?: AppText.get(
                                                R.string.samsung_connection_rejected,
                                                "La TV rechazó la conexión.",
                                            ),
                                        )
                                    }
                                }
                            }
                        }

                        override fun onFailure(
                            webSocket: WebSocket,
                            t: Throwable,
                            response: okhttp3.Response?,
                        ) {
                            fail(
                                AppText.get(
                                    R.string.samsung_ws_failed,
                                    "No se pudo conectar con la TV Samsung: " +
                                        (t.message ?: t.javaClass.simpleName),
                                    t.message ?: t.javaClass.simpleName,
                                ),
                            )
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            if (!finished.get()) {
                                if (sentAny.get()) {
                                    finish(Result.success(Unit))
                                } else {
                                    fail(
                                        AppText.get(
                                            R.string.samsung_ws_closed,
                                            "La TV cerró la conexión " +
                                                "(${reason.ifBlank { code.toString() }}).",
                                            reason.ifBlank { code.toString() },
                                        ),
                                    )
                                }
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
                SamsungConnectionException(
                    AppText.get(
                        R.string.samsung_no_response,
                        "La TV no respondió. Si apareció un permiso en la pantalla, aceptalo y volvé a intentar.",
                    ),
                ),
            )
        } catch (error: Exception) {
            Result.failure(
                SamsungConnectionException(
                    error.message ?: AppText.get(
                        R.string.samsung_browser_open_failed,
                        "No se pudo abrir el navegador de la TV.",
                    ),
                    error,
                ),
            )
        }
    }

    private fun browserCommand(url: String, variant: BrowserLaunch): String {
        val data = JSONObject()
            .put("action_type", variant.actionType)
            .put("app_type", if (variant.actionType == "DEEP_LINK") 2 else 1)
            .put("appId", variant.appId)
            .put("metaTag", url)
        return JSONObject()
            .put("method", "ms.channel.emit")
            .put(
                "params",
                JSONObject()
                    .put("event", "ed.apps.launch")
                    .put("to", "host")
                    .put("data", data),
            )
            .toString()
    }

    private data class BrowserLaunch(val appId: String, val actionType: String)

    companion object {
        private const val APP_NAME = "Castea"

        /**
         * Samsung has no public deep-link API. Different Tizen versions accept
         * different browser app ids and action types, so try the known variants.
         */
        private val BROWSER_VARIANTS = listOf(
            BrowserLaunch("org.tizen.browser", "NATIVE_LAUNCH"),
            BrowserLaunch("org.tizen.browser", "DEEP_LINK"),
            BrowserLaunch("3202010022079", "DEEP_LINK"),
            BrowserLaunch("3201907018784", "DEEP_LINK"),
            BrowserLaunch("3202010022079", "NATIVE_LAUNCH"),
            BrowserLaunch("3201907018784", "NATIVE_LAUNCH"),
        )
    }
}

class SamsungConnectionException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class SamsungUnauthorizedException : Exception(
    AppText.get(
        R.string.samsung_token_rejected,
        "La TV rechazó el token de acceso. Hay que aceptar el permiso en la TV.",
    ),
)
