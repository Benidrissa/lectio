package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.PdfPage
import io.github.benidrissa.lectio.model.PdfTextLine
import io.github.benidrissa.lectio.model.RawBlock
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds EPUB archives in memory with `java.util.zip`, the way a book is laid out on disk. */
class EpubBuilder {
    private val files = LinkedHashMap<String, ByteArray>()

    fun add(path: String, content: String): EpubBuilder {
        files[path] = content.toByteArray(Charsets.UTF_8)
        return this
    }

    fun addBytes(path: String, content: ByteArray): EpubBuilder {
        files[path] = content
        return this
    }

    fun write(target: File, withMimetype: Boolean = true): File {
        ZipOutputStream(FileOutputStream(target)).use { zip ->
            if (withMimetype) {
                // The mimetype entry comes first and is stored, as the specification asks.
                val bytes = "application/epub+zip".toByteArray()
                val entry = ZipEntry("mimetype")
                entry.method = ZipEntry.STORED
                entry.size = bytes.size.toLong()
                entry.compressedSize = bytes.size.toLong()
                entry.crc = CRC32().also { it.update(bytes) }.value
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            for ((path, bytes) in files) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return target
    }

    companion object {
        const val CONTAINER =
            """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""

        /** A tiny valid PNG (1x1 pixel). */
        val PNG: ByteArray =
            byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
                0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C.toByte(), 0x63, 0x00,
                0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
            )
    }
}

fun xhtml(body: String, lang: String = "fr", head: String = ""): String =
    """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$lang" lang="$lang">
<head><title>Chapitre</title>$head</head>
<body>$body</body>
</html>"""

val ParsedDocument.texts: List<String> get() = blocks.map { it.text }

fun ParsedDocument.of(kind: BlockKind): List<RawBlock> = blocks.filter { it.kind == kind }

fun ParsedDocument.headings(): List<Pair<Int, String>> = blocks.filter { it.kind == BlockKind.HEADING }.map { it.level to it.text }

// ----- PDF lines -----

/** A line of a synthetic page; the width is estimated from the text length so that right edges are realistic. */
fun pl(
    text: String,
    x: Float,
    y: Float,
    size: Float = 11f,
    bold: Boolean = false,
    italic: Boolean = false,
    width: Float = text.length * size * 0.5f,
): PdfTextLine = PdfTextLine(text, x, y, width, size * 1.2f, size, bold, italic)

fun page(number: Int, lines: List<PdfTextLine>, width: Float = 595f, height: Float = 842f): PdfPage = PdfPage(number, width, height, lines)

/** Lines of one paragraph, wrapped at [perLine] words, 14 points apart starting at [y]; the last line is shorter by construction. */
fun paragraphLines(
    text: String,
    x: Float,
    y: Float,
    perLine: Int = 12,
    size: Float = 11f,
    pitch: Float = 14f,
    firstIndent: Float = 0f,
    fullWidth: Float = 470f,
    bold: Boolean = false,
): List<PdfTextLine> {
    val words = text.split(' ')
    val lines = ArrayList<PdfTextLine>()
    var i = 0
    var row = 0
    while (i < words.size) {
        val chunk = words.subList(i, minOf(words.size, i + perLine))
        val last = i + perLine >= words.size
        val ix = if (row == 0) firstIndent else 0f
        val natural = chunk.joinToString(" ").length * size * 0.5f
        val width = if (last) natural.coerceAtMost(fullWidth - ix) else fullWidth - ix
        lines.add(PdfTextLine(chunk.joinToString(" "), x + ix, y + row * pitch, width, size * 1.2f, size, bold, false))
        i += perLine
        row++
    }
    return lines
}

const val LOREM_FR =
    "Le cerveau humain traite l'information écrite en alternant des fixations et des mouvements rapides des yeux, de sorte que la lecture " +
        "ordinaire dépend moins de la vitesse que de la compréhension du texte et de la mémoire de travail disponible pendant l'effort de lecture " +
        "et des connaissances déjà acquises sur le sujet traité par l'auteur dans son chapitre."
