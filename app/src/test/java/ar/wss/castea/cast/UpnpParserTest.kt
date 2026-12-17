package ar.wss.castea.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UpnpParserTest {
    @Test
    fun parsesMediaRendererDescription() {
        val xml = """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <friendlyName>[TV] Samsung Series (32)</friendlyName>
                <manufacturer>Samsung Electronics</manufacturer>
                <modelName>20_KANTS2_FHD_BASIC</modelName>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/AVTransport1</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val parsed = UpnpParser.parse(xml, "http://192.168.0.49:9197/dmr")

        assertEquals("[TV] Samsung Series (32)", parsed.friendlyName)
        assertEquals("Samsung Electronics", parsed.manufacturer)
        assertEquals(
            "http://192.168.0.49:9197/upnp/control/AVTransport1",
            parsed.avTransport?.controlUrl,
        )
    }

    @Test
    fun parsesPrefixedTagsAndAbsoluteControlUrl() {
        val xml = """
            <root><device>
              <friendlyName>TV LG</friendlyName>
              <serviceList><service>
                <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                <controlURL>http://192.168.0.5:1234/control</controlURL>
              </service></serviceList>
            </device></root>
        """.trimIndent()

        val parsed = UpnpParser.parse(xml, "http://192.168.0.5:1234/desc.xml")
        assertNotNull(parsed.avTransport)
        assertEquals("http://192.168.0.5:1234/control", parsed.avTransport?.controlUrl)
    }

    @Test
    fun returnsNoTransportWhenMissing() {
        val parsed = UpnpParser.parse(
            "<root><device><friendlyName>Router</friendlyName></device></root>",
            "http://192.168.0.1/desc.xml",
        )
        assertNull(parsed.avTransport)
    }
}
