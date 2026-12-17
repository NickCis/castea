package ar.wss.castea.resolve

import java.net.URI
import java.net.URLDecoder

/**
 * Kinds of media URLs the in-app browser can offer to cast. The detector is
 * intentionally extension based: `shouldInterceptRequest` exposes the URL, not
 * the response, and proxying every request just to inspect its Content-Type
 * would be invasive. Pages that expose a player URL without an extension are
 * still resolved by [StreamResolver] when the user shares/pastes the page.
 */
enum class MediaKind {
    HLS,
    DASH,
    FILE,
    TS,
}

object MediaRequestDetector {
    fun detect(url: String): MediaKind? {
        val clean = url.trim()
        if (!isHttpUrl(clean)) return null

        directKind(clean)?.let { return it }

        // HLS proxies often hide the real URL in a query parameter, for example
        // `/api/hls?url=https%3A%2F%2Fcdn.example%2Fmaster.m3u8`. Only unwrap
        // manifests: unwrapping segments would detect every .ts chunk.
        val proxied = proxiedManifest(clean) ?: return null
        return directKind(proxied)
    }

    private fun directKind(clean: String): MediaKind? {
        if (!isHttpUrl(clean)) return null
        val path = clean.substringBefore('#').substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") -> MediaKind.HLS
            path.endsWith(".mpd") -> MediaKind.DASH
            path.endsWith(".mp4") ||
                path.endsWith(".m4v") ||
                path.endsWith(".webm") ||
                path.endsWith(".mkv") ||
                path.endsWith(".mov") -> MediaKind.FILE
            path.endsWith(".ts") ||
                path.endsWith(".mts") ||
                path.endsWith(".m2ts") -> MediaKind.TS
            else -> null
        }
    }

    private fun isHttpUrl(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)

    private fun proxiedManifest(url: String): String? {
        val query = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
        val params = query.split('&').mapNotNull { pair ->
            val key = pair.substringBefore('=', "").trim()
            val value = pair.substringAfter('=', "")
            if (key.isBlank() || value.isBlank()) null
            else key to runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }.toMap()

        for (key in listOf("url", "u", "src", "stream")) {
            val inner = params[key] ?: continue
            val kind = directKind(inner)
            if (kind == MediaKind.HLS || kind == MediaKind.DASH) return inner
        }
        return null
    }

    fun isManifest(kind: MediaKind): Boolean = kind == MediaKind.HLS || kind == MediaKind.DASH

    /**
     * HLS players also request subtitle playlists (`.m3u8` with WebVTT). They
     * are not castable as video, so skip the obvious ones.
     */
    fun isLikelySubtitle(url: String): Boolean {
        val lower = url.lowercase()
        return listOf(
            "subtitle",
            "subtitles",
            "caption",
            "captions",
            "webvtt",
            "/subs/",
            "subs.m3u8",
        ).any(lower::contains)
    }
}
