package ar.wss.castea.cast

import ar.wss.castea.model.StreamInfo
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LocalHlsProxyTest {
    private lateinit var upstream: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var proxy: LocalHlsProxy

    @Before
    fun setUp() {
        upstream = MockWebServer()
        upstream.start()
        client = OkHttpClient()
        proxy = LocalHlsProxy(client, hostProvider = { "127.0.0.1" })
    }

    @After
    fun tearDown() {
        proxy.stop()
        upstream.shutdown()
    }

    @Test
    fun proxiesAndRewritesMasterVariantAndSegment() = runBlocking {
        val segment = byteArrayOf(0, 1, 2, 3, 4, 5)
        upstream.enqueue(
            MockResponse().setBody(
                """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=246440,RESOLUTION=320x184
                v/index.m3u8
                """.trimIndent(),
            ).setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        upstream.enqueue(
            MockResponse().setBody(
                """
                #EXTM3U
                #EXT-X-VERSION:3
                #EXTINF:10.000,
                seg0.ts
                #EXT-X-ENDLIST
                """.trimIndent(),
            ).setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        upstream.enqueue(
            MockResponse()
                .setBody(Buffer().write(segment))
                .setHeader("Content-Type", "video/mp2t"),
        )

        val stream = StreamInfo(
            title = "Prueba",
            hlsUrl = upstream.url("/master.m3u8").toString(),
            sourceInput = upstream.url("/master.m3u8").toString(),
        )

        val session = proxy.start(stream)
        val master = fetch(session.masterUrl)
        assertTrue(master.startsWith("#EXTM3U"))
        assertTrue(master.contains(session.baseUrl))
        assertTrue(!master.contains("v/index.m3u8"))

        val variantUrl = master.lineSequence().first { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(variantUrl.startsWith(session.baseUrl))

        val variant = fetch(variantUrl)
        assertTrue(variant.contains(session.baseUrl))
        assertTrue(!variant.contains("seg0.ts"))

        val segmentUrl = variant.lineSequence().first { it.isNotBlank() && !it.startsWith("#") }
        val bytes = fetchBytes(segmentUrl)
        assertArrayEquals(segment, bytes)

        assertEquals("/master.m3u8", upstream.takeRequest().path)
        assertEquals("/v/index.m3u8", upstream.takeRequest().path)
        assertEquals("/v/seg0.ts", upstream.takeRequest().path)
    }

    @Test
    fun streamsTsAndAlsoExposesHls() = runBlocking {
        val segment1 = byteArrayOf(0x47, 0x40, 0x00, 0x10, 1, 2, 3, 4)
        val segment2 = byteArrayOf(0x47, 0x40, 0x00, 0x10, 5, 6, 7, 8)
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=246440,RESOLUTION=320x184
            v/index.m3u8
        """.trimIndent() + "\n"
        val variant = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:10.000,
            seg0.ts
            #EXTINF:10.000,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        // startTs: master + variant
        upstream.enqueue(
            MockResponse().setBody(master)
                .setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        upstream.enqueue(
            MockResponse().setBody(variant)
                .setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        // TS stream: two segments
        upstream.enqueue(
            MockResponse().setBody(Buffer().write(segment1))
                .setHeader("Content-Type", "video/mp2t"),
        )
        upstream.enqueue(
            MockResponse().setBody(Buffer().write(segment2))
                .setHeader("Content-Type", "video/mp2t"),
        )
        // HLS URL fetch after the TS stream: master again
        upstream.enqueue(
            MockResponse().setBody(master)
                .setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )

        val stream = StreamInfo(
            title = "TS",
            hlsUrl = upstream.url("/master.m3u8").toString(),
            sourceInput = upstream.url("/master.m3u8").toString(),
        )

        val session = proxy.startTs(stream)
        assertEquals(2, session.segmentCount)
        assertTrue(session.tsUrl.endsWith("/movie.ts"))
        assertTrue(session.hlsUrl.endsWith("/m.m3u8"))

        client.newCall(
            Request.Builder().url(session.tsUrl).head().build(),
        ).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals("video/mpeg", response.header("Content-Type"))
        }

        val ts = fetchBytes(session.tsUrl)
        assertArrayEquals(segment1 + segment2, ts)

        val hls = fetch(session.hlsUrl)
        assertTrue(hls.contains(session.baseUrl))
        assertTrue(!hls.contains("v/index.m3u8"))
    }

    @Test
    fun startsTsAtRequestedSegmentOffset() = runBlocking {
        val segment1 = byteArrayOf(0x47, 1, 2, 3)
        val segment2 = byteArrayOf(0x47, 5, 6, 7)
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=246440
            v/index.m3u8
        """.trimIndent() + "\n"
        val variant = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:10.000,
            seg0.ts
            #EXTINF:10.000,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        upstream.enqueue(
            MockResponse().setBody(master)
                .setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        upstream.enqueue(
            MockResponse().setBody(variant)
                .setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        upstream.enqueue(
            MockResponse().setBody(Buffer().write(segment2))
                .setHeader("Content-Type", "video/mp2t"),
        )

        val stream = StreamInfo(
            title = "Offset",
            hlsUrl = upstream.url("/master.m3u8").toString(),
            sourceInput = upstream.url("/master.m3u8").toString(),
        )

        val session = proxy.startTs(stream, startSeconds = 10)
        assertEquals(1, session.segmentCount)
        assertEquals("/master.m3u8", upstream.takeRequest().path)
        assertEquals("/v/index.m3u8", upstream.takeRequest().path)
        assertArrayEquals(segment2, fetchBytes(session.tsUrl))
        assertEquals("/v/seg1.ts", upstream.takeRequest().path)
    }

    @Test
    fun proxiesDirectFileAndForwardsRange() = runBlocking {
        val body = byteArrayOf(1, 2, 3, 4, 5, 6)
        upstream.enqueue(
            MockResponse()
                .setBody(Buffer().write(body))
                .setHeader("Content-Type", "application/octet-stream")
                .setHeader("Content-Length", body.size)
                .setHeader("Accept-Ranges", "bytes"),
        )

        val session = proxy.startFile(
            upstream.url("/video.mp4").toString(),
            "video/mp4",
        )

        client.newCall(
            Request.Builder().url(session.masterUrl).build(),
        ).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals("video/mp4", response.header("Content-Type"))
            assertArrayEquals(body, response.body?.bytes())
        }
        assertEquals("/video.mp4", upstream.takeRequest().path)

        upstream.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setBody(Buffer().write(byteArrayOf(3, 4)))
                .setHeader("Content-Type", "video/mp4")
                .setHeader("Content-Length", 2)
                .setHeader("Content-Range", "bytes 2-3/6")
                .setHeader("Accept-Ranges", "bytes"),
        )

        client.newCall(
            Request.Builder()
                .url(session.masterUrl)
                .header("Range", "bytes=2-3")
                .build(),
        ).execute().use { response ->
            assertEquals(206, response.code)
            assertEquals("bytes 2-3/6", response.header("Content-Range"))
            assertArrayEquals(byteArrayOf(3, 4), response.body?.bytes())
        }
        assertEquals("bytes=2-3", upstream.takeRequest().getHeader("Range"))
    }

    @Test
    fun rejectsSeparateAudio() = runBlocking {
        upstream.enqueue(
            MockResponse().setBody(
                """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=246440,AUDIO="aud"
                v/index.m3u8
                """.trimIndent(),
            ).setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )

        val stream = StreamInfo(
            title = "Audio separado",
            hlsUrl = upstream.url("/master.m3u8").toString(),
            sourceInput = upstream.url("/master.m3u8").toString(),
        )

        val error = runCatching { proxy.startTs(stream) }.exceptionOrNull()
        assertTrue(error is LocalProxyException)
        assertTrue(error!!.message.orEmpty().contains("audio separado"))
    }

    @Test
    fun rejectsEncryptedHls() = runBlocking {
        upstream.enqueue(
            MockResponse().setBody(
                """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=246440
                v/index.m3u8
                """.trimIndent(),
            ).setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        upstream.enqueue(
            MockResponse().setBody(
                """
                #EXTM3U
                #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
                #EXTINF:10.000,
                seg0.ts
                #EXT-X-ENDLIST
                """.trimIndent(),
            ).setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )

        val stream = StreamInfo(
            title = "Cifrado",
            hlsUrl = upstream.url("/master.m3u8").toString(),
            sourceInput = upstream.url("/master.m3u8").toString(),
        )

        val error = runCatching { proxy.startTs(stream) }.exceptionOrNull()
        assertTrue(error is LocalProxyException)
        assertTrue(error!!.message.orEmpty().contains("cifrado"))
    }

    @Test
    fun rejectsFmp4() = runBlocking {
        upstream.enqueue(
            MockResponse().setBody(
                """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=246440
                v/index.m3u8
                """.trimIndent(),
            ).setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )
        upstream.enqueue(
            MockResponse().setBody(
                """
                #EXTM3U
                #EXTINF:10.000,
                seg0.m4s
                #EXT-X-ENDLIST
                """.trimIndent(),
            ).setHeader("Content-Type", "application/vnd.apple.mpegurl"),
        )

        val stream = StreamInfo(
            title = "fMP4",
            hlsUrl = upstream.url("/master.m3u8").toString(),
            sourceInput = upstream.url("/master.m3u8").toString(),
        )

        val error = runCatching { proxy.startTs(stream) }.exceptionOrNull()
        assertTrue(error is LocalProxyException)
        assertTrue(error!!.message.orEmpty().contains("fMP4"))
    }

    private fun fetch(url: String): String = client.newCall(
        Request.Builder().url(url).build(),
    ).execute().use { response ->
        assertEquals(200, response.code)
        response.body?.string().orEmpty()
    }

    private fun fetchBytes(url: String): ByteArray = client.newCall(
        Request.Builder().url(url).build(),
    ).execute().use { response ->
        assertEquals(200, response.code)
        response.body?.bytes() ?: ByteArray(0)
    }
}
