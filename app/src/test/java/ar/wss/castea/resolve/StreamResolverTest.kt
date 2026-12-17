package ar.wss.castea.resolve

import kotlinx.coroutines.runBlocking
import ar.wss.castea.model.StreamInfo
import ar.wss.castea.model.StreamMime
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamResolverTest {
    private lateinit var server: MockWebServer
    private lateinit var resolver: StreamResolver

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        resolver = StreamResolver(http = OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun resolvesGenericJsonEndpoint() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "hls":"https://cdn.example/master.m3u8?t=1",
                  "hlsProxy":"https://site.example/api/hls?url=x",
                  "title":"Video JSON",
                  "poster":"https://img.example/p.jpg",
                  "subtitles":[{"language":"es","type":"text/vtt","url":"https://cdn.example/es.vtt"}]
                }
                """.trimIndent(),
            ).setHeader("Content-Type", "application/json"),
        )

        val stream = resolver.resolve(server.url("/stream.json").toString())

        assertEquals("Video JSON", stream.title)
        assertEquals("https://cdn.example/master.m3u8?t=1", stream.hlsUrl)
        assertEquals("https://site.example/api/hls?url=x", stream.hlsProxyUrl)
        assertEquals(server.url("/stream.json").toString(), stream.pageUrl)
        assertEquals(1, stream.subtitles.size)
    }

    @Test
    fun resolvesPageWithPlaylist() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head><meta property="og:title" content="Página"></head>
                <body><script>{"streamUrl":"https:\/\/cdn.example\/page.m3u8?x=1"}</script></body></html>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )

        val stream = resolver.resolve(server.url("/page").toString())

        assertEquals("https://cdn.example/page.m3u8?x=1", stream.hlsUrl)
        assertEquals("Página", stream.title)
    }

    @Test
    fun resolvesGenericPageWithEscapedPlaylist() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head><meta property="og:title" content="Generic"></head>
                <body><script>self.__next_f.push([1,"{\"hls\":\"https:\\/\\/cdn.example\\/live.m3u8?x=1\\u0026y=2\"}"])</script>
                </body></html>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )

        val stream = resolver.resolve(server.url("/episode").toString())

        assertEquals("https://cdn.example/live.m3u8?x=1&y=2", stream.hlsUrl)
        assertEquals("Generic", stream.title)
    }

    @Test
    fun resolvesJsonLdContentUrl() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head><script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@type": "VideoObject",
                  "name": "Episodio LD",
                  "contentUrl": "https://cdn.example/ld.m3u8",
                  "thumbnailUrl": "/ld.jpg"
                }
                </script></head></html>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )

        val stream = resolver.resolve(server.url("/ld-page").toString())

        assertEquals("https://cdn.example/ld.m3u8", stream.hlsUrl)
        assertEquals("Episodio LD", stream.title)
        assertEquals("${server.url("/").toString().trimEnd('/')}/ld.jpg", stream.posterUrl)
    }

    @Test
    fun resolvesOgVideoType() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head>
                <meta property="og:video" content="https://cdn.example/og-live">
                <meta property="og:video:type" content="application/vnd.apple.mpegurl">
                </head></html>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )

        val stream = resolver.resolve(server.url("/og-page").toString())
        assertEquals("https://cdn.example/og-live", stream.hlsUrl)
    }

    @Test
    fun followsEmbedUrl() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <script type="application/ld+json">
                {
                  "@context":"https://schema.org",
                  "@type":"VideoObject",
                  "name":"Embed Parent",
                  "embedUrl":"${server.url("/player")}"
                }
                </script>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head><title>Player</title></head><body>
                <video><source src="https://cdn.example/embed.m3u8" type="application/vnd.apple.mpegurl"></video>
                </body></html>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )

        val stream = resolver.resolve(server.url("/embed-parent").toString())

        assertEquals("https://cdn.example/embed.m3u8", stream.hlsUrl)
        assertEquals("Embed Parent", stream.title)
        assertEquals(server.url("/embed-parent").toString(), stream.pageUrl)
    }

    @Test
    fun resolvesPageWithRawTsLink() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head><title>Video TS</title></head>
                <body><a href="https://cdn.example/video.ts">ver</a></body></html>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )

        val stream = resolver.resolve(server.url("/ts-page").toString())

        assertEquals("https://cdn.example/video.ts", stream.fileUrl)
        assertEquals(StreamMime.TS, stream.playbackMimeType)
    }

    @Test
    fun resolvesExtensionlessMediaByContentType() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBody("not-really-an-mp4")
                .setHeader("Content-Type", "video/mp4"),
        )

        val stream = resolver.resolve(server.url("/download").toString())

        assertEquals(server.url("/download").toString(), stream.mp4Url)
        assertEquals(StreamMime.MP4, stream.playbackMimeType)
    }

    @Test
    fun resolvesDirectPlaylistWithoutNetwork() = runBlocking {
        val stream = resolver.resolve("https://cdn.example/live.m3u8?token=abc")
        assertEquals("https://cdn.example/live.m3u8?token=abc", stream.hlsUrl)
        assertEquals(StreamMime.HLS, stream.playbackMimeType)
    }

    @Test
    fun keepsServerTsWhenHlsIsAlsoPresent() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head>
                <script type="application/ld+json">
                {
                  "@context":"https://schema.org",
                  "@type":"VideoObject",
                  "name":"Con TS",
                  "contentUrl":"https://site.example/api/hls/1/master.m3u8",
                  "encodingFormat":"application/vnd.apple.mpegurl",
                  "duration":"PT1H2M3S"
                }
                </script>
                <link rel="alternate" type="video/mp2t"
                      href="https://site.example/api/ts/1/movie.ts">
                </head></html>
                """.trimIndent(),
            ).setHeader("Content-Type", "text/html"),
        )

        val stream = resolver.resolve(server.url("/watch/1").toString())

        assertEquals("https://site.example/api/hls/1/master.m3u8", stream.hlsUrl)
        assertEquals("https://site.example/api/ts/1/movie.ts", stream.fileUrl)
        assertEquals(StreamMime.TS, stream.fileMimeType)
        assertEquals(StreamMime.HLS, stream.playbackMimeType)
        assertEquals(3723, stream.durationSec)
    }

    @Test
    fun classifiesProxiedPlaylistWithExplicitContentType() {
        val stream = StreamInfo.direct(
            "https://site.example/api/hls?url=https%3A%2F%2Fcdn.example%2Fmaster.m3u8",
            contentType = StreamMime.HLS,
        )

        assertEquals(
            "https://site.example/api/hls?url=https%3A%2F%2Fcdn.example%2Fmaster.m3u8",
            stream.hlsUrl,
        )
        assertEquals(StreamMime.HLS, stream.playbackMimeType)
    }

    @Test
    fun rewritesUnspecifiedMetadataHostToPageOrigin() {
        val resolver = StreamResolver()

        assertEquals(
            "https://site.example/api/hls/123/master.m3u8?x=1",
            resolver.normalizeMediaUrl(
                "https://0.0.0.0:3000/api/hls/123/master.m3u8?x=1",
                "https://site.example/watch/123",
            ),
        )
    }

    @Test
    fun keepsPublicMetadataUrl() {
        val resolver = StreamResolver()

        assertEquals(
            "https://cdn.example/master.m3u8",
            resolver.normalizeMediaUrl(
                "https://cdn.example/master.m3u8",
                "https://site.example/watch/123",
            ),
        )
    }

    @Test
    fun keepsLoopbackMetadataWhenPageIsAlsoLoopback() {
        val resolver = StreamResolver()

        assertEquals(
            "http://127.0.0.1:3000/video.m3u8",
            resolver.normalizeMediaUrl(
                "http://127.0.0.1:3000/video.m3u8",
                "http://127.0.0.1:3000/page",
            ),
        )
    }

    @Test
    fun resolvesDirectMp4WithoutNetwork() = runBlocking {
        val stream = resolver.resolve("https://cdn.example/clip.mp4")
        assertEquals("https://cdn.example/clip.mp4", stream.mp4Url)
        assertEquals(StreamMime.MP4, stream.playbackMimeType)
        assertNull(stream.fileUrl)
    }

    @Test
    fun resolvesDirectTsWithoutNetwork() = runBlocking {
        val stream = resolver.resolve("https://cdn.example/clip.ts")
        assertEquals("https://cdn.example/clip.ts", stream.fileUrl)
        assertEquals(StreamMime.TS, stream.playbackMimeType)
        assertNull(stream.hlsUrl)
    }

    @Test
    fun reportsHttpErrorsWithServerMessage() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(502)
                .setBody("""{"error":"No disponible","hint":"Probá otro enlace"}"""),
        )

        val error = runCatching {
            resolver.resolve(server.url("/page").toString())
        }.exceptionOrNull()

        assertNotNull(error)
        val message = error!!.message.orEmpty()
        assertTrue(message.contains("502"))
        assertTrue(message.contains("No disponible"))
    }
}
