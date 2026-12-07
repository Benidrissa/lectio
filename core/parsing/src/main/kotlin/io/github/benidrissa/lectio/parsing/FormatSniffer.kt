package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.SniffedFormat
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Tells the format of a file from its first bytes, its name and its declared MIME type. Bytes win over names. */
internal object FormatSniffer {
    private val drmExtensions = setOf("azw", "azw1", "azw3", "azw4", "kfx", "mobi", "prc", "acsm", "lcpl")
    private val drmMimeTypes =
        setOf(
            "application/vnd.amazon.ebook",
            "application/vnd.amazon.mobi8-ebook",
            "application/x-mobipocket-ebook",
            "application/vnd.adobe.adept+xml",
            "application/vnd.readium.lcp.license.v1.0+json",
        )
    private val htmlExtensions = setOf("html", "htm", "xhtml", "shtml")
    private val textExtensions = setOf("txt", "text", "md", "markdown", "mdown", "mkd")

    fun sniff(head: ByteArray, fileName: String?, mimeType: String?): SniffedFormat {
        val extension = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

        // Locked formats first: they must be refused clearly, whatever else the bytes look like.
        if (matchesAt(head, 60, "BOOKMOBI")) return SniffedFormat.DRM_EBOOK
        if (extension in drmExtensions || mime in drmMimeTypes) return SniffedFormat.DRM_EBOOK

        if (indexOf(head, "%PDF-", 1024) >= 0) return SniffedFormat.PDF

        if (isZip(head)) {
            return if (firstEntryIsEpubMimetype(head) || extension == "epub" || mime == "application/epub+zip") SniffedFormat.EPUB else SniffedFormat.UNKNOWN
        }

        val isBinary = looksBinary(head)
        if (!isBinary) {
            val start = textStart(head)
            val sample = decode(head, start)
            val trimmed = sample.trimStart()
            if (trimmed.contains("<fulfillmentToken", ignoreCase = true)) return SniffedFormat.DRM_EBOOK
            // An LCP licence is a small JSON document naming the encryption of the book.
            if (trimmed.startsWith("{") && trimmed.contains("\"encryption\"") && trimmed.contains("\"content_key\"")) return SniffedFormat.DRM_EBOOK
            // Word-processor text files are not plain text, whatever their extension says.
            if (trimmed.startsWith("{\\rtf")) return SniffedFormat.UNKNOWN
            if (looksLikeHtml(trimmed) || extension in htmlExtensions || mime == "text/html" || mime == "application/xhtml+xml") {
                return if (extension in textExtensions && !looksLikeHtml(trimmed)) SniffedFormat.TEXT else SniffedFormat.HTML
            }
            return SniffedFormat.TEXT
        }

        // Binary content that is neither a PDF nor a ZIP: only a declared text type could still be right (UTF-16 text, for instance).
        if (hasUtf16Mark(head)) return SniffedFormat.TEXT
        if (mime == "text/plain" || mime == "text/markdown") return if (head.isEmpty()) SniffedFormat.TEXT else SniffedFormat.UNKNOWN
        return SniffedFormat.UNKNOWN
    }

    private fun matchesAt(bytes: ByteArray, offset: Int, ascii: String): Boolean {
        if (bytes.size < offset + ascii.length) return false
        for (i in ascii.indices) if (bytes[offset + i] != ascii[i].code.toByte()) return false
        return true
    }

    private fun indexOf(bytes: ByteArray, ascii: String, limit: Int): Int {
        val max = minOf(bytes.size, limit + ascii.length) - ascii.length
        var i = 0
        while (i <= max) {
            if (matchesAt(bytes, i, ascii)) return i
            i++
        }
        return -1
    }

    private fun isZip(head: ByteArray): Boolean =
        head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2].toInt() == 3 && head[3].toInt() == 4

    /** The first local file header of an EPUB is the stored entry `mimetype` holding `application/epub+zip`. */
    private fun firstEntryIsEpubMimetype(head: ByteArray): Boolean {
        if (head.size < 30) return false
        val buffer = ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val compressedSize = buffer.getInt(18)
        val nameLength = buffer.getShort(26).toInt() and 0xFFFF
        val extraLength = buffer.getShort(28).toInt() and 0xFFFF
        if (30 + nameLength > head.size) return false
        val name = String(head, 30, nameLength, Charsets.US_ASCII)
        if (name != "mimetype") return false
        val dataStart = 30 + nameLength + extraLength
        val expected = "application/epub+zip"
        if (dataStart + expected.length > head.size) return false
        val method = buffer.getShort(8).toInt()
        // Method 0 is "stored". Some tools also write sizes after the data (flag bit 3), which leaves the size field at 0.
        if (method != 0) return false
        if (compressedSize != 0 && compressedSize != expected.length) return false
        return String(head, dataStart, expected.length, Charsets.US_ASCII) == expected
    }

    private fun hasUtf16Mark(head: ByteArray): Boolean =
        head.size >= 2 && ((head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) || (head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()))

    private fun textStart(head: ByteArray): Int = if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) 3 else 0

    /** A NUL byte, or a share of control characters, means binary; UTF-16 text is binary here and handled apart. */
    private fun looksBinary(head: ByteArray): Boolean {
        if (head.isEmpty()) return false
        if (hasUtf16Mark(head)) return true
        var control = 0
        val n = minOf(head.size, 4096)
        for (i in 0 until n) {
            val b = head[i].toInt() and 0xFF
            if (b == 0) return true
            if (b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C && b != 0x1B) control++
        }
        return control * 100 > n * 2
    }

    private fun decode(head: ByteArray, start: Int): String {
        val n = minOf(head.size, 4096)
        val slice = ByteBuffer.wrap(head, start, n - start)
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(slice).toString()
        } catch (e: CharacterCodingException) {
            // A cut multi-byte character at the end of the sample, or legacy Latin-1 text: decode leniently.
            String(head, start, n - start, Charsets.ISO_8859_1)
        }
    }

    private fun looksLikeHtml(sample: String): Boolean {
        val head = sample.take(2048).lowercase()
        if (head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head") || head.startsWith("<body")) return true
        if (head.startsWith("<?xml") && head.contains("<html")) return true
        if (head.startsWith("<!--") && head.contains("<html")) return true
        return false
    }
}
