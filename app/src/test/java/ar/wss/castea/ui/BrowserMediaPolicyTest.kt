package ar.wss.castea.ui

import ar.wss.castea.model.StreamInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserMediaPolicyTest {
    private fun hls(url: String = "https://cdn.example/master.m3u8") =
        StreamInfo.direct(url)

    private fun mp4(url: String = "https://cdn.example/clip.mp4") =
        StreamInfo.direct(url)

    private fun ts(url: String = "https://cdn.example/movie.ts") =
        StreamInfo.direct(url)

    @Test
    fun acceptsFirstCandidate() {
        assertTrue(BrowserMediaPolicy.shouldReplace(null, hls()))
        assertTrue(BrowserMediaPolicy.shouldReplace(null, mp4()))
    }

    @Test
    fun prefersManifestOverProgressiveFile() {
        assertTrue(BrowserMediaPolicy.shouldReplace(ts(), hls()))
        assertTrue(BrowserMediaPolicy.shouldReplace(mp4(), hls()))
    }

    @Test
    fun keepsManifestOverLaterFileOrVariant() {
        assertFalse(BrowserMediaPolicy.shouldReplace(hls(), mp4()))
        assertFalse(BrowserMediaPolicy.shouldReplace(hls(), hls("https://cdn.example/720p.m3u8")))
        assertFalse(BrowserMediaPolicy.shouldReplace(hls(), ts()))
    }

    @Test
    fun keepsFirstProgressiveFile() {
        assertFalse(BrowserMediaPolicy.shouldReplace(mp4("https://cdn.example/a.mp4"), mp4("https://cdn.example/b.mp4")))
        assertFalse(BrowserMediaPolicy.shouldReplace(ts("https://cdn.example/a.ts"), ts("https://cdn.example/b.ts")))
    }

    @Test
    fun ignoresSameUrl() {
        assertFalse(BrowserMediaPolicy.shouldReplace(hls(), hls()))
        assertFalse(BrowserMediaPolicy.shouldReplace(mp4(), mp4()))
    }
}
