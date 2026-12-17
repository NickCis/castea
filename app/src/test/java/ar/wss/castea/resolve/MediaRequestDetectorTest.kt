package ar.wss.castea.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRequestDetectorTest {
    @Test
    fun detectsHlsAndDashManifests() {
        assertEquals(MediaKind.HLS, MediaRequestDetector.detect("https://cdn.example/master.m3u8?token=1"))
        assertEquals(MediaKind.DASH, MediaRequestDetector.detect("https://cdn.example/manifest.mpd"))
        assertTrue(MediaRequestDetector.isManifest(MediaKind.HLS))
        assertTrue(MediaRequestDetector.isManifest(MediaKind.DASH))
    }

    @Test
    fun detectsProgressiveFiles() {
        listOf("clip.mp4", "clip.m4v", "clip.webm", "clip.mkv", "clip.mov").forEach { file ->
            assertEquals(MediaKind.FILE, MediaRequestDetector.detect("https://cdn.example/$file?v=2"))
        }
        assertFalse(MediaRequestDetector.isManifest(MediaKind.FILE))
    }

    @Test
    fun detectsTs() {
        assertEquals(MediaKind.TS, MediaRequestDetector.detect("https://cdn.example/movie.ts"))
        assertEquals(MediaKind.TS, MediaRequestDetector.detect("HTTPS://CDN.EXAMPLE/MOVIE.M2TS"))
        assertFalse(MediaRequestDetector.isManifest(MediaKind.TS))
    }

    @Test
    fun ignoresNonMediaAndLocalSchemes() {
        assertNull(MediaRequestDetector.detect("https://example.com/page"))
        assertNull(MediaRequestDetector.detect("https://example.com/app.js"))
        assertNull(MediaRequestDetector.detect("blob:https://example.com/123"))
        assertNull(MediaRequestDetector.detect("data:video/mp4;base64,AAAA"))
        assertNull(MediaRequestDetector.detect("file:///sdcard/video.mp4"))
    }

    @Test
    fun identifiesSubtitlePlaylists() {
        assertTrue(MediaRequestDetector.isLikelySubtitle("https://cdn.example/subs.m3u8"))
        assertTrue(MediaRequestDetector.isLikelySubtitle("https://cdn.example/captions/es.m3u8"))
        assertFalse(MediaRequestDetector.isLikelySubtitle("https://cdn.example/master.m3u8"))
    }

    @Test
    fun ignoresQueryAndFragmentWhenMatchingExtension() {
        assertEquals(
            MediaKind.HLS,
            MediaRequestDetector.detect("https://cdn.example/live.m3u8?token=abc#fragment"),
        )
        assertNull(MediaRequestDetector.detect("https://cdn.example/live.m3u8.jpg"))
    }

    @Test
    fun detectsManifestsHiddenInProxyQuery() {
        assertEquals(
            MediaKind.HLS,
            MediaRequestDetector.detect(
                "https://site.example/api/hls?url=https%3A%2F%2Fcdn.example%2Fmaster.m3u8%3Ftoken%3D1",
            ),
        )
        assertEquals(
            MediaKind.DASH,
            MediaRequestDetector.detect(
                "https://proxy.example/stream?u=https://cdn.example/manifest.mpd&x=1",
            ),
        )
    }

    @Test
    fun doesNotUnwrapProxiedSegments() {
        assertNull(
            MediaRequestDetector.detect(
                "https://site.example/api/hls?url=https%3A%2F%2Fcdn.example%2Fsegment-1.ts",
            ),
        )
    }
}
