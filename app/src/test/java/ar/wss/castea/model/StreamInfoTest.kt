package ar.wss.castea.model

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamInfoTest {
    @Test
    fun hlsMimeTypeMatchesMedia3() {
        // Media3 1.5.x only recognizes its own HLS MIME spelling. Using
        // application/vnd.apple.mpegurl makes ExoPlayer build a progressive
        // source and fail with UnrecognizedInputFormatException ("Source error").
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamMime.HLS)
    }

    @Test
    fun directPlaylistUsesMedia3HlsMimeType() {
        val stream = StreamInfo.direct("https://cdn.example/master.m3u8")

        assertEquals(MimeTypes.APPLICATION_M3U8, stream.playbackMimeType)
        assertEquals(StreamMime.HLS, stream.playbackMimeType)
    }
}
