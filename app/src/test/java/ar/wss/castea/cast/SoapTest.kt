package ar.wss.castea.cast

import ar.wss.castea.model.StreamMime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoapTest {
    @Test
    fun escapesAndDoubleEscapesDidlMetadata() {
        val didl = Didl.metadata(
            title = "A & B",
            url = "https://cdn.example/a.m3u8?x=1&y=2",
            mimeType = StreamMime.HLS,
        )

        assertTrue(didl.contains("A &amp; B"))
        assertTrue(didl.contains("x=1&amp;y=2"))
        assertTrue(didl.contains("protocolInfo=\"http-get:*:${StreamMime.HLS}:*\""))

        val envelope = Soap.envelope(
            "urn:schemas-upnp-org:service:AVTransport:1",
            "SetAVTransportURI",
            listOf("InstanceID" to "0", "CurrentURIMetaData" to didl),
        )
        assertTrue(envelope.contains("CurrentURIMetaData"))
        assertTrue(envelope.contains("&amp;amp;"))
        assertTrue(envelope.contains("SetAVTransportURI"))
    }

    @Test
    fun parsesSinkProtocolInfo() {
        val body = """
            <SinkProtocolInfo>http-get:*:video/mp4:*,http-get:*:video/mpeg:*</SinkProtocolInfo>
        """.trimIndent()

        assertEquals(
            listOf("http-get:*:video/mp4:*", "http-get:*:video/mpeg:*"),
            Soap.parseSinkProtocolInfo(body),
        )
    }

    @Test
    fun parsesSamsungSinkElement() {
        val body = """
            <u:GetProtocolInfoResponse xmlns:u="urn:schemas-upnp-org:service:ConnectionManager:1">
              <Source></Source>
              <Sink>http-get:*:video/mpeg:*,http-get:*:video/mp4:*</Sink>
            </u:GetProtocolInfoResponse>
        """.trimIndent()

        assertEquals(
            listOf("http-get:*:video/mpeg:*", "http-get:*:video/mp4:*"),
            Soap.parseSinkProtocolInfo(body),
        )
    }

    @Test
    fun parsesPositionAndDuration() {        val body = """
            <TrackDuration>0:42:07</TrackDuration>
            <RelTime>0:01:02.500</RelTime>
        """.trimIndent()

        assertEquals(2_527_000L, Soap.parseTrackDuration(body))
        assertEquals(62_500L, Soap.parseRelTime(body))
        assertNull(Soap.parseRelTime("<RelTime>NOT_IMPLEMENTED</RelTime>"))
    }

    @Test
    fun includesDurationSizeAndSeekFlags() {
        val didl = Didl.metadata(
            title = "Video",
            url = "https://cdn.example/movie.ts",
            mimeType = "video/mpeg",
            durationSeconds = 2527,
            sizeBytes = 12_345,
            seekable = true,
        )

        assertTrue(didl.contains("""duration="0:42:07.000""""))
        assertTrue(didl.contains("""size="12345""""))
        assertTrue(didl.contains("DLNA.ORG_OP=01"))
    }

    @Test
    fun advertisesByteAndTimeSeek() {
        val didl = Didl.metadata(
            title = "Video",
            url = "http://phone:8080/movie.ts",
            mimeType = "video/mpeg",
            durationSeconds = 2527,
            sizeBytes = 12_345,
            seekable = true,
            timeSeek = true,
        )

        assertTrue(didl.contains("DLNA.ORG_OP=11"))
    }

    @Test
    fun parsesState() {        assertEquals(
            "PLAYING",
            Soap.parseState("<CurrentTransportState>PLAYING</CurrentTransportState>"),
        )
        assertNull(Soap.parseState("<xml/>"))
    }

    @Test
    fun parsesSoapFault() {
        val body = """
            <s:Fault><detail><UPnPError>
              <errorCode>714</errorCode>
              <errorDescription>Illegal MIME-type</errorDescription>
            </UPnPError></detail></s:Fault>
        """.trimIndent()
        assertEquals("714 Illegal MIME-type", Soap.parseError(body))
        assertNotNull(Soap.parseError("<html>error</html>"))
    }
}
