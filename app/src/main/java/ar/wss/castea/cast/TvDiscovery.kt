package ar.wss.castea.cast

import ar.wss.castea.AppText
import ar.wss.castea.R

import android.content.Context
import ar.wss.castea.core.AppPreferences
import ar.wss.castea.model.ManualTv
import ar.wss.castea.model.TvBrand
import ar.wss.castea.model.TvDevice
import ar.wss.castea.model.TvProtocol
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

class TvDiscovery(
    context: Context,
    private val http: OkHttpClient,
    private val prefs: AppPreferences,
) {
    private val appContext = context.applicationContext
    private val descriptionClient: OkHttpClient = http.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun discover(): List<TvDevice> = withContext(Dispatchers.IO) {
        val manual = prefs.manualTvs().mapNotNull { manualDevice(it) }
        val responses = runCatching { SsdpScanner(appContext).scan() }.getOrDefault(emptyList())

        val unique = responses
            .distinctBy { it.location }
            .take(MAX_DESCRIPTIONS)

        val discovered = coroutineScope {
            unique.map { response ->
                async(Dispatchers.IO) { resolve(response) }
            }.awaitAll().filterNotNull()
        }

        merge(discovered + manual)
    }

    /**
     * Validates a manually entered IP and stores enough information to connect.
     * Throws [TvDiscoveryException] with a user-facing message when nothing answers.
     */
    suspend fun identifyManual(hostInput: String, protocol: TvProtocol): ManualTv =
        withContext(Dispatchers.IO) {
            val host = normalizeHost(hostInput)
                ?: throw TvDiscoveryException(AppText.get(R.string.tv_invalid_ip, "Ingresá una IP válida, por ejemplo 192.168.0.49."))

            when (protocol) {
                TvProtocol.SAMSUNG -> {
                    val info = SamsungRest.info(http, host)
                    val reachable = info != null ||
                        SamsungRest.canReachTcp(host, 8002) ||
                        SamsungRest.canReachTcp(host, 8001)
                    if (!reachable) {
                        throw TvDiscoveryException(
                            AppText.get(
                                R.string.tv_samsung_connect_failed,
                                "No pude conectar a la TV Samsung en $host. Revisá la IP y que esté encendida.",
                                host,
                            ),
                        )
                    }
                    ManualTv(host, info?.name ?: AppText.get(R.string.tv_samsung_name, "TV Samsung ($host)", host), TvProtocol.SAMSUNG)
                }

                TvProtocol.LG -> {
                    val reachable = SamsungRest.canReachTcp(host, 3000) ||
                        SamsungRest.canReachTcp(host, 3001)
                    if (!reachable) {
                        throw TvDiscoveryException(
                            AppText.get(
                                R.string.tv_lg_connect_failed,
                                "No pude conectar a la TV LG en $host. Revisá la IP y que esté encendida.",
                                host,
                            ),
                        )
                    }
                    ManualTv(host, AppText.get(R.string.tv_lg_name, "TV LG ($host)", host), TvProtocol.LG)
                }

                TvProtocol.AUTO -> {
                    val samsung = SamsungRest.info(http, host)
                    if (samsung != null) {
                        return@withContext ManualTv(
                            host,
                            samsung.name ?: AppText.get(R.string.tv_samsung_name, "TV Samsung ($host)", host),
                            TvProtocol.SAMSUNG,
                        )
                    }
                    if (SamsungRest.canReachTcp(host, 3000) ||
                        SamsungRest.canReachTcp(host, 3001)
                    ) {
                        return@withContext ManualTv(host, AppText.get(R.string.tv_lg_name, "TV LG ($host)", host), TvProtocol.LG)
                    }
                    if (SamsungRest.canReachTcp(host, 8002) ||
                        SamsungRest.canReachTcp(host, 8001)
                    ) {
                        return@withContext ManualTv(host, "TV Samsung ($host)", TvProtocol.SAMSUNG)
                    }
                    throw TvDiscoveryException(
                        AppText.get(
                            R.string.tv_detect_failed,
                            "No pude detectar la TV en $host. Probá eligiendo Samsung o LG manualmente.",
                            host,
                        ),
                    )
                }
            }
        }

    private fun resolve(response: SsdpResponse): TvDevice? {
        val host = runCatching { URI(response.location).host }.getOrNull()
            ?: response.remoteIp
            ?: return null

        val description = try {
            val xml = fetchDescription(response.location)
            UpnpParser.parse(xml, response.location)
        } catch (error: Exception) {
            null
        }

        val brand = detectBrand(
            manufacturer = description?.manufacturer,
            model = description?.modelName,
            name = description?.friendlyName,
            hint = listOfNotNull(response.server, response.st, response.usn, response.location)
                .joinToString(" "),
        )
        val avTransport = description?.avTransport?.controlUrl

        // Generic routers/NAS that are not AVTransport renderers are noise.
        if (avTransport == null && brand == TvBrand.GENERIC) return null

        val fallbackName = when (brand) {
            TvBrand.SAMSUNG -> "TV Samsung ($host)"
            TvBrand.LG -> "TV LG ($host)"
            TvBrand.GENERIC -> "TV ($host)"
        }
        val name = description?.friendlyName
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: fallbackName

        return TvDevice(
            id = "host:$host",
            name = name,
            host = host,
            model = description?.modelName,
            brand = brand,
            avTransportUrl = avTransport,
            connectionManagerUrl = description?.connectionManager?.controlUrl,
        )
    }

    private fun fetchDescription(location: String): String {
        val request = Request.Builder()
            .url(location)
            .header("User-Agent", "Android/14 UPnP/1.1 CasteaTV/1.0")
            .header("Accept", "text/xml, application/xml, */*")
            .get()
            .build()
        return descriptionClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body?.string().orEmpty()
            if (body.length > MAX_DESCRIPTION_CHARS) error("Descripción demasiado grande")
            body
        }
    }

    fun manualDevice(manual: ManualTv): TvDevice? {
        val brand = when (manual.protocol) {
            TvProtocol.SAMSUNG -> TvBrand.SAMSUNG
            TvProtocol.LG -> TvBrand.LG
            TvProtocol.AUTO -> return null
        }
        val fallback = when (brand) {
            TvBrand.SAMSUNG -> "TV Samsung (${manual.host})"
            TvBrand.LG -> "TV LG (${manual.host})"
            TvBrand.GENERIC -> "TV (${manual.host})"
        }
        return TvDevice(
            id = "host:${manual.host}",
            name = manual.name?.takeIf { it.isNotBlank() } ?: fallback,
            host = manual.host,
            brand = brand,
            manual = true,
        )
    }

    private fun merge(devices: List<TvDevice>): List<TvDevice> {
        val groups = devices.groupBy { it.host }
        return groups.map { (host, group) ->
            val withDlna = group.firstOrNull { it.supportsDlna }
            val samsung = group.firstOrNull { it.supportsSamsung }
            val lg = group.firstOrNull { it.supportsLg }
            val best = withDlna ?: samsung ?: lg ?: group.first()
            val brand = when {
                samsung != null -> TvBrand.SAMSUNG
                lg != null -> TvBrand.LG
                else -> best.brand
            }
            val name = group.map { it.name }
                .firstOrNull { !it.startsWith("TV (") && !it.contains("($host)") }
                ?: group.first().name
            val model = group.firstNotNullOfOrNull { it.model }
            TvDevice(
                id = "host:$host",
                name = name,
                host = host,
                model = model,
                brand = brand,
                avTransportUrl = withDlna?.avTransportUrl,
                connectionManagerUrl = withDlna?.connectionManagerUrl
                    ?: group.firstNotNullOfOrNull { it.connectionManagerUrl },
                manual = group.any { it.manual },
            )
        }.sortedWith(
            compareByDescending<TvDevice> { it.supportsDlna }
                .thenByDescending { it.supportsSamsung || it.supportsLg }
                .thenBy { it.name.lowercase() },
        )
    }

    private fun detectBrand(
        manufacturer: String?,
        model: String?,
        name: String?,
        hint: String,
    ): TvBrand {
        val haystack = listOfNotNull(manufacturer, model, name, hint)
            .joinToString(" ")
            .lowercase()
        return when {
            haystack.contains("samsung") ||
                haystack.contains("tizen") ||
                haystack.contains("kants") ||
                haystack.contains("the frame") -> TvBrand.SAMSUNG
            haystack.contains("lg electronics") ||
                haystack.contains("webos") ||
                haystack.contains("lge-com") ||
                haystack.contains("lge.com") ||
                Regex("""\blg\b""").containsMatchIn(haystack) -> TvBrand.LG
            else -> TvBrand.GENERIC
        }
    }

    private fun normalizeHost(input: String): String? {
        val trimmed = input.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
        if (trimmed.isBlank()) return null
        val host = runCatching { URI("http://$trimmed").host }.getOrNull() ?: return null
        if (!host.matches(Regex("""^[a-zA-Z0-9._:-]+$"""))) return null
        return host
    }

    companion object {
        private const val MAX_DESCRIPTIONS = 20
        private const val MAX_DESCRIPTION_CHARS = 512 * 1024
    }
}

class TvDiscoveryException(message: String) : Exception(message)
