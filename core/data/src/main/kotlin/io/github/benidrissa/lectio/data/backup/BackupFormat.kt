package io.github.benidrissa.lectio.data.backup

import io.github.benidrissa.lectio.data.DocumentFiles
import io.github.benidrissa.lectio.data.db.DocumentEntity
import io.github.benidrissa.lectio.data.db.PronunciationEntity
import io.github.benidrissa.lectio.data.db.QuestionEntity
import io.github.benidrissa.lectio.data.db.RecallEntity
import io.github.benidrissa.lectio.data.db.ReviewCardEntity
import io.github.benidrissa.lectio.data.db.ReviewLogEntity
import io.github.benidrissa.lectio.data.db.SessionEntity
import io.github.benidrissa.lectio.model.AppSettings
import kotlinx.serialization.Serializable

/**
 * The payload of a backup is a ZIP with, first, `rows.json` (this class) and then `documents/<id>/<file>` for each document:
 * `content.json`, `original.pdf`, `cover.<ext>`, `images/...`, `translations/...` (only `.json` files, at most three
 * levels deep: what a translation cost the person is not thrown away by a new phone) and `key-sentences.json` (the sentences an
 * AI chose for the skim mode, for the same reason), exactly as they are on the phone.
 *
 * The rows are the database rows as they are stored. Rows carry the ids of this phone's database: on import, documents keep their
 * id (it names their directory) and every other id is replaced by a new one, with the links between rows remapped.
 */
@Serializable
internal class BackupRows(
    /** Version of this row format, independent of the container's version. */
    val format: Int = FORMAT,
    val createdAt: Long = 0,
    val documents: List<DocumentEntity> = emptyList(),
    val seen: List<SeenRow> = emptyList(),
    val sessions: List<SessionEntity> = emptyList(),
    val questions: List<QuestionEntity> = emptyList(),
    val recalls: List<RecallEntity> = emptyList(),
    val cards: List<ReviewCardEntity> = emptyList(),
    val reviewLog: List<ReviewLogEntity> = emptyList(),
    val pronunciation: List<PronunciationEntity> = emptyList(),
    val settings: AppSettings = AppSettings(),
) {
    companion object {
        const val FORMAT = 1
    }
}

/** The seen-blocks bit set of a document, in Base64 so that the rows stay plain JSON. */
@Serializable
internal class SeenRow(val documentId: String, val bits: String)

internal object BackupLayout {
    const val ROWS = "rows.json"
    private const val DOCUMENTS = "documents/"

    fun entryName(documentId: String, relative: String): String = "$DOCUMENTS$documentId/$relative"

    /** Splits `documents/<id>/<relative>`. Null for any other name, an unsafe id, or a file that a document does not have. */
    fun parse(entryName: String): Pair<String, String>? {
        if (!entryName.startsWith(DOCUMENTS)) return null
        val rest = entryName.removePrefix(DOCUMENTS)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val id = rest.substring(0, slash)
        val relative = rest.substring(slash + 1)
        return if (DocumentFiles.isSafeId(id) && isDocumentFile(relative)) id to relative else null
    }

    /** True for the files a document directory is made of. Anything else is neither written nor read, whatever a file claims. */
    fun isDocumentFile(relative: String): Boolean {
        if (relative.isEmpty() || relative.startsWith("/") || '\\' in relative) return false
        val parts = relative.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
        return when (parts[0]) {
            DocumentFiles.CONTENT, DocumentFiles.ORIGINAL, DocumentFiles.KEY_SENTENCES, DocumentFiles.SOCRATIC, DocumentFiles.PICTURES -> parts.size == 1
            // The pictures the reader joined to an answer: `<reference>.jpg`, the reference being what the app itself hands out.
            DocumentFiles.PICTURES_DIRECTORY -> parts.size == 2 && ANSWER_PICTURE.matches(parts[1])
            DocumentFiles.IMAGES -> parts.size >= 2
            // state.json, <direction>/glossary.json, <direction>/<engine>/<n>.json: names of letters, digits, dot, dash and underscore.
            DocumentFiles.TRANSLATIONS -> parts.size in 2..4 && parts.drop(1).all { TRANSLATION_PART.matches(it) } && parts.last().endsWith(".json")
            else -> parts.size == 1 && COVER.matches(parts[0])
        }
    }

    private val TRANSLATION_PART = Regex("[A-Za-z0-9._-]{1,40}")
    private val ANSWER_PICTURE = Regex("[a-z0-9]{8,32}\\.jpg")

    val COVER = Regex("cover\\.[A-Za-z0-9]{1,5}")
}
