package ar.wss.castea.cast

/**
 * DLNA sink capabilities from ConnectionManager.GetProtocolInfo.
 *
 * SinkProtocolInfo entries look like `http-get:*:video/mp4:...`. That tells us
 * which MIME types the renderer advertises, but not codecs/resolutions. A
 * missing type is a strong hint, not a guarantee.
 */
data class DlnaCapabilities(
    val sinkProtocols: List<String>,
    val supportsHls: Boolean,
    val supportsTs: Boolean,
    val supportsMp4: Boolean,
    val supportsMkv: Boolean,
    val supportsHttps: Boolean,
) {
    val hasInfo: Boolean get() = sinkProtocols.isNotEmpty()

    fun supports(mimeType: String?): Boolean {
        val mime = mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            .orEmpty()
        if (mime.isBlank()) return true
        return when {
            mime.contains("mpegurl") -> supportsHls
            mime.contains("mp2t") || mime.contains("mpeg") -> supportsTs
            mime.contains("mp4") || mime.contains("m4v") -> supportsMp4
            mime.contains("matroska") || mime.contains("mkv") -> supportsMkv
            else -> sinkProtocols.any { it.lowercase().contains(mime) }
        }
    }

    fun supportsUrl(url: String, mimeType: String?): Boolean {
        val schemeOk = !url.startsWith("https://", ignoreCase = true) || supportsHttps
        return schemeOk && supports(mimeType)
    }

    companion object {
        fun from(sinkProtocols: List<String>): DlnaCapabilities {
            var hls = false
            var ts = false
            var mp4 = false
            var mkv = false
            var https = false
            for (entry in sinkProtocols) {
                val parts = entry.split(':')
                val protocol = parts.getOrNull(0)?.lowercase().orEmpty()
                val content = parts.getOrNull(2)?.lowercase().orEmpty()
                val extra = parts.drop(3).joinToString(":").lowercase()
                if (protocol.contains("https")) https = true
                if (content.contains("mpegurl") || extra.contains("mpegurl") ||
                    extra.contains("hls")
                ) {
                    hls = true
                }
                if (content.contains("mp2t") || content.contains("mpeg-tts") ||
                    content.contains("mpeg_ts") || content.contains("video/mpeg")
                ) {
                    ts = true
                }
                if (content.contains("mp4") || content.contains("m4v") ||
                    extra.contains("mp4")
                ) {
                    mp4 = true
                }
                if (content.contains("matroska") || content.contains("mkv")) mkv = true
            }
            return DlnaCapabilities(
                sinkProtocols = sinkProtocols,
                supportsHls = hls,
                supportsTs = ts,
                supportsMp4 = mp4,
                supportsMkv = mkv,
                supportsHttps = https,
            )
        }
    }
}
