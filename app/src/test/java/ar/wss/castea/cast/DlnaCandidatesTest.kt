package ar.wss.castea.cast

import ar.wss.castea.model.StreamInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaCandidatesTest {
    @Test
    fun prefersLocalTsThenLocalHls() {
        val stream = StreamInfo(
            title = "QLED",
            hlsUrl = "https://cdn.example/master.m3u8",
            sourceInput = "https://site/watch/1",
        )

        val candidates = DlnaController.mediaCandidates(
            stream = stream,
            localHlsUrl = "http://192.168.1.20:1234/s/x/m.m3u8",
            localTsUrl = "http://192.168.1.20:1234/s/x/movie.ts",
        )

        assertEquals("http://192.168.1.20:1234/s/x/movie.ts", candidates[0].url)
        assertEquals("video/mpeg", candidates[0].mimeType)
        assertEquals("http://192.168.1.20:1234/s/x/m.m3u8", candidates[1].url)
        assertEquals("application/x-mpegURL", candidates[1].mimeType)
    }

    @Test
    fun directHlsHasTwoMimeAttempts() {
        val stream = StreamInfo(
            title = "Directo",
            hlsUrl = "https://cdn.example/master.m3u8",
            sourceInput = "https://cdn.example/master.m3u8",
        )

        val candidates = DlnaController.mediaCandidates(stream)

        assertEquals(2, candidates.size)
        assertTrue(candidates.all { it.url == stream.hlsUrl })
        assertEquals(
            listOf("application/vnd.apple.mpegurl", "application/x-mpegURL"),
            candidates.map { it.mimeType },
        )
    }

    @Test
    fun tsFileUsesDlnaMpeg() {
        val stream = StreamInfo(
            title = "TS",
            fileUrl = "https://cdn.example/clip.ts",
            fileMimeType = "video/mp2t",
            sourceInput = "https://cdn.example/clip.ts",
        )

        val candidates = DlnaController.mediaCandidates(stream)

        assertEquals(1, candidates.size)
        assertEquals("https://cdn.example/clip.ts", candidates[0].url)
        assertEquals("video/mpeg", candidates[0].mimeType)
    }

    @Test
    fun serverTsIsPreferredWhenNoLocalProxy() {
        val stream = StreamInfo(
            title = "Server TS",
            hlsUrl = "https://cdn.example/master.m3u8",
            fileUrl = "https://site.example/api/ts/1/movie.ts",
            fileMimeType = "video/mp2t",
            sourceInput = "https://site.example/watch/1",
        )

        val candidates = DlnaController.mediaCandidates(stream)

        assertEquals("https://site.example/api/ts/1/movie.ts", candidates[0].url)
        assertEquals("video/mpeg", candidates[0].mimeType)
        assertTrue(candidates[0].seekable)
        assertTrue(candidates[0].verifyPlayback)
    }

    @Test
    fun localFileProxyIsPreferred() {
        val stream = StreamInfo(
            title = "Archivo",
            hlsUrl = "https://cdn.example/master.m3u8",
            fileUrl = "https://cdn.example/video.mp4",
            fileMimeType = "video/mp4",
            sourceInput = "https://site.example/watch/1",
        )

        val candidates = DlnaController.mediaCandidates(
            stream = stream,
            localFileUrl = "http://192.168.1.20:1234/s/x/media.mp4",
            localFileMime = "video/mp4",
        )

        assertEquals("http://192.168.1.20:1234/s/x/media.mp4", candidates[0].url)
        assertEquals("video/mp4", candidates[0].mimeType)
        assertTrue(candidates[0].seekable)
    }

    @Test
    fun mp4OnlyUsesMp4() {
        val stream = StreamInfo(
            title = "MP4",
            mp4Url = "https://cdn.example/video.mp4",
            sourceInput = "https://cdn.example/video.mp4",
        )

        val candidates = DlnaController.mediaCandidates(stream)

        assertEquals(1, candidates.size)
        assertEquals("video/mp4", candidates[0].mimeType)
    }
}
