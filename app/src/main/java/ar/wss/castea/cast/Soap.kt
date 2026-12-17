package ar.wss.castea.cast

object Soap {
    fun envelope(
        serviceType: String,
        action: String,
        args: List<Pair<String, String>>,
    ): String = buildString {
        append("""<?xml version="1.0" encoding="utf-8"?>""")
        append(
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" """ +
                """s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""",
        )
        append("<s:Body>")
        append("""<u:$action xmlns:u="$serviceType">""")
        args.forEach { (key, value) ->
            append("<$key>").append(escape(value)).append("</$key>")
        }
        append("</u:$action>")
        append("</s:Body></s:Envelope>")
    }

    fun parseError(body: String): String? {
        val code = Regex("""<errorCode>\s*(\d+)\s*</errorCode>""")
            .find(body)?.groupValues?.getOrNull(1)
        val description = Regex("""<errorDescription>([^<]*)</errorDescription>""")
            .find(body)?.groupValues?.getOrNull(1)
        return when {
            code != null && description != null -> "$code ${unescape(description)}"
            code != null -> "UPnP $code"
            description != null -> unescape(description)
            else -> body.take(160).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotBlank() }
        }
    }

    fun parseState(body: String): String? = Regex(
        """<CurrentTransportState>\s*([^<]+?)\s*</CurrentTransportState>""",
    ).find(body)?.groupValues?.getOrNull(1)?.trim()

    fun parseRelTime(body: String): Long? = parseTimeElement(body, "RelTime")

    fun parseTrackDuration(body: String): Long? = parseTimeElement(body, "TrackDuration")

    fun parseMediaDuration(body: String): Long? = parseTimeElement(body, "MediaDuration")

    fun parseCurrentTransportActions(body: String): String? = Regex(
        """<(?:\w+:)?CurrentTransportActions(?:\s[^>]*)?>\s*([^<]*?)\s*""" +
            """</(?:\w+:)?CurrentTransportActions>""",
        RegexOption.IGNORE_CASE,
    ).find(body)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }

    fun parseSinkProtocolInfo(body: String): List<String> {
        // Standard DLNA returns <SinkProtocolInfo>; Samsung DMRs return <Sink>.
        val raw = listOf("SinkProtocolInfo", "Sink")
            .asSequence()
            .mapNotNull { tag ->
                Regex(
                    """<(?:\w+:)?$tag(?:\s[^>]*)?>(.*?)</(?:\w+:)?$tag>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
                ).find(body)?.groupValues?.getOrNull(1)
            }
            .firstOrNull { it.isNotBlank() }
            ?: return emptyList()
        return raw.split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun parseTimeElement(body: String, tag: String): Long? {
        val raw = Regex("""<$tag>\s*([^<]*?)\s*</$tag>""")
            .find(body)?.groupValues?.getOrNull(1)?.trim()
            ?: return null
        if (raw.isBlank() || raw.equals("NOT_IMPLEMENTED", ignoreCase = true)) return null
        val parts = raw.split(':')
        if (parts.size != 3) return null
        val hours = parts[0].toDoubleOrNull() ?: return null
        val minutes = parts[1].toDoubleOrNull() ?: return null
        val seconds = parts[2].toDoubleOrNull() ?: return null
        return ((hours * 3600 + minutes * 60 + seconds) * 1000).toLong()
    }

    fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun unescape(value: String): String = value
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

object Didl {
    fun metadata(
        title: String,
        url: String,
        mimeType: String,
        posterUrl: String? = null,
        durationSeconds: Int? = null,
        sizeBytes: Long? = null,
        seekable: Boolean = false,
        timeSeek: Boolean = false,
    ): String =
        buildString {
            append(
                """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" """ +
                    """xmlns:dc="http://purl.org/dc/elements/1.1/" """ +
                    """xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">""",
            )
            append("""<item id="0" parentID="-1" restricted="1">""")
            append("<dc:title>").append(Soap.escape(title)).append("</dc:title>")
            if (!posterUrl.isNullOrBlank()) {
                append("<upnp:albumArtURI>").append(Soap.escape(posterUrl)).append("</upnp:albumArtURI>")
            }
            append("<upnp:class>object.item.videoItem</upnp:class>")
            val protocolInfo = if (seekable) {
                val op = if (timeSeek) "11" else "01"
                "http-get:*:${Soap.escape(mimeType)}:DLNA.ORG_OP=$op;DLNA.ORG_CI=0"
            } else {
                "http-get:*:${Soap.escape(mimeType)}:*"
            }
            append("""<res protocolInfo="$protocolInfo"""")
            durationSeconds?.takeIf { it > 0 }?.let {
                append(""" duration="${formatDuration(it)}"""")
            }
            sizeBytes?.takeIf { it > 0 }?.let {
                append(""" size="$it"""")
            }
            append(">")
            append(Soap.escape(url))
            append("</res>")
            append("</item></DIDL-Lite>")
        }

    private fun formatDuration(totalSeconds: Int): String {
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return String.format(java.util.Locale.US, "%d:%02d:%02d.000", hours, minutes, seconds)
    }
}
