package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.model.PronunciationEntry
import io.github.benidrissa.lectio.model.PronunciationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class PronunciationRepositoryImpl(private val database: LectioDatabase) : PronunciationRepository {
    private val dao get() = database.pronunciations()

    /** Sorted by the written form, ignoring case. */
    override fun observe(): Flow<List<PronunciationEntry>> = dao.observe().map { rows -> rows.map { it.toModel() } }

    override suspend fun all(): List<PronunciationEntry> = dao.all().map { it.toModel() }

    /** Id 0 adds an entry; another id replaces the entry that has it. An entry with no written form is ignored. */
    override suspend fun save(entry: PronunciationEntry) {
        val written = entry.written.trim()
        if (written.isEmpty()) return
        dao.save(entry.copy(written = written, spoken = entry.spoken.trim(), language = entry.language?.trim()?.ifEmpty { null }).toEntity())
    }

    override suspend fun delete(id: Long) = dao.delete(id)
}
