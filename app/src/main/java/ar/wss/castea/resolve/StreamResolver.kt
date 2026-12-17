package ar.wss.castea.resolve

import ar.wss.castea.AppText
import ar.wss.castea.R

import ar.wss.castea.core.HttpClients
import ar.wss.castea.model.StreamInfo
import ar.wss.castea.model.StreamMime
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Resolves a shared link into a playable stream:
 *  - a direct HLS/DASH/MP4 URL
 *  - a page with JSON-LD/Open Graph/link/source metadata
 *  - a generic page containing an embedded `.m3u8`/`.mpd`/`.mp4`/`.ts`
 */
class StreamResolver(
    private val http: OkHttpClient = HttpClients.remote,
    private val userAgent: String = HttpClients.USER_AGENT,
) {
    suspend fun resolve(rawInput: String): StreamInfo =
        withContext(Dispatchers.IO) {
            val input = LinkExtractor.extract(rawInput)
                ?: throw StreamResolveException(
                    AppText.get(
                        R.string.error_empty_link,
                        "No encontré un enlace en el texto compartido.",
                    ),
                )

            if (!LinkExtractor.isHttpUrl(input)) {
                throw StreamResolveException(
                    AppText.get(R.string.resolve_invalid_link, "El enlace no es válido."),
                )
            }

            if (isDirectMedia(input)) {
                return@withContext StreamInfo.direct(input)
            }

            resolvePage(input)
        }

    private fun resolvePage(pageUrl: String, depth: Int = 0): StreamInfo {
        val response = fetch(
            pageUrl,
            accept = "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
        )
        val finalUrl = response.request.url.toString()
        val contentType = response.header("Content-Type").orEmpty()

        if (isMediaContentType(contentType)) {
            val mime = mediaMime(contentType)
            response.close()
            return StreamInfo.direct(finalUrl, contentType = mime)
        }
        if (isDirectMedia(finalUrl)) {
            response.close()
            return StreamInfo.direct(finalUrl)
        }

        val body = readBody(response)
        val page = HtmlParser.parse(body, finalUrl)
        var apiError: String? = null

        // Generic JSON APIs discovered through contentUrl/og:video.
        if (StreamJsonParser.isJson(body)) {
            val parsed = runCatching {
                StreamJsonParser.parse(body, finalUrl)
            }.getOrNull()
            if (parsed != null && parsed.hasMedia) {
                return StreamInfo(
                    title = parsed.title ?: page.metadata.title ?: StreamInfo.titleFromUrl(finalUrl),
                    description = parsed.description ?: page.metadata.description,
                    durationSec = page.metadata.durationSec,
                    posterUrl = parsed.posterUrl ?: page.metadata.image,
                    hlsUrl = normalizeMediaUrl(parsed.hlsUrl, finalUrl),
                    dashUrl = normalizeMediaUrl(parsed.dashUrl, finalUrl),
                    mp4Url = normalizeMediaUrl(parsed.mp4Url, finalUrl),
                    hlsProxyUrl = parsed.hlsProxyUrl,
                    subtitles = parsed.subtitles,
                    sourceInput = pageUrl,
                    pageUrl = finalUrl,
                    tvUrl = finalUrl,
                )
            }
        }

        page.hlsUrl?.let { hls ->
            return streamFromPage(
                page,
                finalUrl,
                pageUrl,
                hls = hls,
                file = page.fileUrl,
                fileMime = page.fileMimeType,
            )
        }
        if (page.dashUrl != null || page.mp4Url != null || page.fileUrl != null) {
            return streamFromPage(
                page,
                finalUrl,
                pageUrl,
                dash = page.dashUrl,
                mp4 = page.mp4Url,
                file = page.fileUrl,
                fileMime = page.fileMimeType,
            )
        }

        // JSON-LD embedUrl / generic contentUrl. One extra level is enough;
        // streams behind a blob: or a JS-only player are not discoverable.
        if (depth < 2) {
            val follow = page.contentUrl ?: page.embedUrl
            if (follow != null && follow != finalUrl) {
                try {
                    val resolved = resolvePage(follow, depth + 1)
                    return resolved.copy(
                        title = page.metadata.title ?: resolved.title,
                        description = page.metadata.description ?: resolved.description,
                        posterUrl = resolved.posterUrl ?: page.metadata.image,
                        sourceInput = pageUrl,
                        pageUrl = finalUrl,
                        tvUrl = resolved.tvUrl ?: finalUrl,
                    )
                } catch (error: Exception) {
                    apiError = error.message
                }
            }
        }

        val suffix = apiError?.let {
            AppText.get(R.string.resolve_last_error, " Último error: $it", it)
        }.orEmpty()
        throw StreamResolveException(
            AppText.get(
                R.string.resolve_no_video,
                "No encontré un video compatible en esa página.$suffix " +
                    "Se buscó JSON-LD VideoObject, og:video, <link rel=alternate>, " +
                    "<source> y URLs .m3u8/.mpd/.mp4/.ts.",
                suffix,
            ),
            hint = AppText.get(
                R.string.resolve_no_video_hint,
                "Si el video usa blob: o un player que solo funciona con JavaScript, " +
                    "la página debe publicar un contentUrl estable en JSON-LD u og:video.",
            ),
        )
    }

    private fun streamFromPage(
        page: HtmlParser.PageMedia,
        finalUrl: String,
        pageUrl: String,
        hls: String? = null,
        dash: String? = null,
        mp4: String? = null,
        file: String? = null,
        fileMime: String? = null,
    ): StreamInfo {
        val title = page.metadata.title?.takeIf { it.isNotBlank() }
            ?: StreamInfo.titleFromUrl(finalUrl)

        return StreamInfo(
            title = title,
            description = page.metadata.description,
            durationSec = page.metadata.durationSec,
            posterUrl = page.metadata.image,
            hlsUrl = normalizeMediaUrl(hls, finalUrl),
            dashUrl = normalizeMediaUrl(dash, finalUrl),
            mp4Url = normalizeMediaUrl(mp4, finalUrl),
            fileUrl = normalizeMediaUrl(file, finalUrl),
            fileMimeType = fileMime,
            sourceInput = pageUrl,
            pageUrl = finalUrl,
            tvUrl = finalUrl,
        )
    }

    /**
     * Some servers build absolute metadata URLs from a proxy host such as
     * `0.0.0.0:3000`. Those URLs work on the server but are unreachable from
     * the phone. When a page hosted on a public origin points at a loopback or
     * unspecified host, keep the path/query and use the page's origin instead.
     */
    internal fun normalizeMediaUrl(url: String?, pageUrl: String): String? {
        if (url.isNullOrBlank()) return url
        val page = runCatching { URI(pageUrl) }.getOrNull() ?: return url
        val media = runCatching { URI(url) }.getOrNull() ?: return url
        val mediaHost = media.host?.lowercase() ?: return url
        if (!isLoopbackOrUnspecified(mediaHost)) return url
        val pageHost = page.host?.lowercase() ?: return url
        if (pageHost.isBlank() || isLoopbackOrUnspecified(pageHost)) return url
        return runCatching {
            URI(
                page.scheme,
                page.rawAuthority,
                media.rawPath,
                media.rawQuery,
                media.rawFragment,
            ).toString()
        }.getOrDefault(url)
    }

    private fun isLoopbackOrUnspecified(host: String): Boolean {
        val normalized = host.removePrefix("[").removeSuffix("]").lowercase()
        return normalized == "0.0.0.0" ||
            normalized == "::" ||
            normalized == "localhost" ||
            normalized == "127.0.0.1" ||
            normalized == "::1"
    }

    private fun fetch(url: String, accept: String): Response {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", accept)
            .header("Accept-Language", "es-AR,es;q=0.9,en;q=0.7")
            .get()
            .build()

        val response = http.newCall(request).execute()
        if (!response.isSuccessful) {
            val body = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
            val parsedError = parseServerError(body)
            response.close()
            throw StreamResolveException(
                buildString {
                    append(
                        AppText.get(
                            R.string.resolve_http_error,
                            "El servidor respondió HTTP ${response.code}.",
                            response.code,
                        ),
                    )
                    if (!parsedError.isNullOrBlank()) append(" $parsedError")
                },
                hint = AppText.get(
                    R.string.resolve_http_hint,
                    "Verificá que el sitio esté online y que el contenido no esté bloqueado por región.",
                ),
            )
        }
        return response
    }

    private fun readBody(response: Response): String {
        response.use {
            val length = it.body?.contentLength() ?: -1L
            if (length > MAX_BODY_BYTES) {
                throw StreamResolveException(
                    AppText.get(
                        R.string.resolve_page_too_large,
                        "La página es demasiado grande para analizarla.",
                    ),
                )
            }
            return it.body?.string().orEmpty()
        }
    }

    private fun parseServerError(body: String): String? {
        if (!StreamJsonParser.isJson(body)) {
            return body.take(180).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotBlank() }
        }
        return runCatching {
            val parsed = StreamJsonParser.parse(body, "")
            parsed.title
        }.getOrNull()
            ?: runCatching {
                val obj = org.json.JSONObject(body)
                obj.optString("error", "").takeIf { it.isNotBlank() }
                    ?: obj.optString("hint", "").takeIf { it.isNotBlank() }
            }.getOrNull()
    }

    private fun isDirectMedia(url: String): Boolean {
        val withoutQuery = url.substringBefore('#').substringBefore('?').lowercase()
        return withoutQuery.endsWith(".m3u8") ||
            withoutQuery.endsWith(".mpd") ||
            withoutQuery.endsWith(".mp4") ||
            withoutQuery.endsWith(".m4v") ||
            withoutQuery.endsWith(".ts") ||
            withoutQuery.endsWith(".mts") ||
            withoutQuery.endsWith(".m2ts") ||
            withoutQuery.endsWith(".webm") ||
            withoutQuery.endsWith(".mkv") ||
            withoutQuery.endsWith(".mov") ||
            url.contains(".m3u8?", ignoreCase = true)
    }

    private fun isMediaContentType(contentType: String): Boolean {
        val lower = contentType.lowercase()
        return lower.contains("mpegurl") ||
            lower.contains("dash+xml") ||
            lower.startsWith("video/") ||
            lower.startsWith("audio/")
    }

    private fun mediaMime(contentType: String): String = when {
        contentType.contains("mpegurl", true) -> StreamMime.HLS
        contentType.contains("dash", true) -> StreamMime.DASH
        else -> contentType.substringBefore(';').trim().ifBlank { StreamMime.MP4 }
    }

    companion object {
        private const val MAX_BODY_BYTES = 8L * 1024 * 1024
    }
}
