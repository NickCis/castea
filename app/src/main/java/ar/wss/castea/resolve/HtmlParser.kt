package ar.wss.castea.resolve

import java.net.URI
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Best-effort extraction of media and metadata from an HTML page.
 *
 * Discovery priority:
 *  1. Schema.org VideoObject JSON-LD (`contentUrl`, `embedUrl`).
 *  2. Open Graph video (`og:video`, `og:video:type`).
 *  3. `<link rel="alternate" type="application/vnd.apple.mpegurl">` and friends.
 *  4. HTML5 `<video>` / `<source>`.
 *  5. Next.js/RSC escaped payloads and generic `.m3u8`/`.mpd`/`.mp4` regexes.
 *
 * There is no official HTML meta-tag for HLS discovery. Schema.org VideoObject
 * with `contentUrl` is the closest standard; Open Graph video and
 * `<link rel=alternate>` are widely used complements.
 */
object HtmlParser {
    private val metaTag = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val linkTag = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val mediaTag = Regex("""<(?:source|video)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*("([^"]*)"|'([^']*)')""")
    private val ldJsonScript = Regex(
        """<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val absoluteM3u8 = Regex("""https?://[^"'\\\s<>]+?\.m3u8(?:\?[^"'\\\s<>]*)?""", RegexOption.IGNORE_CASE)
    private val relativeM3u8 = Regex("""["'](/[^"']+?\.m3u8(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
    private val absoluteMpd = Regex("""https?://[^"'\\\s<>]+?\.mpd(?:\?[^"'\\\s<>]*)?""", RegexOption.IGNORE_CASE)
    private val absoluteMp4 = Regex("""https?://[^"'\\\s<>]+?\.mp4(?:\?[^"'\\\s<>]*)?""", RegexOption.IGNORE_CASE)
    private val absoluteFile = Regex(
        """https?://[^"\'\\\s<>]+?\.(?:ts|mts|m2ts|webm|mkv|mov|m4v)(?:\?[^"\'\\\s<>]*)?""",
        RegexOption.IGNORE_CASE,
    )

    data class PageMetadata(
        val title: String? = null,
        val description: String? = null,
        val image: String? = null,
        val durationSec: Int? = null,
    )

    data class PageMedia(
        val hlsUrl: String? = null,
        val dashUrl: String? = null,
        val mp4Url: String? = null,
        val fileUrl: String? = null,
        val fileMimeType: String? = null,
        /** Structured URL that is not yet known to be direct media (API/JSON/page). */
        val contentUrl: String? = null,
        val contentMime: String? = null,
        /** Player/embed page to inspect if no media was found. */
        val embedUrl: String? = null,
        val metadata: PageMetadata = PageMetadata(),
    )

    fun parse(html: String, baseUrl: String): PageMedia {
        val plain = unescape(html)
        val structured = findStructuredVideo(plain, baseUrl)
        val metadata = PageMetadata(
            title = (
                metaContent(plain, "og:title")
                    ?: metaContent(plain, "twitter:title")
                    ?: structured?.title
                    ?: titleTag(plain)
                )?.let(::decodeEntities),
            description = (
                metaContent(plain, "og:description")
                    ?: metaContent(plain, "description")
                    ?: structured?.description
                )?.let(::decodeEntities),
            image = (
                metaContent(plain, "og:image")
                    ?: structured?.thumbnailUrl
                )?.let { resolve(baseUrl, it) },
            durationSec = parseDurationSeconds(
                structured?.duration
                    ?: metaContent(plain, "og:video:duration")
                    ?: metaContent(plain, "video:duration"),
            ),
        )

        val candidate = Candidate()
        structured?.let { video ->
            apply(candidate, video.contentUrl, video.mimeType, baseUrl)
            if (candidate.embedUrl == null && !video.embedUrl.isNullOrBlank()) {
                candidate.embedUrl = resolve(baseUrl, video.embedUrl)
            }
        }

        val ogType = metaContent(plain, "og:video:type")
        val ogVideo = metaContent(plain, "og:video:secure_url")
            ?: metaContent(plain, "og:video:url")
            ?: metaContent(plain, "og:video")
        apply(candidate, ogVideo, ogType, baseUrl)

        for ((url, type) in findLinks(plain)) {
            apply(candidate, url, type, baseUrl)
        }
        for ((url, type) in findMediaTags(plain)) {
            apply(candidate, url, type, baseUrl)
        }

        // Fallbacks for pages that put the URL in Next.js/RSC payloads or JSON.
        if (candidate.hlsUrl == null) {
            val keyed = firstUrlAfterKey(
                plain,
                listOf("hls", "hlsUrl", "hls_url", "streamUrl", "playbackUrl", "src"),
            )
            apply(candidate, keyed, "application/vnd.apple.mpegurl", baseUrl)
        }
        if (candidate.hlsUrl == null) {
            val any = absoluteM3u8.find(plain)?.value
                ?: relativeM3u8.find(plain)?.groupValues?.getOrNull(1)
            apply(candidate, any, "application/vnd.apple.mpegurl", baseUrl)
        }
        if (candidate.dashUrl == null) {
            apply(candidate, absoluteMpd.find(plain)?.value, "application/dash+xml", baseUrl)
        }
        if (candidate.mp4Url == null && candidate.hlsUrl == null) {
            apply(candidate, absoluteMp4.find(plain)?.value, "video/mp4", baseUrl)
        }
        if (candidate.fileUrl == null &&
            candidate.hlsUrl == null &&
            candidate.dashUrl == null &&
            candidate.mp4Url == null
        ) {
            apply(candidate, absoluteFile.find(plain)?.value, null, baseUrl)
        }

        return PageMedia(
            hlsUrl = candidate.hlsUrl,
            dashUrl = candidate.dashUrl,
            mp4Url = candidate.mp4Url,
            fileUrl = candidate.fileUrl,
            fileMimeType = candidate.fileMimeType,
            contentUrl = candidate.contentUrl,
            contentMime = candidate.contentMime,
            embedUrl = candidate.embedUrl,
            metadata = metadata,
        )
    }

    fun findHls(plain: String, baseUrl: String): String? {
        val unescaped = unescape(plain)
        return firstUrlAfterKey(
            unescaped,
            listOf("hls", "hlsUrl", "hls_url", "streamUrl", "playbackUrl", "src"),
        )
            ?: absoluteM3u8.find(unescaped)?.value?.let { resolve(baseUrl, it) }
            ?: relativeM3u8.find(unescaped)?.groupValues?.getOrNull(1)?.let { resolve(baseUrl, it) }
    }

    fun unescape(value: String): String = value
        .replace(Regex("""\\+u0026""", RegexOption.IGNORE_CASE), "&")
        .replace(Regex("""\\+u002F""", RegexOption.IGNORE_CASE), "/")
        .replace(Regex("""\\+/"""), "/")
        .replace(Regex("""\\+""""), "\"")
        .replace("&amp;", "&")
        .replace("&#38;", "&")

    fun decodeEntities(value: String): String = value
        .replace("&quot;", "\"")
        .replace("&#34;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")

    fun resolve(baseUrl: String, value: String): String {
        val clean = value.trim().replace("\\/", "/")
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        if (clean.startsWith("//")) {
            val scheme = runCatching { URI(baseUrl).scheme }.getOrNull() ?: "https"
            return "$scheme:$clean"
        }
        return runCatching { URI(baseUrl).resolve(clean).toString() }.getOrDefault(clean)
    }

    private fun apply(
        candidate: Candidate,
        rawUrl: String?,
        rawMime: String?,
        baseUrl: String,
    ) {
        val value = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (value.startsWith("blob:", true) || value.startsWith("data:", true)) return
        val url = resolve(baseUrl, value)
        val mime = rawMime?.trim()?.takeIf { it.isNotEmpty() }
        val mimeLower = mime.orEmpty().lowercase()
        val path = url.substringBefore('#').substringBefore('?').lowercase()

        val isTs = mimeLower.contains("mp2t") ||
            mimeLower.contains("mpeg-ts") ||
            path.endsWith(".ts") ||
            path.endsWith(".mts") ||
            path.endsWith(".m2ts")

        when {
            mimeLower.contains("mpegurl") || path.endsWith(".m3u8") -> {
                if (candidate.hlsUrl == null) candidate.hlsUrl = url
            }
            mimeLower.contains("dash") || path.endsWith(".mpd") -> {
                if (candidate.dashUrl == null) candidate.dashUrl = url
            }
            mimeLower.startsWith("video/mp4") || path.endsWith(".mp4") || path.endsWith(".m4v") -> {
                if (candidate.mp4Url == null) candidate.mp4Url = url
            }
            isTs -> {
                if (candidate.fileUrl == null) {
                    candidate.fileUrl = url
                    candidate.fileMimeType = "video/mp2t"
                }
            }
            mimeLower.contains("html") -> {
                if (candidate.embedUrl == null) candidate.embedUrl = url
            }
            path.endsWith(".webm") || mimeLower.contains("webm") -> {
                if (candidate.fileUrl == null) {
                    candidate.fileUrl = url
                    candidate.fileMimeType = "video/webm"
                }
            }
            path.endsWith(".mkv") || mimeLower.contains("matroska") -> {
                if (candidate.fileUrl == null) {
                    candidate.fileUrl = url
                    candidate.fileMimeType = "video/x-matroska"
                }
            }
            path.endsWith(".mov") || mimeLower.contains("quicktime") -> {
                if (candidate.fileUrl == null) {
                    candidate.fileUrl = url
                    candidate.fileMimeType = "video/quicktime"
                }
            }
            mimeLower.startsWith("video/") || mimeLower.startsWith("audio/") -> {
                if (candidate.fileUrl == null) {
                    candidate.fileUrl = url
                    candidate.fileMimeType = mime?.substringBefore(';')?.trim()
                }
            }
            mimeLower.startsWith("application/") -> {
                if (candidate.contentUrl == null) {
                    candidate.contentUrl = url
                    candidate.contentMime = mime
                }
            }
            else -> {
                // Unknown type: keep it for the resolver to fetch and inspect.
                if (candidate.contentUrl == null) {
                    candidate.contentUrl = url
                    candidate.contentMime = mime
                }
            }
        }
    }

    private fun findStructuredVideo(html: String, baseUrl: String): StructuredVideo? {
        var fallback: StructuredVideo? = null
        for (match in ldJsonScript.findAll(html)) {
            val raw = decodeEntities(match.groupValues[1].trim())
            if (raw.isBlank()) continue
            val root: Any = runCatching { JSONObject(raw) }.getOrNull()
                ?: runCatching { JSONArray(raw) }.getOrNull()
                ?: continue
            val videos = mutableListOf<StructuredVideo>()
            walkJson(root, videos, 0)
            val withContent = videos.firstOrNull { !it.contentUrl.isNullOrBlank() }
            if (withContent != null) return withContent
            if (fallback == null) {
                fallback = videos.firstOrNull { !it.embedUrl.isNullOrBlank() }
                    ?: videos.firstOrNull()
            }
        }
        return fallback
    }

    private fun walkJson(value: Any?, out: MutableList<StructuredVideo>, depth: Int) {
        if (depth > 10) return
        when (value) {
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    walkJson(value.opt(index), out, depth + 1)
                }
            }
            is JSONObject -> {
                if (isVideoType(value)) {
                    val video = StructuredVideo(
                        contentUrl = urlValue(value.opt("contentUrl")),
                        embedUrl = urlValue(value.opt("embedUrl")),
                        mimeType = stringValue(value.opt("encodingFormat")),
                        title = stringValue(value.opt("name")),
                        description = stringValue(value.opt("description")),
                        thumbnailUrl = urlValue(value.opt("thumbnailUrl")),
                        duration = stringValue(value.opt("duration")),
                    )
                    if (video.contentUrl != null || video.embedUrl != null) {
                        out.add(video)
                    }
                }
                val keys = value.keys()
                while (keys.hasNext()) {
                    val child = value.opt(keys.next())
                    if (child is JSONObject || child is JSONArray) {
                        walkJson(child, out, depth + 1)
                    }
                }
            }
        }
    }

    private fun isVideoType(obj: JSONObject): Boolean {
        val raw = obj.opt("@type") ?: return false
        val types = when (raw) {
            is String -> listOf(raw)
            is JSONArray -> (0 until raw.length()).mapNotNull { raw.optString(it) }
            else -> emptyList()
        }
        return types.any { type ->
            val lower = type.lowercase()
            lower.contains("videoobject") ||
                lower == "movie" ||
                lower == "episode" ||
                lower == "tvepisode" ||
                lower == "clip" ||
                lower == "mediaobject"
        }
    }

    private fun urlValue(value: Any?): String? = when (value) {
        is String -> value.takeIf { it.isNotBlank() }
        is JSONObject -> {
            val url = value.optString("url").takeIf { it.isNotBlank() }
                ?: value.optString("@id").takeIf { it.isNotBlank() }
            url
        }
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { urlValue(value.opt(it)) }
        else -> null
    }

    private fun stringValue(value: Any?): String? = when (value) {
        is String -> value.takeIf { it.isNotBlank() }
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { stringValue(value.opt(it)) }
        else -> null
    }

    private fun parseDurationSeconds(value: String?): Int? {
        val raw = value?.trim()?.takeIf { it.isNotBlank() } ?: return null
        raw.toIntOrNull()?.let { return it.takeIf { seconds -> seconds > 0 } }

        val match = Regex(
            """P(?:(\d+)D)?T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?""",
        ).find(raw) ?: return null
        val days = match.groupValues[1].toIntOrNull() ?: 0
        val hours = match.groupValues[2].toIntOrNull() ?: 0
        val minutes = match.groupValues[3].toIntOrNull() ?: 0
        val seconds = match.groupValues[4].toDoubleOrNull() ?: 0.0
        val total = days * 86_400 + hours * 3_600 + minutes * 60 + seconds
        return total.roundToInt().takeIf { it > 0 }
    }

    private fun findLinks(html: String): List<Pair<String?, String?>> = buildList {
        for (tag in linkTag.findAll(html)) {
            val attrs = attributes(tag.value)
            val rel = attrs["rel"] ?: continue
            val rels = rel.lowercase().split(Regex("\\s+"))
            if ("alternate" !in rels && "video_src" !in rels) continue
            val href = attrs["href"] ?: continue
            add(href to attrs["type"])
        }
    }

    private fun findMediaTags(html: String): List<Pair<String?, String?>> = buildList {
        for (tag in mediaTag.findAll(html)) {
            val attrs = attributes(tag.value)
            val src = attrs["src"] ?: continue
            add(src to attrs["type"])
        }
    }

    private fun attributes(tag: String): Map<String, String> =
        attribute.findAll(tag).associate { match ->
            val key = match.groupValues[1].lowercase()
            val value = match.groupValues[3].ifBlank { match.groupValues[4] }
            key to value
        }

    private fun firstUrlAfterKey(html: String, keys: List<String>): String? {
        for (key in keys) {
            val regex = Regex(""""$key"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
            val value = regex.find(html)?.groupValues?.getOrNull(1)
                ?.replace("\\/", "/")
                ?.takeIf { it.contains(".m3u8", ignoreCase = true) }
            if (value != null) return resolve("", value)
        }
        return null
    }

    private fun metaContent(html: String, name: String): String? {
        for (tag in metaTag.findAll(html)) {
            val attrs = attributes(tag.value)
            val key = attrs["property"] ?: attrs["name"] ?: attrs["itemprop"]
            if (key.equals(name, ignoreCase = true)) {
                return attrs["content"]?.takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun titleTag(html: String): String? =
        Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)
            ?.groupValues?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    private data class Candidate(
        var hlsUrl: String? = null,
        var dashUrl: String? = null,
        var mp4Url: String? = null,
        var fileUrl: String? = null,
        var fileMimeType: String? = null,
        var contentUrl: String? = null,
        var contentMime: String? = null,
        var embedUrl: String? = null,
    )

    private data class StructuredVideo(
        val contentUrl: String?,
        val embedUrl: String?,
        val mimeType: String?,
        val title: String?,
        val description: String?,
        val thumbnailUrl: String?,
        val duration: String? = null,
    )
}
