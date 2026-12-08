package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.LlmClient
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.QuestionStore
import io.github.benidrissa.lectio.model.RecallResult
import io.github.benidrissa.lectio.model.RecallStore
import io.github.benidrissa.lectio.model.ReviewCard
import io.github.benidrissa.lectio.model.ReviewGrade
import io.github.benidrissa.lectio.model.ReviewRepository
import io.github.benidrissa.lectio.model.ReviewScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeDocuments : DocumentRepository {
    private val infos = LinkedHashMap<String, DocumentInfo>()
    private val contents = HashMap<String, DocumentContent>()
    private val all = MutableStateFlow<List<DocumentInfo>>(emptyList())

    fun put(info: DocumentInfo, content: DocumentContent) {
        infos[info.id] = info
        contents[info.id] = content
        all.value = infos.values.toList()
    }

    override fun observeAll(): Flow<List<DocumentInfo>> = all

    override fun observe(id: String): Flow<DocumentInfo?> = all.map { list -> list.firstOrNull { it.id == id } }

    override suspend fun get(id: String): DocumentInfo? = infos[id]

    override suspend fun content(id: String): DocumentContent = contents[id] ?: throw NoSuchElementException(id)

    override fun imagePath(id: String, relative: String): String = "/images/$id/$relative"

    override suspend fun add(document: NewDocument): DocumentInfo = throw UnsupportedOperationException("not used by the quiz module")

    override suspend fun setPosition(id: String, block: Int) = Unit

    override suspend fun markSeen(id: String, blocks: Collection<Int>) = Unit

    override suspend fun seenBlocks(id: String): Set<Int> = emptySet()

    override suspend fun setDocType(id: String, type: DocType?) = Unit

    override suspend fun setLanguage(id: String, language: String) = Unit

    override suspend fun setFinished(id: String, finished: Boolean) = Unit

    override suspend fun rename(id: String, title: String) = Unit

    override suspend fun delete(id: String) {
        infos.remove(id)
        contents.remove(id)
        all.value = infos.values.toList()
    }
}

class FakeQuestionStore : QuestionStore {
    private val items = MutableStateFlow<List<Question>>(emptyList())
    private var nextId = 1L
    var inserts = 0
        private set

    override fun observe(documentId: String): Flow<List<Question>> = items.map { list -> list.filter { it.documentId == documentId } }

    override suspend fun list(documentId: String): List<Question> = items.value.filter { it.documentId == documentId }

    override suspend fun get(id: Long): Question? = items.value.firstOrNull { it.id == id }

    override suspend fun insert(questions: List<Question>): List<Question> {
        inserts++
        val stored = questions.map { it.copy(id = nextId++) }
        items.value = items.value + stored
        return stored
    }

    override suspend fun update(question: Question) {
        items.value = items.value.map { if (it.id == question.id) question else it }
    }

    override suspend fun deleteForDocument(documentId: String) {
        items.value = items.value.filter { it.documentId != documentId }
    }

    fun all(): List<Question> = items.value
}

class FakeRecallStore : RecallStore {
    private val items = MutableStateFlow<List<RecallResult>>(emptyList())
    private var nextId = 1L

    override fun observe(documentId: String): Flow<List<RecallResult>> = items.map { list -> list.filter { it.documentId == documentId } }

    override suspend fun insert(result: RecallResult): RecallResult {
        val stored = result.copy(id = nextId++)
        items.value = items.value + stored
        return stored
    }

    override suspend fun latest(documentId: String): RecallResult? = items.value.lastOrNull { it.documentId == documentId }

    fun all(): List<RecallResult> = items.value
}

class FakeReviews : ReviewRepository {
    val cards = MutableStateFlow<List<ReviewCard>>(emptyList())
    val removed = ArrayList<Long>()

    override fun observeAll(): Flow<List<ReviewCard>> = cards

    override suspend fun due(now: Long): List<ReviewCard> = cards.value.filter { it.dueAt <= now }.sortedBy { it.dueAt }

    override suspend fun dueCount(now: Long): Int = due(now).size

    override suspend fun createForDocument(documentId: String, now: Long): Int = 0

    override suspend fun review(cardId: Long, grade: ReviewGrade, now: Long) {
        cards.value = cards.value.map { if (it.id == cardId) ReviewScheduler.next(it, grade, now) else it }
    }

    override suspend fun remove(cardId: Long) {
        removed.add(cardId)
        cards.value = cards.value.filter { it.id != cardId }
    }

    override suspend fun nextDueAt(): Long? = cards.value.minOfOrNull { it.dueAt }
}

/** A model whose answers the test decides. [respond] may throw an [io.github.benidrissa.lectio.model.LlmException]. */
class ScriptedLlm(var kind: AiEngineKind? = null, var respond: (LlmRequest) -> String = { "" }) : LlmClient {
    val requests = ArrayList<LlmRequest>()

    override suspend fun ready(): AiEngineKind? = kind

    override suspend fun complete(request: LlmRequest): LlmReply {
        requests.add(request)
        return LlmReply(respond(request), kind ?: AiEngineKind.LOCAL_MODEL, "scripted")
    }
}
