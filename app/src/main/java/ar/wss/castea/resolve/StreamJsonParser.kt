package ar.wss.castea.resolve

import ar.wss.castea.AppText
import ar.wss.castea.R

import ar.wss.castea.model.SubtitleTrack
import org.json.JSONArray
import org.json.JSONObject

object StreamJsonParser {
    data class Parsed(
        val hlsUrl: String?,
        val dashUrl: String?,
        val mp4Url: String?,
        val hlsProxyUrl: String?,
        val title: String?,
        val description: String?,
        val posterUrl: String?,
        val subtitles: List<SubtitleTrack>,
    ) {
        val hasMedia: Boolean get() = hlsUrl != null || dashUrl != null || mp4Url != null
    }

    fun isJson(body: String): Boolean {
        val first = body.trimStart().firstOrNull() ?: return false
        return first == '{' || first == '['
    }

    fun parse(body: String, baseUrl: String): Parsed {
        val root = runCatching { JSONObject(body) }.getOrElse {
            val array = runCatching { JSONArray(body) }.getOrNull()
                ?: throw StreamResolveException(AppText.get(R.string.resolve_not_json, "La respuesta del servidor no es JSON válido."))
            return parseArray(array, baseUrl)
        }

        val candidates = candidateObjects(root)
        val hls = candidates.firstNotNullOfOrNull { obj ->
            string(obj, "hls", "hlsUrl", "hls_url", "streamUrl", "stream_url", "playbackUrl", "playback_url")
                ?.takeIf { it.contains(".m3u8", ignoreCase = true) }
        } ?: findFirstUrl(root, ".m3u8")
        val dash = candidates.firstNotNullOfOrNull { obj ->
            string(obj, "dash", "dashUrl", "dash_url")
                ?.takeIf { it.contains(".mpd", ignoreCase = true) }
        } ?: findFirstUrl(root, ".mpd")
        val mp4 = candidates.firstNotNullOfOrNull { obj ->
            string(obj, "mp4", "mp4Url", "videoUrl", "file")
                ?.takeIf { it.contains(".mp4", ignoreCase = true) }
        } ?: candidates.firstNotNullOfOrNull { obj ->
            string(obj, "url", "src")
                ?.takeIf { it.contains(".mp4", ignoreCase = true) }
        }

        val proxy = candidates.firstNotNullOfOrNull { obj ->
            string(obj, "hlsProxy", "hls_proxy", "proxyUrl", "proxy_url", "proxy")
        }

        if (hls == null && dash == null && mp4 == null) {
            val error = findStringByKey(root, setOf("error", "message", "detail"), depth = 2)
            val hint = findStringByKey(root, setOf("hint"), depth = 2)
            val message = error?.takeIf { it.isNotBlank() } ?: AppText.get(R.string.resolve_server_no_hls, "El servidor no devolvió un HLS.")
            throw StreamResolveException(
                if (hint.isNullOrBlank() || message.contains(hint)) message else "$message ($hint)",
            )
        }

        val title = findStringByKey(root, setOf("title", "name", "episodeTitle", "videoTitle"), depth = 4)
        val description = findStringByKey(root, setOf("description", "synopsis", "plot", "summary"), depth = 4)
        val poster = listOf("poster", "posterUrl", "image", "thumbnail", "artwork", "artworkUrl")
            .firstNotNullOfOrNull { key ->
                findStringByKey(root, setOf(key), depth = 4)
                    ?.let { resolve(baseUrl, it) }
                    ?.takeIf(::isUsableImage)
            }
        val subtitles = parseSubtitles(root, baseUrl)

        return Parsed(
            hlsUrl = hls?.let { resolve(baseUrl, it) },
            dashUrl = dash?.let { resolve(baseUrl, it) },
            mp4Url = mp4?.let { resolve(baseUrl, it) },
            hlsProxyUrl = proxy?.let { resolve(baseUrl, it) },
            title = title?.trim()?.takeIf { it.isNotBlank() },
            description = description?.trim()?.takeIf { it.isNotBlank() },
            posterUrl = poster?.takeIf { it.isNotBlank() },
            subtitles = subtitles,
        )
    }

    private fun parseArray(array: JSONArray, baseUrl: String): Parsed {
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val parsed = runCatching { parse(item.toString(), baseUrl) }.getOrNull()
            if (parsed?.hasMedia == true) return parsed
        }
        throw StreamResolveException(AppText.get(R.string.resolve_server_no_hls, "El servidor no devolvió un HLS."))
    }

    private fun candidateObjects(root: JSONObject): List<JSONObject> = buildList {
        add(root)
        listOf("data", "result", "video", "playback", "content", "episode", "media")
            .forEach { key -> root.optJSONObject(key)?.let(::add) }
    }

    private fun parseSubtitles(root: JSONObject, baseUrl: String): List<SubtitleTrack> {
        val array = sequenceOf("subtitles", "captions", "tracks", "textTracks")
            .mapNotNull { root.optJSONArray(it) }
            .firstOrNull()
            ?: return emptyList()

        return buildList {
            for (i in 0 until array.length()) {
                when (val entry = array.opt(i)) {
                    is JSONObject -> {
                        val url = string(entry, "url", "src", "file", "uri") ?: continue
                        val mime = string(entry, "type", "mimeType", "mime", "format")
                            ?: mimeFromUrl(url)
                        if (!isSubtitleMime(mime)) continue
                        val language = string(entry, "language", "lang", "srclang", "code") ?: "es"
                        add(
                            SubtitleTrack(
                                language = language,
                                mimeType = normalizeSubtitleMime(mime),
                                url = resolve(baseUrl, url),
                                label = string(entry, "label", "name"),
                            ),
                        )
                    }
                    is String -> {
                        val mime = mimeFromUrl(entry)
                        if (!isSubtitleMime(mime)) continue
                        add(
                            SubtitleTrack(
                                language = languageFromUrl(entry),
                                mimeType = normalizeSubtitleMime(mime),
                                url = resolve(baseUrl, entry),
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * Some streams point `poster` to a trick-play sprite (BIF) or another
     * non-image URL. Ignore those so the UI doesn't reserve space for a broken
     * thumbnail. Extensionless image URLs are left out on purpose.
     */
    private fun isUsableImage(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        if (path.endsWith(".bif") || path.endsWith(".xml") || path.endsWith(".json")) return false
        return listOf(".jpg", ".jpeg", ".png", ".webp", ".avif", ".gif").any {
            path.endsWith(it)
        }
    }

    private fun mimeFromUrl(url: String): String = when {
        url.contains(".vtt", ignoreCase = true) -> "text/vtt"
        url.contains(".ttml", ignoreCase = true) -> "application/ttml+xml"
        url.contains(".srt", ignoreCase = true) -> "application/x-subrip"
        else -> "text/vtt"
    }

    private fun isSubtitleMime(mime: String): Boolean = mime.contains("vtt", true) ||
        mime.contains("ttml", true) ||
        mime.contains("subrip", true)

    private fun normalizeSubtitleMime(mime: String): String = when {
        mime.contains("ttml", true) -> "application/ttml+xml"
        mime.contains("subrip", true) -> "application/x-subrip"
        else -> "text/vtt"
    }

    private fun languageFromUrl(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains("_en", true) || lower.contains("-en.", true) || lower.contains("english") -> "en"
            else -> "es"
        }
    }

    private fun findFirstUrl(root: Any?, suffix: String): String? {
        val values = mutableListOf<String>()
        collectStrings(root, values, depth = 0)
        return values.firstOrNull { it.contains(suffix, ignoreCase = true) }
    }

    private fun collectStrings(value: Any?, out: MutableList<String>, depth: Int) {
        if (depth > 6) return
        when (value) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) {
                    collectStrings(value.opt(keys.next()), out, depth + 1)
                }
            }
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    collectStrings(value.opt(i), out, depth + 1)
                }
            }
            is String -> if (value.isNotBlank() && value != "null") out.add(value)
        }
    }

    private fun findStringByKey(root: Any?, keys: Set<String>, depth: Int): String? {
        if (depth < 0) return null
        when (root) {
            is JSONObject -> {
                for (key in keys) {
                    val value = root.optString(key, "")
                    if (value.isNotBlank() && value != "null") return value
                }
                val names = root.keys()
                while (names.hasNext()) {
                    val child = root.opt(names.next())
                    if (child is JSONObject || child is JSONArray) {
                        findStringByKey(child, keys, depth - 1)?.let { return it }
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until root.length()) {
                    findStringByKey(root.opt(i), keys, depth - 1)?.let { return it }
                }
            }
        }
        return null
    }

    private fun string(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            val value = obj.optString(key, "")
            if (value.isNotBlank() && value != "null") return value
        }
        return null
    }

    private fun resolve(baseUrl: String, value: String): String {
        val clean = value.trim().replace("\\/", "/")
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        if (baseUrl.isBlank()) return clean
        return runCatching { java.net.URI(baseUrl).resolve(clean).toString() }.getOrDefault(clean)
    }
}

class StreamResolveException(
    message: String,
    val hint: String? = null,
) : Exception(message)
