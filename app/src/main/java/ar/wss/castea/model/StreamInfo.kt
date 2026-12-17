package ar.wss.castea.model

import java.net.URI

object StreamMime {
    /**
     * Media3's HLS MIME type (`MimeTypes.APPLICATION_M3U8`). It must be the
     * legacy spelling: Media3 1.5.x does not recognize
     * `application/vnd.apple.mpegurl` and falls back to a progressive source.
     */
    const val HLS = "application/x-mpegURL"
    const val DASH = "application/dash+xml"
    const val MP4 = "video/mp4"
    const val TS = "video/mp2t"

    /** Google Cast's default receiver expects the legacy HLS MIME type. */
    const val CAST_HLS = "application/x-mpegurl"
}

data class SubtitleTrack(
    val language: String,
    val mimeType: String,
    val url: String,
    val label: String? = null,
)

/**
 * A playable video resolved from a link. It can be HLS, DASH, MP4 or another
 * direct file supported by Media3 (TS, WebM, MKV, ...). [pageUrl] is the page
 * the user shared, when the media was discovered from HTML.
 */
data class StreamInfo(
    val title: String,
    val description: String? = null,
    /** Duration in seconds, when the source metadata provides it. */
    val durationSec: Int? = null,
    val posterUrl: String? = null,
    val hlsUrl: String? = null,
    val dashUrl: String? = null,
    val mp4Url: String? = null,
    /** Direct progressive file (TS, WebM, MKV, MOV, ...). */
    val fileUrl: String? = null,
    val fileMimeType: String? = null,
    val hlsProxyUrl: String? = null,
    val subtitles: List<SubtitleTrack> = emptyList(),
    val sourceInput: String,
    val pageUrl: String? = null,
    val tvUrl: String? = null,
) {
    val playbackUrl: String
        get() = hlsUrl ?: dashUrl ?: mp4Url ?: fileUrl
            ?: throw IllegalStateException("El video no tiene una URL reproducible")

    val playbackMimeType: String
        get() = when {
            hlsUrl != null -> StreamMime.HLS
            dashUrl != null -> StreamMime.DASH
            mp4Url != null -> StreamMime.MP4
            fileUrl != null -> fileMimeType ?: StreamMime.MP4
            else -> StreamMime.MP4
        }

    /**
     * Chromecast gets the HLS proxy when available: some CDNs do not serve CORS
     * headers on segments, and the default receiver is happier with a proxy that
     * adds them.
     */
    val castUrl: String
        get() = when {
            hlsProxyUrl != null && hlsUrl != null -> hlsProxyUrl
            hlsUrl != null -> hlsUrl
            dashUrl != null -> dashUrl
            mp4Url != null -> mp4Url
            else -> playbackUrl
        }

    val castMimeType: String
        get() = when {
            hlsProxyUrl != null && hlsUrl != null -> StreamMime.CAST_HLS
            hlsUrl != null -> StreamMime.CAST_HLS
            dashUrl != null -> StreamMime.DASH
            mp4Url != null -> StreamMime.MP4
            fileUrl != null -> fileMimeType ?: StreamMime.MP4
            else -> StreamMime.MP4
        }

    val directHlsUrl: String?
        get() = hlsUrl

    val progressKey: String
        get() = playbackUrl.substringBefore('?').hashCode().toString()

    val shareUrl: String
        get() = pageUrl
            ?: sourceInput.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: playbackUrl

    companion object {
        fun direct(url: String, title: String = "", contentType: String? = null): StreamInfo {
            val clean = url.trim()
            val path = clean.substringBefore('#').substringBefore('?').lowercase()
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

            val isHls = mime.contains("mpegurl") || path.endsWith(".m3u8")
            val isDash = mime.contains("dash+xml") || path.endsWith(".mpd")
            val isMp4 = !isHls && !isDash && (
                mime.startsWith("video/mp4") ||
                    path.endsWith(".mp4") ||
                    path.endsWith(".m4v")
                )
            val isTs = mime.contains("mp2t") ||
                mime.contains("mpeg-ts") ||
                path.endsWith(".ts") ||
                path.endsWith(".mts") ||
                path.endsWith(".m2ts")

            val fileMime = when {
                isTs -> StreamMime.TS
                mime.startsWith("video/") || mime.startsWith("audio/") -> mime
                path.endsWith(".webm") -> "video/webm"
                path.endsWith(".mkv") -> "video/x-matroska"
                path.endsWith(".mov") -> "video/quicktime"
                mime.isNotBlank() -> mime
                else -> "application/octet-stream"
            }

            return StreamInfo(
                title = title.ifBlank { titleFromUrl(clean) },
                hlsUrl = clean.takeIf { isHls },
                dashUrl = clean.takeIf { isDash },
                mp4Url = clean.takeIf { isMp4 },
                fileUrl = clean.takeIf { !isHls && !isDash && !isMp4 },
                fileMimeType = fileMime.takeIf { !isHls && !isDash && !isMp4 },
                sourceInput = clean,
            )
        }

        fun titleFromUrl(url: String): String {
            val path = runCatching { URI(url).path }.getOrNull().orEmpty()
            val last = path.substringAfterLast('/').substringBeforeLast('.')
            return last.ifBlank { "Video" }
                .replace('-', ' ')
                .replace('_', ' ')
                .trim()
                .replaceFirstChar { it.uppercase() }
        }
    }
}

data class RecentLink(
    val url: String,
    val title: String,
    val openedAt: Long = System.currentTimeMillis(),
)
