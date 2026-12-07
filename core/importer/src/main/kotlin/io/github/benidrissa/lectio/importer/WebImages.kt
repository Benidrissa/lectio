package io.github.benidrissa.lectio.importer

import android.util.Base64
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.RawBlock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Saves the pictures of a web article on the phone ("sauvegardé hors ligne"). Picture blocks carry web addresses when they come from
 * the parser: each one is downloaded (at most [ImporterConfig.maxImages] of them, each at most [ImporterConfig.maxImageBytes]) and the block
 * is rewritten to the file name. A picture that cannot be had is quietly dropped together with its block.
 */
internal class WebImages(private val fetcher: HttpFetcher, private val config: ImporterConfig) {
    suspend fun localize(blocks: List<RawBlock>, imagesDir: File, progress: Progress): List<RawBlock> {
        val wanted = LinkedHashMap<String, Int>()
        for (block in blocks) {
            if (block.kind != BlockKind.IMAGE) continue
            val source = block.image?.trim().orEmpty()
            if (source.isEmpty() || source in wanted || wanted.size >= config.maxImages) continue
            if (isRemote(source)) wanted[source] = wanted.size
        }

        val saved = ConcurrentHashMap<String, String>()
        if (wanted.isNotEmpty()) {
            imagesDir.mkdirs()
            val gate = Semaphore(PARALLEL_DOWNLOADS)
            val finished = AtomicInteger(0)
            progress.report(ImportStage.DOWNLOADING, 0f)
            coroutineScope {
                wanted.map { (source, index) ->
                    async {
                        gate.withPermit {
                            val name = fetchOne(source, index, imagesDir)
                            if (name != null) saved[source] = name
                            progress.report(ImportStage.DOWNLOADING, finished.incrementAndGet().toFloat() / wanted.size)
                        }
                    }
                }.awaitAll()
            }
        }

        return blocks.mapNotNull { block ->
            if (block.kind != BlockKind.IMAGE) return@mapNotNull block
            val source = block.image?.trim().orEmpty()
            when {
                source.isEmpty() -> null
                saved.containsKey(source) -> block.copy(image = saved[source])
                !isRemote(source) && isLocalName(source) && File(imagesDir, source).isFile -> block
                else -> null
            }
        }
    }

    private suspend fun fetchOne(source: String, index: Int, imagesDir: File): String? =
        try {
            val bytes =
                if (source.startsWith("data:", ignoreCase = true)) {
                    decodeDataUri(source)
                } else {
                    fetcher.bytes(source, config.maxImageBytes, HttpFetcher.ACCEPT_IMAGE, IMAGE_TIMEOUT_SECONDS)
                }
            val extension = if (bytes == null || bytes.size < MIN_IMAGE_BYTES) null else imageExtension(bytes)
            if (bytes == null || extension == null) {
                null
            } else {
                val name = String.format(Locale.ROOT, "web_%03d.%s", index + 1, extension)
                File(imagesDir, name).writeBytes(bytes)
                name
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImportFailure) {
            null
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }

    private fun isRemote(source: String): Boolean =
        source.startsWith("http://", ignoreCase = true) || source.startsWith("https://", ignoreCase = true) ||
            source.startsWith("data:", ignoreCase = true)

    /** A bare file name, as the EPUB parser writes them: no folder, nothing that could lead out of the images directory. */
    private fun isLocalName(source: String): Boolean = '/' !in source && '\\' !in source && ".." !in source

    private fun decodeDataUri(uri: String): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0 || !uri.substring(0, comma).contains(";base64", ignoreCase = true)) return null
        if (uri.length - comma > config.maxImageBytes * 4 / 3 + 16) return null
        return Base64.decode(uri.substring(comma + 1), Base64.DEFAULT)
    }

    companion object {
        private const val PARALLEL_DOWNLOADS = 4
        private const val IMAGE_TIMEOUT_SECONDS = 20L

        /** Tracking pixels and empty files are not pictures worth keeping. */
        private const val MIN_IMAGE_BYTES = 300

        /** The file extension of an image that Android can draw, told from its first bytes; null for anything else (SVG, AVIF...). */
        fun imageExtension(bytes: ByteArray): String? {
            fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
            return when {
                at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "jpg"
                at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> "png"
                at(0) == 'G'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == '8'.code -> "gif"
                at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
                    at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code -> "webp"
                else -> null
            }
        }
    }
}
