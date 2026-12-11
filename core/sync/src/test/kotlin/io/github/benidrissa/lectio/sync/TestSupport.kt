package io.github.benidrissa.lectio.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.benidrissa.lectio.data.LectioData
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncReport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** A no-break space, which French typography puts before `:`, `?` and `%`. */
internal const val NB = "\u00A0"

/**
 * A Drive folder in memory, shared by the "devices" of a test. It keeps what the real one keeps: the content of each file, its
 * marks, an MD5 that changes with the content, a bin. It counts the writes, so that a test can say "this pass wrote nothing".
 */
internal class FakeRemote(private val account: SyncAccount = SyncAccount("lectrice@example.org", "Une lectrice")) : RemoteStore {
    private class Stored(var file: RemoteFile, var bytes: ByteArray)

    private val files = LinkedHashMap<String, Stored>()
    private var nextId = 1
    private var folder: String? = null
    val trashed = ArrayList<RemoteFile>()

    /** Every write, in order: "create state doc", "update settings", "upload book doc", "trash book doc". */
    val writes = ArrayList<String>()

    /** When set, the next calls throw it. */
    var failure: RemoteException? = null

    /** When set, asking whose Drive it is throws it, and nothing else does. */
    var accountFailure: RemoteException? = null

    /** When set, called before each book is sent or received: a test changes something "meanwhile", or throws. */
    var beforeBook: ((RemoteFile?) -> Unit)? = null

    private fun check() {
        failure?.let { throw it }
    }

    private fun md5(bytes: ByteArray): String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun newId(): String = "file-${nextId++}"

    fun all(): List<RemoteFile> = files.values.map { it.file }

    fun stateOf(document: String): RemoteFile? = all().firstOrNull { it.kind == RemoteKind.STATE && it.document == document }

    fun bookOf(document: String): RemoteFile? = all().firstOrNull { it.kind == RemoteKind.BOOK && it.document == document }

    fun settingsFile(): RemoteFile? = all().firstOrNull { it.kind == RemoteKind.SETTINGS }

    fun text(file: RemoteFile): String = files.getValue(file.id).bytes.toString(Charsets.UTF_8)

    /** Replaces the content of a file as another device would. */
    fun overwrite(file: RemoteFile, bytes: ByteArray) {
        val stored = files.getValue(file.id)
        stored.bytes = bytes
        stored.file = stored.file.copy(md5 = md5(bytes), size = bytes.size.toLong())
    }

    /** The person throws the whole folder away in Drive. */
    fun throwFolderAway() {
        files.clear()
        folder = null
    }

    override suspend fun account(): SyncAccount {
        check()
        accountFailure?.let { throw it }
        return account
    }

    /** The folder each call to [openFolder] was told this device used last. */
    val knownFolders = ArrayList<String?>()

    override suspend fun openFolder(known: String?): String {
        check()
        knownFolders += known
        return folder ?: newId().also { folder = it }
    }

    /** When set, called before the folder is listed: a test holds a pass there for as long as it wants. */
    var beforeList: (suspend () -> Unit)? = null

    /** When set, called before each write of a small file, and may throw: "the network drops at that very moment". */
    var beforeWrite: ((kind: RemoteKind?) -> Unit)? = null

    override suspend fun list(folderId: String): List<RemoteFile> {
        check()
        beforeList?.invoke()
        return if (folderId == folder) all() else emptyList()
    }

    /** When set, called before each small file is read: a test does something "while the pass talks to the Drive". */
    var beforeRead: (suspend (RemoteFile) -> Unit)? = null

    override suspend fun read(file: RemoteFile): ByteArray {
        check()
        beforeRead?.invoke(file)
        return files[file.id]?.bytes ?: throw RemoteException(RemoteFailure.NOT_FOUND, "gone")
    }

    override suspend fun download(file: RemoteFile, target: File) {
        check()
        beforeBook?.invoke(file)
        val stored = files[file.id] ?: throw RemoteException(RemoteFailure.NOT_FOUND, "gone")
        target.parentFile?.mkdirs()
        target.writeBytes(stored.bytes)
    }

    override suspend fun create(folderId: String, name: String, kind: RemoteKind, document: String?, bytes: ByteArray): RemoteFile {
        check()
        val file = RemoteFile(newId(), name, kind, document, deleted = false, md5 = md5(bytes), size = bytes.size.toLong(), createdTime = "2026-12-11T10:00:%02d.000Z".format(nextId % 60))
        files[file.id] = Stored(file, bytes)
        writes += "create ${kind.tag} ${document.orEmpty()}".trim()
        return file
    }

    override suspend fun update(file: RemoteFile, bytes: ByteArray, deleted: Boolean?): RemoteFile {
        check()
        val stored = files[file.id] ?: throw RemoteException(RemoteFailure.NOT_FOUND, "gone")
        beforeWrite?.invoke(stored.file.kind)
        stored.bytes = bytes
        // As in Drive: a mark that the request does not name stays as it is.
        stored.file = stored.file.copy(md5 = md5(bytes), size = bytes.size.toLong(), deleted = deleted ?: stored.file.deleted)
        writes += "update ${stored.file.kind?.tag} ${stored.file.document.orEmpty()}".trim()
        return stored.file
    }

    override suspend fun upload(folderId: String, name: String, document: String, archive: File): RemoteFile {
        check()
        beforeBook?.invoke(null)
        val bytes = archive.readBytes()
        val file = RemoteFile(newId(), name, RemoteKind.BOOK, document, deleted = false, md5 = md5(bytes), size = bytes.size.toLong(), createdTime = "2026-12-11T11:00:%02d.000Z".format(nextId % 60))
        files[file.id] = Stored(file, bytes)
        writes += "upload book $document"
        return file
    }

    override suspend fun trash(file: RemoteFile) {
        check()
        files.remove(file.id)?.let { trashed += it.file }
        writes += "trash ${file.kind?.tag} ${file.document.orEmpty()}".trim()
    }
}

/** A box with a key held in memory: a unit test has no Android Keystore. Each box has its own key, as each phone has. */
internal class SoftwareBox(private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : AesGcmBox(key = { key }) {
    /** True: the key storage is busy, as a phone's can be just after it started. Nothing can be opened or sealed meanwhile. */
    @Volatile var busy = false

    /** True: the key itself can no longer seal anything, until it is thrown away and made again. */
    @Volatile var broken = false
    var resets = 0

    /** True: nothing can be sealed, whatever is tried. Opening still works. */
    @Volatile var sealingRefused = false

    override fun seal(plain: ByteArray): ByteArray {
        if (busy || sealingRefused) throw IllegalStateException("Keystore operation failed")
        if (broken) throw java.security.InvalidKeyException("Key is unusable")
        return super.seal(plain)
    }

    override fun reset() {
        resets++
        broken = false
    }

    override fun open(sealed: ByteArray): ByteArray {
        if (busy) throw IllegalStateException("Keystore operation failed")
        return super.open(sealed)
    }
}

/** One device of the person: its own storage, its own ledger, and the folder it shares with the others. */
internal class Device(
    val name: String,
    val data: LectioData,
    val directory: File,
    remote: RemoteStore,
    clock: () -> Long,
) {
    var unmetered = true
    val ledgers = LedgerStore(File(directory, "sync/ledger.json"))
    val engine = SyncEngine(data.sync, data.pronunciation, remote, ledgers, File(directory, "sync-work"), clock, { unmetered }, name)

    suspend fun sync(wifiOnly: Boolean = false): SyncReport = engine.run(wifiOnly)

    suspend fun library(): List<DocumentInfo> = data.documents.observeAll().first()
}

/** Shared set-up: a temporary directory per test, a folder in memory, and every storage closed afterwards. */
internal abstract class SyncTestBase {
    @get:Rule val folder = TemporaryFolder()

    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected val remote = FakeRemote()
    protected var now = 1_800_000_000_000L
    private val opened = ArrayList<LectioData>()

    protected fun device(name: String, remote: RemoteStore = this.remote): Device {
        val directory = folder.newFolder(name)
        val data = LectioData.createForTest(context, directory).also { opened += it }
        return Device(name, data, directory, remote) { now }
    }

    @After
    fun closeStorages() {
        runBlocking { opened.forEach { runCatching { it.close() } } }
    }

    protected suspend fun Device.add(title: String = "Un livre", blocks: Int = 10, withFiles: Boolean = false): DocumentInfo =
        data.documents.add(newDocument(title, blocks, withFiles))

    protected fun newDocument(title: String, blocks: Int, withFiles: Boolean): NewDocument {
        val work = folder.newFolder()
        val images =
            if (withFiles) {
                File(work, "images").apply {
                    mkdirs()
                    File(this, "pic1.png").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
                    File(this, "cover.jpg").writeBytes(byteArrayOf(9, 8, 7))
                }
            } else {
                null
            }
        val original = if (withFiles) File(work, "source.pdf").apply { writeBytes("%PDF-1.4 un faux original".toByteArray()) } else null
        return NewDocument(
            title = title,
            author = "Une autrice",
            language = "fr",
            format = if (withFiles) DocFormat.PDF else DocFormat.EPUB,
            source = SourceKind.FILE,
            sourceLabel = "$title.pdf",
            detectedType = DocType.SCIENTIFIC_ARTICLE,
            stats = DocStats(wordCount = 120, sectionCount = 1, headingCount = 1, paragraphCount = blocks - 1),
            pageCount = if (withFiles) 12 else null,
            content = sampleContent(blocks, image = if (withFiles) "pic1.png" else null),
            warnings = emptySet(),
            imagesDir = images,
            cover = if (withFiles) "cover.jpg" else null,
            original = original,
        )
    }
}

/** A small document in French: one heading, then paragraphs. */
internal fun sampleContent(blocks: Int = 10, image: String? = null): DocumentContent {
    val list =
        List(blocks) { index ->
            when {
                index == 0 -> Block(index, BlockKind.HEADING, "Titre du document", listOf(0), level = 1)
                image != null && index == 2 -> Block(index, BlockKind.IMAGE, "Schéma", listOf(0), image = image)
                else -> Block(index, BlockKind.PARAGRAPH, "Paragraphe numéro $index. Il contient deux phrases, dont une avec des accents.", listOf(0, 24))
            }
        }
    return DocumentContent(
        blocks = list,
        sections = listOf(Section(0, "Titre du document", 1, SectionRole.BODY, 0, (blocks - 1).coerceAtLeast(0), blocks * 12)),
    )
}
