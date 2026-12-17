package ar.wss.castea.cast

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SsdpResponse(
    val location: String,
    val usn: String? = null,
    val st: String? = null,
    val server: String? = null,
    val remoteIp: String? = null,
)

object SsdpParser {
    fun parse(text: String, remoteIp: String? = null): SsdpResponse? {
        val lines = text.replace("\r\n", "\n").split('\n').filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        if (!lines.first().contains("200", ignoreCase = true)) return null

        val headers = lines.drop(1).mapNotNull { line ->
            val index = line.indexOf(':')
            if (index <= 0) return@mapNotNull null
            line.substring(0, index).trim().lowercase() to line.substring(index + 1).trim()
        }.toMap()

        val location = headers["location"]?.takeIf { it.isNotBlank() } ?: return null
        return SsdpResponse(
            location = location,
            usn = headers["usn"],
            st = headers["st"],
            server = headers["server"],
            remoteIp = remoteIp,
        )
    }
}

class SsdpScanner(context: Context) {
    private val appContext = context.applicationContext

    suspend fun scan(timeoutMs: Long = 4_000L): List<SsdpResponse> = withContext(Dispatchers.IO) {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("lanzar-ssdp")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }

        val socket = DatagramSocket(null)
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(0))
            socket.soTimeout = 350
            socket.broadcast = true

            val group = InetAddress.getByName(GROUP_ADDRESS)
            val requests = SEARCH_TARGETS.map { target ->
                buildRequest(target).toByteArray(Charsets.UTF_8)
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            var nextSend = 0L
            val found = LinkedHashMap<String, SsdpResponse>()

            while (System.currentTimeMillis() < deadline) {
                if (System.currentTimeMillis() >= nextSend) {
                    requests.forEach { payload ->
                        runCatching {
                            socket.send(DatagramPacket(payload, payload.size, group, SSDP_PORT))
                        }
                    }
                    nextSend = System.currentTimeMillis() + 1_200
                }

                val buffer = ByteArray(8 * 1024)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val response = SsdpParser.parse(text, packet.address?.hostAddress) ?: continue
                    val key = response.usn ?: response.location
                    found.putIfAbsent(key, response)
                } catch (_: java.net.SocketTimeoutException) {
                    // Keep listening until the deadline.
                } catch (error: Exception) {
                    if (socket.isClosed) break
                    // A bad packet must not abort discovery.
                }
            }

            found.values.toList()
        } catch (error: Exception) {
            emptyList()
        } finally {
            runCatching { socket.close() }
            runCatching { lock?.release() }
        }
    }

    private fun buildRequest(target: String): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: $GROUP_ADDRESS:$SSDP_PORT\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: 2\r\n")
        append("ST: $target\r\n")
        append("USER-AGENT: Android/14 UPnP/1.1 CasteaTV/1.0\r\n")
        append("\r\n")
    }

    companion object {
        private const val GROUP_ADDRESS = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private val SEARCH_TARGETS = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:samsung.com:device:RemoteControlReceiver:1",
            "urn:lge-com:device:TV:1",
            "ssdp:all",
        )
    }
}
