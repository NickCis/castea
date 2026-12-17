package ar.wss.castea.resolve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkExtractorTest {
    @Test
    fun extractsUrlFromSharedText() {
        val text = "Mirá este video https://example.com/watch/123?x=1 (enviado desde Chrome)."
        assertEquals("https://example.com/watch/123?x=1", LinkExtractor.extract(text))
    }

    @Test
    fun extractsUrlFromCasteaDeepLink() {
        val url = LinkExtractor.extract(
            "castea://play?url=https%3A%2F%2Fexample.com%2Fwatch%2F123",
        )
        assertEquals("https://example.com/watch/123", url)
    }

    @Test
    fun rejectsTextWithoutUrl() {
        assertNull(LinkExtractor.extract("hola qué tal"))
    }

    @Test
    fun stripsTrailingPunctuation() {
        assertEquals(
            "https://example.com/video.mp4",
            LinkExtractor.extract("https://example.com/video.mp4."),
        )
    }

    @Test
    fun returnsOrigin() {
        assertEquals(
            "https://example.com",
            LinkExtractor.origin("https://example.com/watch/1?x=2"),
        )
    }
}
