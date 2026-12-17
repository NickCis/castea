package ar.wss.castea.core

import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small in-memory diagnostics buffer so the user can share casting details
 * without adb. Tokens in query strings are redacted.
 */
object DiagnosticsLog {
    private const val MAX_ENTRIES = 2_500
    private val entries = ArrayDeque<String>()
    private val format = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun add(message: String) {
        synchronized(entries) {
            entries.addLast("${format.format(Date())} $message")
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
    }

    fun snapshot(): String = synchronized(entries) {
        entries.joinToString("\n")
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    fun redactUrl(value: String?): String? {
        if (value.isNullOrBlank()) return value
        val uri = runCatching { URI(value) }.getOrNull() ?: return value
        val query = uri.rawQuery ?: return value
        val redacted = query.split('&').joinToString("&") { pair ->
            val key = pair.substringBefore('=').lowercase()
            if (key in SENSITIVE_KEYS) "${pair.substringBefore('=')}=<redacted>" else pair
        }
        val path = uri.rawPath
            ?.replace(Regex("""/hdntl=[^/]+/"""), "/hdntl=<redacted>/")
            .orEmpty()
        return runCatching {
            URI(uri.scheme, uri.rawAuthority, path, redacted, uri.rawFragment).toString()
        }.getOrDefault(value)
    }

    private val SENSITIVE_KEYS = setOf(
        "token",
        "hdnts",
        "hdntl",
        "hmac",
        "pthash",
        "encp",
        "sig",
        "signature",
        "expires",
        "anvauth",
        "key",
    )
}
