package io.github.benidrissa.lectio.data

import androidx.room.withTransaction
import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.data.db.QuestionEntity
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.QuestionKind
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * A question an AI wrote, as it travels between the person's devices: what the AI wrote, the passage that answers it, and whether
 * the person reported it as wrong. Never what the person answered: that is their history, which travels apart (see [HistoryWork]).
 */
@Serializable
internal data class TravellingQuestion(
    val section: Int = 0,
    val kind: String = "",
    val origin: String = "",
    val text: String = "",
    val answer: String = "",
    val block: Int = 0,
    val start: Int = 0,
    val end: Int = 0,
    val quote: String = "",
    val flagged: Boolean = false,
    val createdAt: Long = 0,
)

@Serializable
internal data class TravellingQuestions(val v: Int = 1, val questions: List<TravellingQuestion> = emptyList())

/**
 * The questions a model wrote for each document, as the synchronisation carries them from device to device (see [DocumentWork]):
 * a section whose questions were paid for on one device is not paid for again on another, since questions are only ever written
 * for a section that has none.
 *
 * Only the questions of a model travel. Those the built-in rules wrote cost nothing, and carried to a device where a model is
 * ready they would take the place of the better ones it would write. What the person did with a question (their guess, whether
 * the answer was shown, their review cards) does not travel here either: a question that arrives this way is a new one,
 * unanswered. It travels with the person's history, in a file of its own (see [HistoryWork]).
 *
 * Merging adds: a question the other device has and this one lacks is taken; nothing is removed. Two devices that both had
 * questions written for the same section, before either knew of the other's, both end with all of them. « Question incorrecte »
 * is the person's word on a question and follows it: reported on one device, it is reported on the others, and loses its card
 * there too.
 */
internal class QuestionWork(
    private val database: LectioDatabase,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DocumentWork {
    private val dao get() = database.questions()

    override val name: String = "questions"

    override suspend fun stamp(documentId: String): String {
        val now = dao.travelling(documentId)
        return if (now.count == 0) "" else "${now.count}:${now.newest ?: 0}:${now.flagged ?: 0}"
    }

    override suspend fun export(documentId: String, directory: File) {
        val blocks = database.documents().get(documentId)?.blockCount ?: return
        val questions = travelling(dao.list(documentId), blocks)
        if (questions.isEmpty()) return
        withContext(io) { File(directory, FILE).writeText(LectioJson.encodeToString(TravellingQuestions.serializer(), TravellingQuestions(questions = questions))) }
    }

    /**
     * What this device sends of [rows]: the questions of a model, and among them only those another device would take (see
     * [foreign]). A row no device would take is not sent and is not something this device is "ahead" with: two devices that
     * each held one would otherwise send their archive to each other for ever.
     */
    private fun travelling(rows: List<QuestionEntity>, blockCount: Int): List<TravellingQuestion> =
        rows.asSequence()
            .filter { it.origin in MODELS }
            .map { TravellingQuestion(it.section, it.kind, it.origin, it.text, it.answer, it.passageBlock, it.passageStart, it.passageEnd, it.quote, it.flagged, it.createdAt) }
            .filter { it.makesSense() && it.block < blockCount }
            .toList()
            .bounded()

    override suspend fun merge(documentId: String, directory: File): WorkMerge {
        val theirs = withContext(io) { foreign(File(directory, FILE)) }
        return database.withTransaction {
            // A document that is gone takes nothing, and nothing is kept for it.
            val document = database.documents().get(documentId) ?: return@withTransaction WorkMerge()
            val mine = dao.list(documentId)
            val here = HashMap<String, QuestionEntity>()
            for (row in mine) here.putIfAbsent(keyOf(row.section, row.text), row)
            var took = false
            val added = ArrayList<QuestionEntity>()
            val seen = HashSet<String>()
            for (question in theirs) {
                // A passage beyond the end of this text is not about this text.
                if (question.block >= document.blockCount) continue
                val key = keyOf(question.section, question.text)
                if (!seen.add(key)) continue
                val known = here[key]
                if (known == null) {
                    added += question.toRow(documentId)
                } else if (question.flagged && !known.flagged && known.origin in MODELS) {
                    // Reported on another device: it is the same question, and the person's word on it holds here too. A question
                    // of the rules that happens to say the same words was not the one reported: it keeps its card.
                    dao.update(known.copy(flagged = true))
                    database.reviews().deleteForQuestion(known.id)
                    took = true
                }
            }
            if (added.isNotEmpty()) {
                dao.insertAll(added)
                took = true
            }
            val there = theirs.associateBy { keyOf(it.section, it.text) }
            // What this device would send and the other side lacks: a question of a model, or the person's report of one.
            val ahead = travelling(mine, document.blockCount).any { row -> there[keyOf(row.section, row.text)].let { it == null || (row.flagged && !it.flagged) } }
            WorkMerge(took, ahead)
        }
    }

    /** What another device keeps, as its file says it. A question that does not make sense is left out alone; the others stay. */
    private fun foreign(file: File): List<TravellingQuestion> =
        try {
            if (!file.isFile || file.length() > MAX_BYTES) {
                emptyList()
            } else {
                val root = LectioJson.parseToJsonElement(file.readText()).jsonObject
                (root["questions"]?.jsonArray ?: JsonArray(emptyList()))
                    .asSequence()
                    // A file of millions of entries is not read to its end.
                    .take(MAX_ENTRIES)
                    .mapNotNull { element ->
                        try {
                            LectioJson.decodeFromJsonElement(TravellingQuestion.serializer(), element).takeIf { it.makesSense() }
                        } catch (_: Exception) {
                            null
                        }
                    }
                    .toList()
                    .bounded()
            }
        } catch (_: Exception) {
            emptyList()
        }

    /**
     * In the order every device uses, and no more than a document can hold: far more questions than any model writes for one
     * section were not written by the app. The same ones are kept whoever does the counting, which is what lets two devices agree.
     */
    private fun List<TravellingQuestion>.bounded(): List<TravellingQuestion> {
        val perSection = HashMap<Int, Int>()
        return sortedWith(ORDER).filter { perSection.merge(it.section, 1, Int::plus)!! <= MAX_PER_SECTION }.take(MAX_QUESTIONS)
    }

    private fun TravellingQuestion.makesSense(): Boolean =
        section in 0..MAX_INDEX && block in 0..MAX_INDEX && start >= 0 && end >= start && end - start <= MAX_TEXT &&
            text.isNotBlank() && text.length <= MAX_TEXT && answer.length <= MAX_TEXT && quote.length <= MAX_TEXT &&
            origin in MODELS && QuestionKind.entries.any { it.name == kind } && createdAt >= 0

    /** The question as a new row of this library: nobody has answered it here. */
    private fun TravellingQuestion.toRow(documentId: String): QuestionEntity =
        QuestionEntity(
            documentId = documentId,
            section = section,
            kind = kind,
            origin = origin,
            text = text,
            answer = answer,
            passageBlock = block,
            passageStart = start,
            passageEnd = end,
            quote = quote,
            flagged = flagged,
            createdAt = createdAt,
        )

    /** The same question on two devices: the same words about the same section. */
    private fun keyOf(section: Int, text: String): String = "$section\u0000$text"

    private companion object {
        const val FILE = "questions.json"

        /** Who writes a question that travels: a model, in the cloud or on the phone. Never the built-in rules. */
        val MODELS = setOf(AiEngineKind.CLOUD.name, AiEngineKind.LOCAL_MODEL.name)

        /** The order they are written and added in: by section, then as the text goes. The same on every device. */
        val ORDER: Comparator<TravellingQuestion> =
            compareBy<TravellingQuestion>({ it.section }, { it.block }, { it.start }, { it.createdAt }, { it.text })

        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_QUESTIONS = 20_000
        const val MAX_ENTRIES = 200_000
        const val MAX_PER_SECTION = 60
        const val MAX_TEXT = 4_000
        const val MAX_INDEX = 1_000_000
    }
}
