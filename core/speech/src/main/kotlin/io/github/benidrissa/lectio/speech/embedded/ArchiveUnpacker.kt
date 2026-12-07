package io.github.benidrissa.lectio.speech.embedded

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/** Counts the bytes read, to show the progress of unpacking in terms of the compressed file. */
private class CountingStream(input: InputStream) : FilterInputStream(input) {
    var bytesRead: Long = 0
        private set

    override fun read(): Int = super.read().also { if (it >= 0) bytesRead++ }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) bytesRead += it }

    override fun skip(n: Long): Long = super.skip(n).also { if (it > 0) bytesRead += it }
}

/** The archive tries to write outside its target directory, or is not what the catalogue says. */
internal class UnsafeArchiveException(message: String) : IOException(message)

/**
 * Unpacks a `.tar.bz2` model archive safely:
 *  - every path is checked, then its canonical form must stay inside the target directory (`..`, absolute paths and backslashes are refused);
 *  - links, devices and pipes are refused; only directories and regular files are written;
 *  - the single top-level directory of the archive, [archiveRoot], is dropped, and nothing outside it is accepted;
 *  - more than [maxBytes] of unpacked data is refused (a decompression bomb).
 */
internal object ArchiveUnpacker {
    fun unpack(archive: File, target: File, archiveRoot: String, maxBytes: Long, onProgress: (Float) -> Unit = {}) {
        if (!target.exists() && !target.mkdirs()) throw IOException("cannot create ${target.path}")
        val canonicalTarget = target.canonicalFile
        val total = archive.length().coerceAtLeast(1L)
        val counting = CountingStream(BufferedInputStream(FileInputStream(archive), 64 * 1024))
        var written = 0L
        var lastReported = -1
        TarArchiveInputStream(BZip2CompressorInputStream(counting)).use { tar ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val entry = tar.nextEntry ?: break
                if (entry.isSymbolicLink || entry.isLink || entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO) {
                    throw UnsafeArchiveException("link or device in archive: ${entry.name}")
                }
                val rest = relativePath(entry.name, archiveRoot) ?: continue
                val out = File(canonicalTarget, rest)
                val canonical = out.canonicalFile
                if (canonical != canonicalTarget && !canonical.path.startsWith(canonicalTarget.path + File.separator)) {
                    throw UnsafeArchiveException("path escapes the target: ${entry.name}")
                }
                if (entry.isDirectory) {
                    if (!canonical.isDirectory && !canonical.mkdirs()) throw IOException("cannot create ${canonical.path}")
                    continue
                }
                canonical.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("cannot create ${it.path}") }
                FileOutputStream(canonical).use { file ->
                    while (true) {
                        val n = tar.read(buffer)
                        if (n < 0) break
                        written += n
                        if (written > maxBytes) throw UnsafeArchiveException("archive unpacks to more than $maxBytes bytes")
                        file.write(buffer, 0, n)
                    }
                }
                val percent = (counting.bytesRead * 100 / total).toInt()
                if (percent != lastReported) {
                    lastReported = percent
                    onProgress((counting.bytesRead.toFloat() / total).coerceIn(0f, 1f))
                }
            }
        }
        onProgress(1f)
    }

    /**
     * The path of an entry below the top-level directory, or null for the directory entry itself.
     * Throws [UnsafeArchiveException] for anything that is not under [archiveRoot] or that tries to climb.
     */
    fun relativePath(entryName: String, archiveRoot: String): String? {
        if (entryName.contains('\\') || entryName.startsWith("/")) throw UnsafeArchiveException("absolute or odd path: $entryName")
        val segments = entryName.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) throw UnsafeArchiveException("parent reference: $entryName")
        if (segments.isEmpty()) return null
        if (segments.first() != archiveRoot) throw UnsafeArchiveException("unexpected entry outside $archiveRoot: $entryName")
        val rest = segments.drop(1)
        return if (rest.isEmpty()) null else rest.joinToString("/")
    }
}
