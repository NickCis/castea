package ar.wss.castea.cast

import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

data class UpnpService(
    val serviceType: String,
    val controlUrl: String?,
)

data class UpnpDescription(
    val friendlyName: String?,
    val manufacturer: String?,
    val modelName: String?,
    val services: List<UpnpService>,
) {
    val avTransport: UpnpService?
        get() = services.firstOrNull {
            it.serviceType.contains("AVTransport", ignoreCase = true) && !it.controlUrl.isNullOrBlank()
        }

    val connectionManager: UpnpService?
        get() = services.firstOrNull {
            it.serviceType.contains("ConnectionManager", ignoreCase = true) &&
                !it.controlUrl.isNullOrBlank()
        }
}

object UpnpParser {
    fun parse(xml: String, descriptionUrl: String): UpnpDescription {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            runCatching {
                setFeature("http://xml.org/sax/features/external-general-entities", false)
            }
            runCatching {
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            }
        }
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))

        val services = elements(document, "service").mapNotNull { element ->
            val type = childText(element, "serviceType") ?: return@mapNotNull null
            val control = childText(element, "controlURL")
            UpnpService(
                serviceType = type,
                controlUrl = control?.let { resolve(descriptionUrl, it) },
            )
        }

        return UpnpDescription(
            friendlyName = firstText(document, "friendlyName"),
            manufacturer = firstText(document, "manufacturer"),
            modelName = firstText(document, "modelName")
                ?: firstText(document, "modelDescription"),
            services = services,
        )
    }

    fun resolve(baseUrl: String, value: String): String {
        val clean = value.trim()
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        return runCatching { URI(baseUrl).resolve(clean).toString() }.getOrDefault(clean)
    }

    private fun elements(document: Document, localName: String): List<Element> {
        val out = mutableListOf<Element>()
        fun walk(node: Node) {
            if (node is Element && node.nodeName.substringAfter(':').equals(localName, true)) {
                out.add(node)
            }
            var child = node.firstChild
            while (child != null) {
                walk(child)
                child = child.nextSibling
            }
        }
        walk(document)
        return out
    }

    private fun firstText(document: Document, localName: String): String? =
        elements(document, localName).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotBlank() }

    private fun childText(parent: Element, localName: String): String? {
        var child = parent.firstChild
        while (child != null) {
            if (child is Element &&
                child.nodeName.substringAfter(':').equals(localName, true)
            ) {
                return child.textContent?.trim()?.takeIf { it.isNotBlank() }
            }
            child = child.nextSibling
        }
        return null
    }
}
