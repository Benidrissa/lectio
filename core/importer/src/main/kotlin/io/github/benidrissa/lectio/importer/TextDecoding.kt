package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.ImportError
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Turns the bytes of a text or web page into a string, guessing the character set the way a browser would. */
internal object TextDecoding {
    private val metaCharset = Regex("<meta[^>]+charset\\s*=\\s*[\"']?([A-Za-z0-9_:.\\-]+)", RegexOption.IGNORE_CASE)

    /** Reads the whole file, which must not be larger than [maxBytes]. */
    fun readFile(file: File, maxBytes: Long, mimeType: String?, messages: Messages): String {
        if (file.length() > maxBytes) throw ImportFailure(ImportError.TOO_LARGE, messages.textTooLarge())
        return decode(file.readBytes(), charsetOf(mimeType))
    }

    fun charsetOf(mimeType: String?): Charset? =
        try {
            mimeType?.toMediaTypeOrNull()?.charset()
        } catch (e: IllegalArgumentException) {
            null
        }

    fun decode(bytes: ByteArray, declared: Charset?): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        val charset = declared ?: charsetFromMeta(bytes)
        if (charset != null) return String(bytes, charset)
        return strictUtf8(bytes) ?: String(bytes, Charset.forName("windows-1252"))
    }

    private fun charsetFromMeta(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val name = metaCharset.find(head)?.groupValues?.get(1) ?: return null
        return try {
            Charset.forName(name)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun strictUtf8(bytes: ByteArray): String? =
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            null
        }
}
