package ar.wss.castea.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaCapabilitiesTest {
    @Test
    fun parsesCommonSinkProtocols() {
        val caps = DlnaCapabilities.from(
            listOf(
                "http-get:*:video/mp4:*",
                "http-get:*:video/mpeg:*",
                "http-get:*:application/vnd.apple.mpegurl:*",
            ),
        )

        assertTrue(caps.hasInfo)
        assertTrue(caps.supportsMp4)
        assertTrue(caps.supportsTs)
        assertTrue(caps.supportsHls)
        assertFalse(caps.supportsMkv)
        assertFalse(caps.supportsHttps)
        assertTrue(caps.supports("video/mp4"))
        assertTrue(caps.supports("video/mp2t"))
        assertTrue(caps.supports("application/x-mpegURL"))
        assertFalse(caps.supports("video/x-matroska"))
    }

    @Test
    fun handlesHttpsSinkProtocol() {
        val caps = DlnaCapabilities.from(
            listOf("https-get:*:video/mp4:*"),
        )

        assertTrue(caps.supportsHttps)
        assertTrue(caps.supportsUrl("https://cdn.example/video.mp4", "video/mp4"))
    }

    @Test
    fun rejectsHttpsWhenNotAdvertised() {
        val caps = DlnaCapabilities.from(
            listOf("http-get:*:video/mp4:*"),
        )

        assertFalse(caps.supportsUrl("https://cdn.example/video.mp4", "video/mp4"))
        assertTrue(caps.supportsUrl("http://cdn.example/video.mp4", "video/mp4"))
    }
}
