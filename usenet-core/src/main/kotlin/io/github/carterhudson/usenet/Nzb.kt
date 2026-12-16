package io.github.carterhudson.usenet

import org.w3c.dom.Element
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** The files of a release, as an indexer's NZB lists them. */
public data class Nzb(public val files: List<NzbFile>) {
    public companion object {
        /** NZBs come from the indexer, so no DTD is fetched and no external entity is resolved. */
        public fun parse(xml: ByteArray): Nzb {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature(
                    XMLConstants.FEATURE_SECURE_PROCESSING,
                    true,
                )
                setFeature(
                    "http://apache.org/xml/features/nonvalidating/load-external-dtd",
                    false,
                )
                setFeature(
                    "http://xml.org/sax/features/external-general-entities",
                    false,
                )
                setFeature(
                    "http://xml.org/sax/features/external-parameter-entities",
                    false,
                )
            }
            val document = factory
                .newDocumentBuilder()
                .parse(xml.inputStream())

            val files = document
                .getElementsByTagNameNS(
                    "*",
                    "file",
                )
                .elements()
                .map { file -> file.toNzbFile() }

            return Nzb(files)
        }
    }
}

private val QUOTED_NAME = Regex("\"([^\"]+)\"")

private fun Element.toNzbFile(): NzbFile {
    val subject = getAttribute("subject")

    val segments = getElementsByTagNameNS(
        "*",
        "segment",
    )
        .elements()
        .map { segment ->
            NzbSegment(
                number = segment.getAttribute("number").toInt(),
                encodedBytes = segment.getAttribute("bytes").toLong(),
                messageId = segment.textContent.trim().removePrefix("<").removeSuffix(">"),
            )
        }
        // An id is sent inside an NNTP command, so one that could end or extend the command is left out.
        .filter { segment ->
            segment.messageId.isNotEmpty() &&
                segment.messageId.none { it.isWhitespace() || it.isISOControl() || it == '<' || it == '>' }
        }
        .distinctBy { it.number }
        .sortedBy { it.number }

    return NzbFile(
        name = fileName(subject),
        segments = segments,
    )
}

/**
 * The file name in a subject: between its quotes, or before a lone quote or " yEnc", as some posters leave out the
 * opening quote ("Show.mkv" yEnc (1/9)).
 */
internal fun fileName(subject: String): String = QUOTED_NAME.find(subject)?.groupValues?.get(1)
    ?: subject.substringBefore('"').substringBefore(" yEnc").trim()

private fun org.w3c.dom.NodeList.elements(): List<Element> = (0 until length).map { item(it) as Element }
