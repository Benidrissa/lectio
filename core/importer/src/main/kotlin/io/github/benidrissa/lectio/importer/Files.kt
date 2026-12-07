package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.countWords
import java.io.File

/** The first bytes of a file, for format sniffing. */
internal fun readHead(file: File, size: Int = 8192): ByteArray =
    file.inputStream().use { input ->
        val buffer = ByteArray(size)
        var filled = 0
        while (filled < size) {
            val read = input.read(buffer, filled, size - filled)
            if (read < 0) break
            filled += read
        }
        buffer.copyOf(filled)
    }

/** Words of running text among what a parser found. */
internal fun proseWords(blocks: List<RawBlock>): Int =
    blocks
        .filter { it.kind == BlockKind.PARAGRAPH || it.kind == BlockKind.LIST_ITEM || it.kind == BlockKind.QUOTE }
        .sumOf { countWords(it.text) }
