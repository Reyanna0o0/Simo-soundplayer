package io.github.reyanna.simo.network

import io.github.reyanna.simo.data.ResourceRevision
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.xml.parsers.SAXParserFactory

internal data class DavRecord(val href: String, val metadata: NetworkMetadata)

internal object DavMultistatus {
    fun parse(bytes: ByteArray): List<DavRecord> {
        if (bytes.size > HttpResourceAccess.MAX_LIST_BYTES) throw NetworkAccessException(NetworkFailure.LIMIT)
        val xml = try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
        catch (_: Exception) { throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE) }
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
        val handler = Handler()
        try {
            val reader = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader
            reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External entities are not accepted") }
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.parse(InputSource(StringReader(xml)))
        } catch (failure: NetworkAccessException) { throw failure }
        catch (_: Exception) { throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE) }
        if (!handler.sawRoot) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
        return handler.records
    }

    private data class Properties(var directory: Boolean? = null, var size: Long? = null, var mime: String? = null, var etag: String? = null, var modified: Long? = null, var badSize: Boolean = false)
    private class Handler : DefaultHandler() {
        val records = ArrayList<DavRecord>()
        var sawRoot = false
        private val path = ArrayList<Pair<String, String>>()
        private val text = ArrayList<StringBuilder>()
        private var href: String? = null
        private var responseStatus: Int? = null
        private var propStatus: Int? = null
        private var properties = Properties()
        private var current = Properties()

        private fun isPath(vararg names: String) = path.size == names.size && path.indices.all { path[it] == ("DAV:" to names[it]) }
        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            path.add(uri to localName); text.add(StringBuilder())
            if (path.size > 32) throw NetworkAccessException(NetworkFailure.LIMIT)
            if (path.size == 1) { if (!isPath("multistatus")) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE); sawRoot = true }
            if (isPath("multistatus", "response")) { href = null; responseStatus = null; properties = Properties() }
            if (isPath("multistatus", "response", "propstat")) { propStatus = null; current = Properties() }
            if (isPath("multistatus", "response", "propstat", "prop", "resourcetype")) current.directory = false
            if (isPath("multistatus", "response", "propstat", "prop", "resourcetype", "collection")) current.directory = true
        }
        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (text.isEmpty()) return
            if (text.last().length + length > 65536) throw NetworkAccessException(NetworkFailure.LIMIT)
            text.last().append(ch, start, length)
        }
        override fun endElement(uri: String, localName: String, qName: String) {
            val value = text.last().toString().trim()
            when {
                isPath("multistatus", "response", "href") -> { if (href != null || value.isEmpty()) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE); href = value }
                isPath("multistatus", "response", "status") -> responseStatus = status(value)
                isPath("multistatus", "response", "propstat", "status") -> propStatus = status(value)
                path.size == 5 && path.take(4) == listOf("multistatus", "response", "propstat", "prop").map { "DAV:" to it } && uri == "DAV:" -> when (localName) {
                    "getcontentlength" -> { current.size = value.toLongOrNull()?.takeIf { it >= 0 }; current.badSize = current.size == null }
                    "getcontenttype" -> current.mime = value.takeIf(String::isNotEmpty)
                    "getetag" -> current.etag = value.takeIf(String::isNotEmpty)
                    "getlastmodified" -> current.modified = parseHttpDate(value)
                }
                isPath("multistatus", "response", "propstat") -> {
                    val code = propStatus ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                    if (code in 200..299) {
                        if (current.badSize) throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
                        current.directory?.let { properties.directory = it }; current.size?.let { properties.size = it }
                        current.mime?.let { properties.mime = it }; current.etag?.let { properties.etag = it }; current.modified?.let { properties.modified = it }
                    }
                }
                isPath("multistatus", "response") -> {
                    responseStatus?.let { if (it !in 200..299) throw NetworkAccessException(if (it == 401) NetworkFailure.AUTHENTICATION else if (it == 403) NetworkFailure.PERMISSION else NetworkFailure.INVALID_RESPONSE) }
                    if (records.size >= HttpResourceAccess.MAX_ENTRIES + 1) throw NetworkAccessException(NetworkFailure.LIMIT)
                    records.add(DavRecord(href ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE), NetworkMetadata(
                        ResourceRevision(properties.size, properties.etag, properties.modified), properties.directory ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE), properties.mime)))
                }
            }
            path.removeAt(path.lastIndex); text.removeAt(text.lastIndex)
        }
        private fun status(value: String): Int = Regex("HTTP/[^ ]+ +([0-9]{3})(?: .*|$)").matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 100..599 } ?: throw NetworkAccessException(NetworkFailure.INVALID_RESPONSE)
    }
}
