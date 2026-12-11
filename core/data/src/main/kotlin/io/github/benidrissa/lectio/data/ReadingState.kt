package io.github.benidrissa.lectio.data

import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.SeenEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.BitSet

internal typealias Clock = () -> Long

/**
 * The reading position and the set of blocks seen, for every document the person has opened since the app started.
 *
 * The reader reports them all the time (every scroll, every block that comes on screen), so the calls only change this memory, and
 * the database is written at most once per [flushDelayMs] with the latest values (a trailing write: a burst of calls becomes one
 * write, and calls that change nothing cost nothing). Reads through the repository flush first, so they never see stale data.
 * [flush] is also called before a backup, when a document is deleted and when the app closes the storage.
 */
internal class ReadingStateTracker(
    private val database: LectioDatabase,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val flushDelayMs: Long = 250,
) {
    private class State(val blockCount: Int, val seen: BitSet, var position: Int) {
        var openedAt: Long? = null
        var positionDirty = false
        var seenDirty = false
    }

    private class Pending(
        val id: String,
        val position: Int?,
        val progress: Float,
        val openedAt: Long?,
        val seenBits: ByteArray?,
        val coverage: Float,
    )

    private val states = HashMap<String, State>()
    private val stateLock = Mutex()

    // Held while a batch is taken and written, so that two writers can never land their batches out of order.
    private val writeLock = Mutex()
    private var loop: Job? = null

    suspend fun setPosition(id: String, block: Int) {
        stateLock.withLock {
            val state = stateFor(id) ?: return
            state.position = block.coerceIn(0, maxOf(state.blockCount - 1, 0))
            state.openedAt = clock()
            state.positionDirty = true
            markDirty()
        }
    }

    suspend fun markSeen(id: String, blocks: Collection<Int>) {
        if (blocks.isEmpty()) return
        stateLock.withLock {
            val state = stateFor(id) ?: return
            var changed = false
            for (block in blocks) {
                if (block in 0 until state.blockCount && !state.seen.get(block)) {
                    state.seen.set(block)
                    changed = true
                }
            }
            if (changed) {
                state.seenDirty = true
                markDirty()
            }
        }
    }

    suspend fun seenBlocks(id: String): Set<Int> =
        stateLock.withLock {
            val state = stateFor(id) ?: return emptySet()
            BitSetSet(state.seen.clone() as BitSet)
        }

    /** Writes what is pending, and waits for a write that is already running. Cheap when nothing is pending. */
    suspend fun flush() {
        writeLock.withLock { write(stateLock.withLock { takeDirty() }) }
    }

    /**
     * Runs [change], which rewrites the stored reading state of the document [id] from outside (the synchronisation), with nothing
     * of the reader in between: what was waiting is written first, the reader's calls wait while [change] runs, and the memory of
     * the document is dropped, so that the reader's next call starts from what [change] stored.
     */
    suspend fun <T> replacing(id: String, change: suspend () -> T): T =
        writeLock.withLock {
            stateLock.withLock {
                write(takeDirty())
                try {
                    change()
                } finally {
                    states.remove(id)
                }
            }
        }

    /** Drops the memory of a document that is being deleted. Waits for a write in progress, so that nothing lands after the delete. */
    suspend fun forget(id: String) {
        writeLock.withLock { stateLock.withLock { states.remove(id) } }
    }

    private suspend fun stateFor(id: String): State? {
        states[id]?.let { return it }
        val base = database.documents().readingBase(id) ?: return null
        val seen = database.documents().seenBits(id)?.let { BitSet.valueOf(it) } ?: BitSet()
        if (seen.length() > base.blockCount) seen.clear(base.blockCount, seen.length())
        return State(base.blockCount, seen, base.lastBlock).also { states[id] = it }
    }

    private fun markDirty() {
        if (loop == null) loop = scope.launch { runLoop() }
    }

    private suspend fun runLoop() {
        while (true) {
            delay(flushDelayMs)
            val finished =
                writeLock.withLock {
                    // Nothing left to write: stop the loop here, under the lock, so that the next change starts a new one.
                    val batch = stateLock.withLock { takeDirty().also { if (it.isEmpty()) loop = null } }
                    write(batch)
                    batch.isEmpty()
                }
            if (finished) return
        }
    }

    // Called with stateLock held.
    private fun takeDirty(): List<Pending> {
        val batch = ArrayList<Pending>()
        for ((id, state) in states) {
            if (!state.positionDirty && !state.seenDirty) continue
            val blocks = state.blockCount
            batch +=
                Pending(
                    id = id,
                    position = if (state.positionDirty) state.position else null,
                    progress = if (blocks <= 1) 0f else state.position.toFloat() / (blocks - 1),
                    openedAt = state.openedAt,
                    seenBits = if (state.seenDirty) state.seen.toByteArray() else null,
                    coverage = if (blocks == 0) 0f else state.seen.cardinality().toFloat() / blocks,
                )
            state.positionDirty = false
            state.seenDirty = false
        }
        return batch
    }

    // A failed write (disk full, document deleted meanwhile) is dropped: the next change writes the whole state again.
    private suspend fun write(batch: List<Pending>) {
        for (item in batch) {
            try {
                database.withTransaction {
                    val documents = database.documents()
                    if (item.position != null) documents.updatePosition(item.id, item.position, item.progress, item.openedAt ?: clock())
                    if (item.seenBits != null) {
                        documents.updateCoverage(item.id, item.coverage)
                        documents.putSeen(SeenEntity(item.id, item.seenBits))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // see above
            }
        }
    }

    /** A read-only view of a bit set as a set of numbers: compact, and `contains` is a bit test. */
    private class BitSetSet(private val bits: BitSet) : AbstractSet<Int>() {
        override val size: Int get() = bits.cardinality()

        override fun contains(element: Int): Boolean = element >= 0 && bits.get(element)

        override fun iterator(): Iterator<Int> =
            object : Iterator<Int> {
                private var next = bits.nextSetBit(0)

                override fun hasNext(): Boolean = next >= 0

                override fun next(): Int {
                    if (next < 0) throw NoSuchElementException()
                    val value = next
                    next = bits.nextSetBit(value + 1)
                    return value
                }
            }
    }
}
