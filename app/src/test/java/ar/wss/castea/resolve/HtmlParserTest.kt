package ar.wss.castea.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlParserTest {
    @Test
    fun parsesOpenGraphAndEscapedPlaylist() {
        val html = """
            <html><head>
              <meta property="og:title" content="Capítulo &quot;especial&quot;">
              <meta property="og:description" content="Una historia">
              <meta property="og:image" content="/poster.jpg">
            </head><body>
              <script>self.__next_f.push([1,"{\"hls\":\"https:\\/\\/cdn.example\\/master.m3u8?x=1\\u0026y=2\"}"])</script>
            </body></html>
        """.trimIndent()

        val parsed = HtmlParser.parse(html, "https://site.example/watch/1")

        assertEquals("Capítulo \"especial\"", parsed.metadata.title)
        assertEquals("Una historia", parsed.metadata.description)
        assertEquals("https://site.example/poster.jpg", parsed.metadata.image)
        assertEquals("https://cdn.example/master.m3u8?x=1&y=2", parsed.hlsUrl)
    }

    @Test
    fun readsJsonLdVideoObject() {
        val html = """
            <html><head><script type="application/ld+json">
            {
              "@context": "https://schema.org",
              "@type": "VideoObject",
              "name": "Episodio LD",
              "description": "Descripción LD",
              "thumbnailUrl": "/poster.jpg",
              "contentUrl": "https://cdn.example/ld.m3u8",
              "encodingFormat": "application/vnd.apple.mpegurl"
            }
            </script></head></html>
        """.trimIndent()

        val parsed = HtmlParser.parse(html, "https://site.example/ld")

        assertEquals("https://cdn.example/ld.m3u8", parsed.hlsUrl)
        assertEquals("Episodio LD", parsed.metadata.title)
        assertEquals("Descripción LD", parsed.metadata.description)
        assertEquals("https://site.example/poster.jpg", parsed.metadata.image)
    }

    @Test
    fun readsJsonLdFileContentUrl() {
        val html = """
            <script type="application/ld+json">
            {"@type":"VideoObject","contentUrl":"https://cdn.example/video.ts"}
            </script>
        """.trimIndent()

        val parsed = HtmlParser.parse(html, "https://site.example/video")

        assertEquals("https://cdn.example/video.ts", parsed.fileUrl)
        assertEquals("video/mp2t", parsed.fileMimeType)
        assertNull(parsed.hlsUrl)
    }

    @Test
    fun readsOgVideoWithType() {
        val html = """
            <meta property="og:video" content="https://cdn.example/live">
            <meta property="og:video:type" content="application/vnd.apple.mpegurl">
        """.trimIndent()

        assertEquals(
            "https://cdn.example/live",
            HtmlParser.parse(html, "https://site.example/").hlsUrl,
        )
    }

    @Test
    fun readsAlternateLink() {
        val html = """
            <link rel="alternate" type="application/vnd.apple.mpegurl" href="/hls/master">
        """.trimIndent()

        assertEquals(
            "https://site.example/hls/master",
            HtmlParser.parse(html, "https://site.example/page").hlsUrl,
        )
    }

    @Test
    fun readsSourceTag() {
        val html = """
            <video controls>
              <source src="/media/live" type="application/x-mpegURL">
            </video>
        """.trimIndent()

        assertEquals(
            "https://site.example/media/live",
            HtmlParser.parse(html, "https://site.example/page").hlsUrl,
        )
    }

    @Test
    fun resolvesRelativePlaylist() {
        val html = """<video src="/stream/episode.m3u8?token=1"></video>"""
        assertEquals(
            "https://site.example/stream/episode.m3u8?token=1",
            HtmlParser.parse(html, "https://site.example/page").hlsUrl,
        )
    }

    @Test
    fun returnsNullWhenNoMedia() {
        val parsed = HtmlParser.parse("<html><body>Sin video</body></html>", "https://site.example/")
        assertNull(parsed.hlsUrl)
        assertNull(parsed.dashUrl)
        assertNull(parsed.mp4Url)
        assertNull(parsed.fileUrl)
    }

    @Test
    fun keepsAmpersandsInMetadata() {
        val html = """<meta property="og:title" content="A &amp; B">"""
        assertEquals("A & B", HtmlParser.parse(html, "https://x/").metadata.title)
    }

    @Test
    fun decodesQueryAmpersands() {
        val extracted = HtmlParser.findHls(
            """{"url":"https://cdn.example/a.m3u8?x=1&amp;y=2"}""",
            "https://site.example/",
        )
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("x=1&y=2"))
    }
}
