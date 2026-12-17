package ar.wss.castea.cast

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class SamsungDeviceInfo(
    val name: String?,
    val model: String?,
    val os: String?,
)

object SamsungRest {
    suspend fun info(http: OkHttpClient, host: String): SamsungDeviceInfo? = withContext(Dispatchers.IO) {
        for (url in listOf("https://$host:8002/api/v2/", "http://$host:8001/api/v2/")) {
            val result = runCatching {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "CasteaTV/1.0")
                    .get()
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string().orEmpty()
                    val root = JSONObject(body)
                    val device = root.optJSONObject("device") ?: root
                    SamsungDeviceInfo(
                        name = device.optString("name").takeIf { it.isNotBlank() },
                        model = device.optString("model").takeIf { it.isNotBlank() }
                            ?: device.optString("modelName").takeIf { it.isNotBlank() },
                        os = device.optString("OS").takeIf { it.isNotBlank() },
                    )
                }
            }.getOrNull()
            if (result != null) return@withContext result
        }
        null
    }

    fun canReachTcp(host: String, port: Int, timeoutMs: Int = 1_500): Boolean = runCatching {
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress(host, port), timeoutMs)
        }
        true
    }.getOrDefault(false)
}
