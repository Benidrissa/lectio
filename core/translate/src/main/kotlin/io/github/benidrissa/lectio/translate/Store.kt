package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.DocumentTranslation
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslatedOrigin
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationFailure
import io.github.benidrissa.lectio.model.TranslationFlag
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.TreeMap

/** What a stored block must be to be believed: a file restored from a backup is not trusted blindly. */
internal fun StoredBlock.makesSense(): Boolean {
    if (b < 0 || t.length > MAX_STORED_TEXT || u.size > MAX_STORED_UNITS) return false
    var next = 0
    var offset = -1
    for (unit in u) {
        if (unit.f != next || unit.t < unit.f || unit.t - unit.f > MAX_STORED_UNITS) return false
        if (unit.s < 0 || unit.s > t.length || (offset >= 0 && unit.s <= offset)) return false
        offset = unit.s
        next = unit.t + 1
    }
    return next <= MAX_STORED_SENTENCES
}

private const val MAX_STORED_TEXT = 400_000
private const val MAX_STORED_UNITS = 5_000
private const val MAX_STORED_SENTENCES = 10_000

/** One translated sentence of a block: it carries source sentences [f]..[t], and starts at offset [s] of the translated text. */
@Serializable
internal data class StoredUnit(val f: Int, val t: Int, val s: Int)

@Serializable
internal data class StoredBlock(
    /** Block index in the source document. */
    val b: Int,
    /** First 16 hex digits of the SHA-256 of the source block (kind and text): a block that changed is not found. */
    val h: String,
    val t: String,
    val u: List<StoredUnit>,
    /** "M" for a model, "K" for kept. */
    val o: String = "M",
    val fl: List<String> = emptyList(),
    val m: String = "",
    val at: Long = 0,
    /** Version of the prompts that wrote it. Older entries stay valid: nobody pays twice for a paragraph. */
    val pv: String = PROMPT_VERSION,
)

/** Some sentences of a block that came back right and were paid for, while the block is not finished: [x] is the translated text. */
@Serializable
internal data class StoredPartialUnit(val f: Int, val t: Int, val x: String, val fl: List<String> = emptyList())

@Serializable
internal data class StoredPartial(val b: Int, val h: String, val u: List<StoredPartialUnit>)

/** A block that was given up on after its checks failed or the service refused it: [why] is a [io.github.benidrissa.lectio.model.TranslationFailure]. */
@Serializable
internal data class StoredMark(val b: Int, val h: String, val why: String)

/**
 * What was paid for and is not a finished translation: the accepted sentences of unfinished blocks, and the blocks that were given up
 * on. Kept beside the translations (`<direction>/pending/<n>.json`, same shards, same atomic writes), so that a new session asks only
 * for what is missing and does not send a failed block again by itself.
 */
@Serializable
internal data class Pending(val v: Int = 1, val partial: List<StoredPartial> = emptyList(), val failed: List<StoredMark> = emptyList())

internal fun StoredPartial.makesSense(): Boolean {
    if (b < 0 || u.isEmpty() || u.size > MAX_STORED_UNITS || u.sumOf { it.x.length } > MAX_STORED_TEXT) return false
    var next = 0
    for (unit in u) {
        if (unit.f < next || unit.t < unit.f || unit.t - unit.f > MAX_STORED_UNITS || unit.t >= MAX_STORED_SENTENCES || unit.x.isBlank()) return false
        next = unit.t + 1
    }
    return true
}

@Serializable
internal data class Shard(val v: Int = 1, val blocks: List<StoredBlock> = emptyList())

@Serializable
internal data class StoredGlossary(val v: Int = 1, val terms: List<List<String>> = emptyList())

/** The small file beside a document's translations: how it is shown, the language the person corrected, what it has cost. */
@Serializable
internal data class StoredState(
    val v: Int = 1,
    val display: TranslationDisplay = TranslationDisplay.ORIGINAL,
    val sourceLanguage: String? = null,
    val spentUsd: Double = 0.0,
    /** The spending at which the person last accepted to carry on: see [Spending]. */
    val acceptedUsd: Double = 0.0,
    /**
     * When the person last erased the translations of this document, in milliseconds since 1970, or 0. It follows them to their
     * other devices: a translation written before that moment is erased there too, instead of coming back from there.
     */
    val erasedAt: Long = 0,
) {
    fun toPublic() = DocumentTranslation(display, sourceLanguage, spentUsd)
}

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** Writes [text] to [file] whole: a temporary file first, then a rename, so that a crash leaves the old file or the new one, never half. */
private fun writeAtomically(file: File, text: String) {
    file.parentFile?.mkdirs()
    val temp = File(file.path + ".tmp")
    temp.writeText(text)
    if (!temp.renameTo(file)) {
        // Some file systems refuse to rename over an existing file.
        file.delete()
        if (!temp.renameTo(file)) throw IOException("cannot replace ${file.path}")
    }
}

/**
 * The translations kept on the phone, as small JSON files under a directory per document that the app gives (inside the document's own
 * directory, so that deleting the document deletes them): `<doc>/translations/<direction>/<engine>/<n>.json`, 256 blocks to a file, each
 * file replaced whole and atomically. A file that cannot be read is set aside and its blocks are simply translated again. The cloud's
 * translation and the phone's are kept apart, and the cloud's is preferred when both exist.
 */
internal class TranslationStore(
    private val rootFor: (String) -> File,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher,
) {
    private val lock = Mutex()
    private val cache = object : LinkedHashMap<String, Shard>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Shard>?): Boolean = size > 12
    }
    private val glossaries = HashMap<String, List<Pair<String, String>>>()
    private val pendingCache = object : LinkedHashMap<String, Pending>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pending>?): Boolean = size > 12
    }

    private fun shardFile(doc: String, direction: TranslationDirection, engine: AiEngineKind, block: Int): File =
        File(File(File(rootFor(doc), direction.name.lowercase()), engine.name.lowercase()), "${block / SHARD}.json")

    private fun glossaryFile(doc: String, direction: TranslationDirection) = File(File(rootFor(doc), direction.name.lowercase()), GLOSSARY)

    private fun pendingFile(doc: String, direction: TranslationDirection, block: Int): File =
        File(File(File(rootFor(doc), direction.name.lowercase()), "pending"), "${block / SHARD}.json")

    /** False when the document's own directory is gone (the document was deleted): nothing is written, so that nothing is left behind. */
    private fun canWrite(doc: String): Boolean = rootFor(doc).parentFile?.isDirectory ?: true

    /**
     * The shard in [file], or null when it could not be read this time (an I/O error): it is then neither set aside nor replaced, so
     * that the translations in it are not lost to a moment's trouble. A file that is not what it should be is set aside whole; one
     * entry that does not decode or does not make sense is dropped alone, and the other entries stay.
     */
    private fun readShard(file: File): Shard? {
        cache[file.path]?.let { return it }
        val shard =
            try {
                if (file.isFile) decodeShard(file.readText()) else Shard()
            } catch (e: IOException) {
                return null
            } catch (e: Exception) {
                // Truncated by a crash, or written by something else: put it aside rather than fail every read.
                runCatching { file.renameTo(File(file.path + ".bad")) }
                Shard()
            }
        cache[file.path] = shard
        return shard
    }

    private fun decodeShard(text: String): Shard {
        val root = json.parseToJsonElement(text).jsonObject
        val blocks =
            (root["blocks"]?.jsonArray ?: JsonArray(emptyList())).mapNotNull { element ->
                try {
                    json.decodeFromJsonElement(StoredBlock.serializer(), element).takeIf { it.makesSense() }
                } catch (e: Exception) {
                    null
                }
            }
        return Shard(blocks = blocks)
    }

    /** The stored translation of [block] by [engine], if its source has not changed. */
    suspend fun get(doc: String, direction: TranslationDirection, engine: AiEngineKind, block: Block): TranslatedBlock? =
        lock.withLock {
            withContext(io) {
                val shard = readShard(shardFile(doc, direction, engine, block.index)) ?: return@withContext null
                shard.blocks.firstOrNull { it.b == block.index && it.h == hash(block) }?.let { unpack(it, engine) }
            }
        }

    /** The best stored translation of [block]: the cloud's, else the phone's. */
    suspend fun best(doc: String, direction: TranslationDirection, block: Block): TranslatedBlock? =
        get(doc, direction, AiEngineKind.CLOUD, block) ?: get(doc, direction, AiEngineKind.LOCAL_MODEL, block)

    /**
     * The translation of a block with the same text as [block] elsewhere in the document (a running header, a repeated caption), when
     * its file is already in memory: a text is not paid for twice. Never reads a file, so it is cheap; the cloud's first.
     */
    suspend fun sameText(doc: String, direction: TranslationDirection, block: Block): TranslatedBlock? =
        lock.withLock {
            val wanted = hash(block)
            for (engine in listOf(AiEngineKind.CLOUD, AiEngineKind.LOCAL_MODEL)) {
                val prefix = File(File(rootFor(doc), direction.name.lowercase()), engine.name.lowercase()).path + File.separator
                for ((path, shard) in cache) {
                    if (!path.startsWith(prefix)) continue
                    shard.blocks.firstOrNull { it.h == wanted }?.let { return@withLock unpack(it, engine).copy(block = block.index) }
                }
            }
            null
        }

    suspend fun put(doc: String, direction: TranslationDirection, source: Block, entry: TranslatedBlock) = putAll(doc, direction, listOf(source to entry))

    /**
     * Stores several translations at once: each shard they belong to is written once, not once per block (a request of forty blocks
     * would otherwise rewrite the same 256-block file forty times). The translations are all in hand when this is called, and a file is
     * still replaced whole and atomically.
     */
    suspend fun putAll(doc: String, direction: TranslationDirection, entries: List<Pair<Block, TranslatedBlock>>) {
        if (entries.isEmpty()) return
        lock.withLock {
            withContext(io) {
                if (!canWrite(doc)) return@withContext
                val stored = ArrayList<Int>()
                for ((key, group) in entries.groupBy { (source, entry) -> shardFile(doc, direction, entry.engine, source.index) }) {
                    val file = key
                    // A shard that cannot be read now is left alone: writing over it would lose what it holds.
                    val shard = readShard(file) ?: continue
                    val indices = group.map { it.first.index }.toSet()
                    val added = group.map { (source, entry) -> pack(entry, hash(source)) }
                    val updated = Shard(blocks = (shard.blocks.filter { it.b !in indices } + added).sortedBy { it.b })
                    try {
                        writeAtomically(file, json.encodeToString(Shard.serializer(), updated))
                    } catch (e: IOException) {
                        // Disk full or read-only: the translation is still shown for this run, and paid for again next time.
                        continue
                    }
                    cache[file.path] = updated
                    stored.addAll(indices)
                }
                // A translation of a block replaces what was kept of its unfinished work, and the mark that it failed.
                clearPending(doc, direction, stored.distinct())
            }
        }
    }

    suspend fun glossary(doc: String, direction: TranslationDirection): List<Pair<String, String>> =
        lock.withLock { withContext(io) { readGlossary(doc, direction) } }

    private fun readGlossary(doc: String, direction: TranslationDirection): List<Pair<String, String>> {
        val file = glossaryFile(doc, direction)
        glossaries[file.path]?.let { return it }
        val terms =
            try {
                if (file.isFile) json.decodeFromString(StoredGlossary.serializer(), file.readText()).terms.mapNotNull { if (it.size == 2) it[0] to it[1] else null } else emptyList()
            } catch (e: Exception) {
                emptyList()
            }
        glossaries[file.path] = terms
        return terms
    }

    /** Adds terms the model settled. The first translation of a term stays: that is what consistency means. At most [MAX_TERMS] are kept. */
    suspend fun addTerms(doc: String, direction: TranslationDirection, terms: List<Pair<String, String>>) {
        if (terms.isEmpty()) return
        lock.withLock {
            withContext(io) {
                if (!canWrite(doc)) return@withContext
                val current = readGlossary(doc, direction)
                val known = current.map { it.first.lowercase() }.toHashSet()
                val added = terms.filter { known.add(it.first.lowercase()) }
                if (added.isEmpty()) return@withContext
                val all = (current + added).takeLast(MAX_TERMS)
                val file = glossaryFile(doc, direction)
                try {
                    writeAtomically(file, json.encodeToString(StoredGlossary.serializer(), StoredGlossary(terms = all.map { listOf(it.first, it.second) })))
                } catch (e: IOException) {
                    return@withContext
                }
                glossaries[file.path] = all
            }
        }
    }

    // ---- what was paid for and is not finished -------------------------------------------------------------------------------

    /** The pending file, or null when it could not be read this time. An entry that does not decode or make sense is dropped alone. */
    private fun readPending(file: File): Pending? {
        pendingCache[file.path]?.let { return it }
        val pending =
            try {
                if (file.isFile) decodePending(file.readText()) else Pending()
            } catch (e: IOException) {
                return null
            } catch (e: Exception) {
                runCatching { file.renameTo(File(file.path + ".bad")) }
                Pending()
            }
        pendingCache[file.path] = pending
        return pending
    }

    private fun decodePending(text: String): Pending {
        val root = json.parseToJsonElement(text).jsonObject
        val partial =
            (root["partial"]?.jsonArray ?: JsonArray(emptyList())).mapNotNull { element ->
                try {
                    json.decodeFromJsonElement(StoredPartial.serializer(), element).takeIf { it.makesSense() }
                } catch (e: Exception) {
                    null
                }
            }
        val failed =
            (root["failed"]?.jsonArray ?: JsonArray(emptyList())).mapNotNull { element ->
                try {
                    json.decodeFromJsonElement(StoredMark.serializer(), element).takeIf { it.b >= 0 && failureNamed(it.why) != null }
                } catch (e: Exception) {
                    null
                }
            }
        return Pending(partial = partial, failed = failed)
    }

    private fun failureNamed(name: String): TranslationFailure? = TranslationFailure.entries.firstOrNull { it.name == name }

    private fun writePending(file: File, pending: Pending) {
        try {
            if (pending.partial.isEmpty() && pending.failed.isEmpty()) file.delete() else writeAtomically(file, json.encodeToString(Pending.serializer(), pending))
        } catch (e: IOException) {
            // Disk full or read-only: what was paid for is kept for this run only.
            return
        }
        pendingCache[file.path] = pending
    }

    /** Changes the pending entries of the shard of [block]. Nothing is written when [change] changes nothing. Called with the lock held. */
    private fun editPending(doc: String, direction: TranslationDirection, block: Int, change: (Pending) -> Pending) {
        val file = pendingFile(doc, direction, block)
        val before = readPending(file) ?: return
        val after = change(before)
        if (after != before) writePending(file, after)
    }

    /** What this block would not be asked for again: a translation of it replaces them. Called with the lock held. */
    private fun clearPending(doc: String, direction: TranslationDirection, blocks: Collection<Int>) {
        for ((_, group) in blocks.groupBy { pendingFile(doc, direction, it).path }) {
            val ids = group.toSet()
            editPending(doc, direction, group.first()) { p -> Pending(partial = p.partial.filter { it.b !in ids }, failed = p.failed.filter { it.b !in ids }) }
        }
    }

    /** The accepted sentences kept for [block], or null. Units that do not fit the block ([sentences] of them) are not believed. */
    suspend fun partialOf(doc: String, direction: TranslationDirection, block: Block, sentences: Int): List<Acc>? =
        lock.withLock {
            withContext(io) {
                val pending = readPending(pendingFile(doc, direction, block.index)) ?: return@withContext null
                val stored = pending.partial.firstOrNull { it.b == block.index && it.h == hash(block) } ?: return@withContext null
                if (stored.u.last().t >= sentences) return@withContext null
                stored.u.map { u -> Acc(u.f, u.t, u.x, u.fl.mapNotNull { name -> TranslationFlag.entries.firstOrNull { it.name == name } }.toSet()) }
            }
        }

    /** Why [block] was given up on, or null: the block was not asked for again, and is not until the person asks. */
    suspend fun failureOf(doc: String, direction: TranslationDirection, block: Block): TranslationFailure? =
        lock.withLock {
            withContext(io) {
                val pending = readPending(pendingFile(doc, direction, block.index)) ?: return@withContext null
                pending.failed.firstOrNull { it.b == block.index && it.h == hash(block) }?.let { failureNamed(it.why) }
            }
        }

    /** Keeps the accepted sentences of blocks that are not finished, one write per shard. */
    suspend fun putPartials(doc: String, direction: TranslationDirection, entries: List<Pair<Block, List<Acc>>>) {
        if (entries.isEmpty()) return
        lock.withLock {
            withContext(io) {
                if (!canWrite(doc)) return@withContext
                for ((_, group) in entries.groupBy { pendingFile(doc, direction, it.first.index).path }) {
                    val added = group.map { (source, units) -> StoredPartial(source.index, hash(source), units.sortedBy { it.from }.map { StoredPartialUnit(it.from, it.to, it.text, it.flags.map { f -> f.name }) }) }.filter { it.makesSense() }
                    val ids = added.map { it.b }.toSet()
                    editPending(doc, direction, group.first().first.index) { p -> p.copy(partial = (p.partial.filter { it.b !in ids } + added).sortedBy { it.b }) }
                }
            }
        }
    }

    /** Remembers that [block] was given up on (its checks failed, or the service refused it). A translation of it, or the person's retry, replaces it. */
    suspend fun markFailed(doc: String, direction: TranslationDirection, block: Block, why: TranslationFailure) {
        lock.withLock {
            withContext(io) {
                if (!canWrite(doc)) return@withContext
                val mark = StoredMark(block.index, hash(block), why.name)
                editPending(doc, direction, block.index) { p -> p.copy(failed = (p.failed.filter { it.b != block.index } + mark).sortedBy { it.b }) }
            }
        }
    }

    suspend fun sizeBytes(docs: Collection<String>): Long =
        // What a document remembers about itself (how it is shown, its language, what it has cost) is not a stored translation: it stays
        // when the translations are cleared, and it is not counted among them.
        withContext(io) { docs.sumOf { doc -> rootFor(doc).walkTopDown().filter { it.isFile && it.name != STATE_FILE }.sumOf { it.length() } } }

    /**
     * Forgets the translations of a document, and keeps [STATE_FILE]: what a document has cost, and how the person reads it, do not
     * become untrue because the space was freed. Deleting the document itself deletes everything, the state with it.
     */
    suspend fun clear(doc: String): Boolean =
        lock.withLock {
            withContext(io) {
                val root = rootFor(doc)
                val kept = root.listFiles()?.filter { it.name != STATE_FILE }.orEmpty()
                kept.forEach { it.deleteRecursively() }
                // With the separator: the files of "doc1" are not those of "doc12".
                val inside = root.path + File.separator
                cache.keys.removeAll { it.startsWith(inside) }
                glossaries.keys.removeAll { it.startsWith(inside) }
                pendingCache.keys.removeAll { it.startsWith(inside) }
                kept.isNotEmpty()
            }
        }

    // ---- what follows the person to their other devices ------------------------------------------------------------------------

    /**
     * The files that travel: the translations of both engines (`<direction>/<engine>/<n>.json`) and the glossaries, each with its
     * name in the archive. What was paid for and is not finished (`pending`) stays on the device that asked for it: it is a few
     * sentences at most, and merging two devices' halves of a paragraph is not worth what could go wrong.
     */
    private fun travelling(root: File): List<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        for (direction in DIRECTIONS) {
            val base = File(root, direction)
            for (engine in ENGINES) {
                val name = engine.name.lowercase()
                shardNames(File(base, name)).forEach { out += "$direction/$name/$it" to File(File(base, name), it) }
            }
            File(base, GLOSSARY).takeIf { it.isFile }?.let { out += "$direction/$GLOSSARY" to it }
        }
        return out
    }

    private fun shardNames(directory: File?): List<String> =
        directory?.list()?.filter { SHARD_NAME.matches(it) && File(directory, it).isFile }?.sorted().orEmpty()

    /** Changes whenever a travelling file does; empty when there is none. Cheap: names, sizes and dates, nothing is read. */
    suspend fun stamp(doc: String): String =
        withContext(io) { travelling(rootFor(doc)).joinToString("|") { (name, file) -> "$name:${file.length()}:${file.lastModified()}" } }

    /** Copies the travelling files into [target], under the names they have here. */
    suspend fun exportTo(doc: String, target: File) {
        lock.withLock {
            withContext(io) {
                for ((name, file) in travelling(rootFor(doc))) {
                    val copy = File(target, name)
                    copy.parentFile?.mkdirs()
                    file.copyTo(copy, overwrite = true)
                }
            }
        }
    }

    /**
     * Takes from [from] (another device's travelling files, or null when it has none) the translations this device lacks. Where
     * both translated the same paragraph, the later translation is kept, on both devices alike: the person asked for it again.
     * Nothing written at or before [erasedAt] is kept, here or from there: the person erased it. [forgetGlossary] drops this
     * device's settled terms first (they were settled by translations that have just been erased); [ignoreTheirGlossary] leaves
     * the other side's alone (theirs are the erased ones).
     *
     * It goes through the same lock and the same memory as every other write: a session that is translating this very document
     * never writes an older file over what was just taken.
     */
    suspend fun mergeFrom(doc: String, from: File?, erasedAt: Long, forgetGlossary: Boolean, ignoreTheirGlossary: Boolean): WorkMerge =
        lock.withLock {
            withContext(io) {
                if (!canWrite(doc)) return@withContext WorkMerge()
                var took = false
                var ahead = false
                val root = rootFor(doc)
                for (direction in TranslationDirection.entries) {
                    val base = File(root, direction.name.lowercase())
                    val theirBase = from?.let { File(it, direction.name.lowercase()) }
                    val taken = ArrayList<Int>()
                    for (engine in ENGINES) {
                        val mine = File(base, engine.name.lowercase())
                        val theirs = theirBase?.let { File(it, engine.name.lowercase()) }
                        for (name in (shardNames(mine) + shardNames(theirs)).toSortedSet()) {
                            val number = name.removeSuffix(".json").toInt()
                            val file = File(mine, name)
                            // A shard that cannot be read now is left alone: nothing is taken into it, and nothing is said of it.
                            val local = readShard(file) ?: continue
                            val remote = theirs?.let { foreignShard(File(it, name), number, erasedAt) }.orEmpty()
                            val merged = TreeMap<Int, StoredBlock>()
                            var changed = false
                            for (block in local.blocks) if (survives(block, erasedAt)) merged[block.b] = block else changed = true
                            for ((index, theirBlock) in remote) {
                                val here = merged[index]
                                if (here == null || (!sameWork(here, theirBlock) && later(theirBlock, here))) {
                                    merged[index] = theirBlock
                                    changed = true
                                    taken += index
                                }
                            }
                            if (changed) {
                                val updated = Shard(blocks = merged.values.toList())
                                try {
                                    // A file that holds nothing any more (everything in it was erased) is not left behind.
                                    if (merged.isEmpty()) file.delete() else writeAtomically(file, json.encodeToString(Shard.serializer(), updated))
                                } catch (e: IOException) {
                                    // Disk full or read-only: nothing was taken, and the next synchronisation tries again.
                                    continue
                                }
                                cache[file.path] = updated
                                took = true
                            }
                            if (merged.values.any { block -> remote[block.b]?.let { !sameWork(it, block) } ?: true }) ahead = true
                        }
                    }
                    // A translation of a block replaces what was kept of its unfinished work, as when it is translated here.
                    clearPending(doc, direction, taken.distinct())

                    val file = glossaryFile(doc, direction)
                    val before = readGlossary(doc, direction)
                    val kept = if (forgetGlossary) emptyList() else before
                    val theirTerms = if (ignoreTheirGlossary || theirBase == null) emptyList() else foreignGlossary(File(theirBase, GLOSSARY))
                    val known = kept.map { it.first.lowercase() }.toHashSet()
                    // The first translation of a term stays, here as everywhere: only terms this device never settled are taken.
                    val all = (kept + theirTerms.filter { known.add(it.first.lowercase()) }).takeLast(MAX_TERMS)
                    if (all != before) {
                        try {
                            if (all.isEmpty()) file.delete() else writeAtomically(file, json.encodeToString(StoredGlossary.serializer(), StoredGlossary(terms = all.map { listOf(it.first, it.second) })))
                            glossaries[file.path] = all
                            took = true
                        } catch (e: IOException) {
                            // The terms only steer the next requests: losing them costs nothing that was paid for.
                        }
                    }
                    val theirKeys = theirTerms.map { it.first.lowercase() }.toHashSet()
                    if (all.any { it.first.lowercase() !in theirKeys }) ahead = true
                }
                WorkMerge(took, ahead)
            }
        }

    /** The translations of another device's shard [number], by block. What does not make sense, or is not of that shard, is left out. */
    private fun foreignShard(file: File, number: Int, erasedAt: Long): Map<Int, StoredBlock> =
        try {
            if (!file.isFile || file.length() > MAX_FOREIGN_BYTES) emptyMap() else decodeShard(file.readText()).blocks.filter { it.b / SHARD == number && survives(it, erasedAt) }.associateBy { it.b }
        } catch (e: Exception) {
            emptyMap()
        }

    private fun foreignGlossary(file: File): List<Pair<String, String>> =
        try {
            if (!file.isFile || file.length() > MAX_FOREIGN_BYTES) {
                emptyList()
            } else {
                json.decodeFromString(StoredGlossary.serializer(), file.readText()).terms
                    .mapNotNull { if (it.size == 2 && it.all { term -> term.isNotBlank() && term.length <= MAX_TERM_LENGTH }) it[0] to it[1] else null }
                    .takeLast(MAX_TERMS)
            }
        } catch (e: Exception) {
            emptyList()
        }

    /** False for a translation written at or before the moment the person erased them. Zero: they never erased any. */
    private fun survives(block: StoredBlock, erasedAt: Long): Boolean = erasedAt <= 0L || block.at > erasedAt

    /** The same paragraph translated the same way: when and by which model does not make two translations of it. */
    private fun sameWork(a: StoredBlock, b: StoredBlock): Boolean = a.h == b.h && a.t == b.t && a.u == b.u && a.o == b.o && a.fl == b.fl

    /** True when [a] is the one both devices keep: the later of the two, and something both work out alike when they are of the same moment. */
    private fun later(a: StoredBlock, b: StoredBlock): Boolean =
        if (a.at != b.at) a.at > b.at else json.encodeToString(StoredBlock.serializer(), a) > json.encodeToString(StoredBlock.serializer(), b)

    /**
     * Keeps the stored translations of [docs] under [maxBytes] by removing whole documents, least recently written first. Nothing is
     * removed while the total is within the bound; a translation costs money, so this is a last resort, not a routine.
     */
    suspend fun trim(docs: Collection<String>, maxBytes: Long): List<String> {
        val removed = ArrayList<String>()
        val sizes = docs.associateWith { doc -> sizeBytes(listOf(doc)) }
        var total = sizes.values.sum()
        if (total <= maxBytes) return removed
        val stamps = docs.associateWith { doc -> withContext(io) { rootFor(doc).walkTopDown().filter { it.isFile && it.name != STATE_FILE }.maxOfOrNull { it.lastModified() } ?: 0L } }
        val order = docs.filter { (sizes[it] ?: 0L) > 0 }.sortedBy { stamps[it] ?: 0L }
        for (doc in order) {
            if (total <= maxBytes) break
            clear(doc)
            total -= sizes[doc] ?: 0L
            removed.add(doc)
        }
        return removed
    }

    private fun pack(entry: TranslatedBlock, hash: String): StoredBlock {
        // Units are rebuilt from the sentence map: source sentences that map to the same translated sentence form one unit.
        val units = ArrayList<StoredUnit>()
        var i = 0
        while (i < entry.sentenceMap.size) {
            var j = i
            while (j + 1 < entry.sentenceMap.size && entry.sentenceMap[j + 1] == entry.sentenceMap[i]) j++
            units.add(StoredUnit(i, j, entry.sentenceStarts.getOrElse(entry.sentenceMap[i]) { 0 }))
            i = j + 1
        }
        return StoredBlock(
            b = entry.block,
            h = hash,
            t = entry.text,
            u = units,
            o = if (entry.origin == TranslatedOrigin.KEPT) "K" else "M",
            fl = entry.flags.map { it.name },
            m = entry.model,
            at = entry.translatedAt.takeIf { it != 0L } ?: clock(),
        )
    }

    private fun unpack(stored: StoredBlock, engine: AiEngineKind): TranslatedBlock {
        val map = ArrayList<Int>()
        stored.u.forEachIndexed { index, unit -> repeat(unit.t - unit.f + 1) { map.add(index) } }
        return TranslatedBlock(
            block = stored.b,
            text = stored.t,
            sentenceStarts = stored.u.map { it.s },
            sentenceMap = map,
            origin = if (stored.o == "K") TranslatedOrigin.KEPT else TranslatedOrigin.MODEL,
            flags = stored.fl.mapNotNull { name -> TranslationFlag.entries.firstOrNull { it.name == name } }.toSet(),
            engine = engine,
            model = stored.m,
            translatedAt = stored.at,
        )
    }

    companion object {
        const val SHARD = 256
        const val MAX_TERMS = 400

        /** The state file of a document, in the same directory as its translations. */
        const val STATE_FILE = "state.json"
        private const val GLOSSARY = "glossary.json"
        private val SHARD_NAME = Regex("\\d{1,6}\\.json")
        private val DIRECTIONS = TranslationDirection.entries.map { it.name.lowercase() }
        private val ENGINES = listOf(AiEngineKind.CLOUD, AiEngineKind.LOCAL_MODEL)

        /** Far above any real file of translations: a bigger one was not written by the app. */
        private const val MAX_FOREIGN_BYTES = 32L * 1024 * 1024
        private const val MAX_TERM_LENGTH = 200

        fun hash(block: Block): String {
            val digest = MessageDigest.getInstance("SHA-256").digest((block.kind.name + "\u0000" + block.text).toByteArray(Charsets.UTF_8))
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * What the app remembers about each document's translation: [StoredState], in `state.json` beside the translations, written whole and
 * atomically. One flow per document, shared by every session and by [io.github.benidrissa.lectio.model.Translator.document], so that
 * the spending of two sessions on one document adds up and a screen sees every change.
 */
internal class DocumentStates(
    private val rootFor: (String) -> File,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val flows = HashMap<String, MutableStateFlow<StoredState>>()

    private fun file(doc: String) = File(rootFor(doc), TranslationStore.STATE_FILE)

    suspend fun state(doc: String): MutableStateFlow<StoredState> =
        lock.withLock {
            flows[doc] ?: MutableStateFlow(withContext(io) { read(doc) }).also { flows[doc] = it }
        }

    private fun read(doc: String): StoredState =
        try {
            val f = file(doc)
            if (f.isFile) sane(json.decodeFromString(StoredState.serializer(), f.readText())) else StoredState()
        } catch (e: Exception) {
            StoredState()
        }

    /**
     * A restored file is not trusted: the spending is a finite number of dollars that is not negative, and nothing is accepted
     * beyond it. A language that is not one of the two is no correction, and an erasing dated in the future never happened: it
     * would erase, on every device, translations that are not written yet.
     */
    private fun sane(state: StoredState): StoredState {
        val spent = state.spentUsd.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val accepted = state.acceptedUsd.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(spent) ?: 0.0
        return state.copy(
            spentUsd = spent,
            acceptedUsd = accepted,
            sourceLanguage = state.sourceLanguage?.takeIf { it == "fr" || it == "en" },
            erasedAt = state.erasedAt.takeIf { it in 0..clock() + ONE_DAY_MS } ?: 0L,
        )
    }

    /** True when this device remembers something about the translation of [doc]. */
    suspend fun exists(doc: String): Boolean = withContext(io) { file(doc).isFile }

    /** What another device remembers, as its file says it, or null when it has no file or the file cannot be read. */
    suspend fun foreign(file: File): StoredState? =
        withContext(io) {
            try {
                if (file.isFile && file.length() <= MAX_STATE_BYTES) sane(json.decodeFromString(StoredState.serializer(), file.readText())) else null
            } catch (e: Exception) {
                null
            }
        }

    /** Writes [state] to [file], for another device to read. */
    suspend fun export(state: StoredState, file: File) = withContext(io) { file.writeText(json.encodeToString(StoredState.serializer(), state)) }

    private companion object {
        const val ONE_DAY_MS = 24L * 60 * 60 * 1000
        const val MAX_STATE_BYTES = 64L * 1024
    }

    /** Changes the state and writes it. Nothing is written for a document whose directory is gone. */
    suspend fun update(doc: String, change: (StoredState) -> StoredState) {
        val flow = state(doc)
        lock.withLock {
            val next = change(flow.value)
            if (next == flow.value) return@withLock
            flow.value = next
            withContext(io) {
                if (rootFor(doc).parentFile?.isDirectory ?: true) {
                    try {
                        writeAtomically(file(doc), json.encodeToString(StoredState.serializer(), next))
                    } catch (e: IOException) {
                        // The state is kept in memory for this run; the next change tries again.
                    }
                }
            }
        }
    }
}
