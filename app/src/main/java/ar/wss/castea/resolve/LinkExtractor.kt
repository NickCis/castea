package ar.wss.castea.resolve

import java.net.URI
import java.net.URLDecoder

object LinkExtractor {
    private val httpRegex = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /**
     * Pulls a link out of shared text such as:
     * "Mirá este video https://... (enviado desde Chrome)".
     */
    fun extract(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        if (text.startsWith("castea://", ignoreCase = true)) {
            val query = text.substringAfter('?', "")
            val params = query.split('&')
                .mapNotNull { pair ->
                    val key = pair.substringBefore('=', "").trim()
                    val value = pair.substringAfter('=', "")
                    if (key.isBlank()) null else key to urlDecode(value)
                }
                .toMap()
            val inner = params["url"] ?: params["u"]
            if (!inner.isNullOrBlank()) return extract(inner)
            return null
        }

        val candidate = httpRegex.find(text)?.value
            ?: text.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?: text.takeIf { it.startsWith("www.", true) }?.let { "https://$it" }
            ?: return null

        val cleaned = candidate.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')
        return cleaned.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        }
    }

    fun isHttpUrl(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)

    fun origin(url: String): String? = runCatching {
        val uri = URI(url)
        if (uri.scheme.isNullOrBlank() || uri.rawAuthority.isNullOrBlank()) null
        else "${uri.scheme}://${uri.rawAuthority}"
    }.getOrNull()

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
