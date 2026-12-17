package ar.wss.castea.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SsdpParserTest {
    @Test
    fun parsesCaseInsensitiveHeaders() {
        val response = """
            HTTP/1.1 200 OK
            CACHE-CONTROL: max-age=1800
            Location: http://192.168.0.49:9197/dmr
            SERVER: Linux/1.0 UPnP/1.0 Samsung DTV DMR/1.0
            ST: urn:schemas-upnp-org:device:MediaRenderer:1
            USN: uuid:abc::urn:schemas-upnp-org:device:MediaRenderer:1

        """.trimIndent()

        val parsed = SsdpParser.parse(response, "192.168.0.49")
        assertEquals("http://192.168.0.49:9197/dmr", parsed?.location)
        assertEquals("Linux/1.0 UPnP/1.0 Samsung DTV DMR/1.0", parsed?.server)
        assertEquals("192.168.0.49", parsed?.remoteIp)
    }

    @Test
    fun ignoresNonOkResponses() {
        assertNull(SsdpParser.parse("HTTP/1.1 404 Not Found\nLOCATION: http://x/"))
    }

    @Test
    fun ignoresResponsesWithoutLocation() {
        assertNull(SsdpParser.parse("HTTP/1.1 200 OK\nST: ssdp:all"))
    }
}
