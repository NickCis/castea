package ar.wss.castea.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamJsonParserTest {
    @Test
    fun parsesBackendPayload() {
        val json = """
            {
              "hls": "https://cdn.example/master.m3u8?token=1",
              "hlsProxy": "/api/hls?url=x",
              "dash": "https://cdn.example/master.mpd",
              "title": "Un capítulo",
              "description": "Sinopsis",
              "poster": "https://img.example/p.jpg",
              "subtitles": [
                {"language":"es","type":"text/vtt","url":"https://cdn.example/es.vtt"},
                {"language":"en","type":"application/ttml+xml","url":"https://cdn.example/en.ttml"}
              ]
            }
        """.trimIndent()

        val parsed = StreamJsonParser.parse(json, "https://example.com/api/data/1")

        assertEquals("https://cdn.example/master.m3u8?token=1", parsed.hlsUrl)
        assertEquals("https://example.com/api/hls?url=x", parsed.hlsProxyUrl)
        assertEquals("https://cdn.example/master.mpd", parsed.dashUrl)
        assertEquals("Un capítulo", parsed.title)
        assertEquals("Sinopsis", parsed.description)
        assertEquals(2, parsed.subtitles.size)
        assertEquals("text/vtt", parsed.subtitles[0].mimeType)
        assertEquals("application/ttml+xml", parsed.subtitles[1].mimeType)
    }

    @Test
    fun parsesGenericSources() {
        val json = """
            {"data":{"title":"Episodio","sources":[{"file":"https://cdn.example/a.m3u8","type":"hls"}]}}
        """.trimIndent()

        val parsed = StreamJsonParser.parse(json, "https://site.example/api")
        assertEquals("https://cdn.example/a.m3u8", parsed.hlsUrl)
        assertEquals("Episodio", parsed.title)
    }

    @Test
    fun parsesNestedStitchedStream() {
        val json = """
            {"stitchedstream":{"source":"https://cdn.example/nested.m3u8?x=1"}}
        """.trimIndent()

        val parsed = StreamJsonParser.parse(json, "https://service.example")
        assertEquals("https://cdn.example/nested.m3u8?x=1", parsed.hlsUrl)
    }

    @Test
    fun reportsServerError() {
        val json = """{"error":"COUNTRY_BLOCKED","hint":"Usá un proxy"}"""
        val error = runCatching { StreamJsonParser.parse(json, "https://x/") }.exceptionOrNull()
        assertTrue(error is StreamResolveException)
        assertTrue(error!!.message!!.contains("COUNTRY_BLOCKED"))
    }

    @Test
    fun handlesJsonArray() {
        val json = """[{"url":"https://cdn.example/a.m3u8"}]"""
        assertEquals("https://cdn.example/a.m3u8", StreamJsonParser.parse(json, "https://x/").hlsUrl)
    }

    @Test
    fun ignoresBifTrickPlayAsPoster() {
        val parsed = StreamJsonParser.parse(
            """{"hls":"https://cdn.example/a.m3u8","poster":"https://vod.example/pvw-hi.bif?token=1"}""",
            "https://x/",
        )
        assertNull(parsed.posterUrl)
    }

    @Test
    fun keepsRealPoster() {
        val parsed = StreamJsonParser.parse(
            """{"hls":"https://cdn.example/a.m3u8","poster":"https://img.example/p.jpg"}""",
            "https://x/",
        )
        assertEquals("https://img.example/p.jpg", parsed.posterUrl)
    }

    @Test
    fun missingMediaThrows() {
        val error = runCatching {
            StreamJsonParser.parse("""{"title":"sin video"}""", "https://x/")
        }.exceptionOrNull()
        assertTrue(error is StreamResolveException)
    }
}
