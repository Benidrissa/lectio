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
import io.github.benidrissa.lectio.model.DocumentWork
import io.github.benidrissa.lectio.model.LibraryWork
import io.github.benidrissa.lectio.model.NewDocument
import io.github.benidrissa.lectio.model.PortableSecret
import io.github.benidrissa.lectio.model.SecretsPort
import io.github.benidrissa.lectio.model.Section
import io.github.benidrissa.lectio.model.SectionRole
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.model.SyncAccount
import io.github.benidrissa.lectio.model.SyncReport
import io.github.benidrissa.lectio.model.WorkMerge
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

    fun workOf(document: String): RemoteFile? = all().firstOrNull { it.kind == RemoteKind.WORK && it.document == document }

    fun secretsFile(): RemoteFile? = all().firstOrNull { it.kind == RemoteKind.SECRETS }

    fun historyOf(document: String): RemoteFile? = all().firstOrNull { it.kind == RemoteKind.HISTORY && it.document == document }

    fun bytes(file: RemoteFile): ByteArray = files.getValue(file.id).bytes

    /** How many times the content of a file was asked for, small or big. */
    var reads = 0

    /** Puts a file in the folder as another device, or another version of the app, would. */
    fun put(name: String, kind: RemoteKind, document: String?, bytes: ByteArray, seal: String? = null, createdTime: String = "2026-12-11T09:00:%02d.000Z".format(nextId % 60)): RemoteFile {
        val file = RemoteFile(newId(), name, kind, document, deleted = false, md5 = md5(bytes), size = bytes.size.toLong(), createdTime = createdTime, seal = seal)
        files[file.id] = Stored(file, bytes)
        return file
    }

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
        reads++
        return files[file.id]?.bytes ?: throw RemoteException(RemoteFailure.NOT_FOUND, "gone")
    }

    override suspend fun download(file: RemoteFile, target: File) {
        check()
        if (file.kind == RemoteKind.BOOK) beforeBook?.invoke(file)
        reads++
        val stored = files[file.id] ?: throw RemoteException(RemoteFailure.NOT_FOUND, "gone")
        target.parentFile?.mkdirs()
        target.writeBytes(stored.bytes)
        afterDownload?.invoke(file, target)
    }

    /** When set, called once a file has been written to the device: a test makes the device's own storage misbehave. */
    var afterDownload: ((RemoteFile, File) -> Unit)? = null

    override suspend fun create(folderId: String, name: String, kind: RemoteKind, document: String?, bytes: ByteArray, seal: String?): RemoteFile {
        check()
        val file = RemoteFile(newId(), name, kind, document, deleted = false, md5 = md5(bytes), size = bytes.size.toLong(), createdTime = "2026-12-11T10:00:%02d.000Z".format(nextId % 60), seal = seal)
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

    override suspend fun upload(folderId: String, name: String, document: String, archive: File, kind: RemoteKind, replace: RemoteFile?): RemoteFile {
        check()
        if (kind == RemoteKind.BOOK) beforeBook?.invoke(null)
        val bytes = archive.readBytes()
        if (replace != null) {
            // As in Drive: the file keeps its id, its marks and its date; its content and its name change.
            val stored = files[replace.id] ?: throw RemoteException(RemoteFailure.NOT_FOUND, "gone")
            stored.bytes = bytes
            stored.file = stored.file.copy(name = name, md5 = md5(bytes), size = bytes.size.toLong())
            writes += "replace ${kind.tag} $document"
            return stored.file
        }
        val file = RemoteFile(newId(), name, kind, document, deleted = false, md5 = md5(bytes), size = bytes.size.toLong(), createdTime = "2026-12-11T11:00:%02d.000Z".format(nextId % 60))
        files[file.id] = Stored(file, bytes)
        writes += "upload ${kind.tag} $document"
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

/**
 * Something an AI wrote, in memory: lines kept for each document, merged by adding those the other side has. It stands for a
 * part of the app that keeps paid work, and counts what the synchronisation asks of it.
 */
internal class FakeWork(override val name: String = "notes") : DocumentWork {
    val kept = HashMap<String, MutableSet<String>>()
    var merges = 0
    var exports = 0

    /** When set, [export] also writes this many bytes that do not compress: a work too heavy for a metered network. */
    var ballast = 0

    /** When set, the next [merge] throws it. */
    var failure: Exception? = null

    /** Lines this device never takes from another one, though it sends its own: two devices that do not agree on what is acceptable. */
    var refused: (String) -> Boolean = { false }

    /** Lines this device keeps and does not send: they change its stamp, and are not worth a file. */
    var unsent: (String) -> Boolean = { false }

    fun add(document: String, vararg lines: String) {
        kept.getOrPut(document) { HashSet() }.addAll(lines)
    }

    fun of(document: String): Set<String> = kept[document].orEmpty()

    override suspend fun stamp(documentId: String): String = of(documentId).sorted().joinToString(",")

    override suspend fun export(documentId: String, directory: File) {
        exports++
        val lines = of(documentId).filterNot(unsent)
        if (lines.isEmpty()) return
        File(directory, "lines.txt").writeText(lines.sorted().joinToString("\n"))
        if (ballast > 0) File(directory, "ballast.bin").writeBytes(ByteArray(ballast).also { java.util.Random(7).nextBytes(it) })
    }

    override suspend fun merge(documentId: String, directory: File): WorkMerge {
        merges++
        failure?.let { throw it }
        val theirs = File(directory, "lines.txt").takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.toSet().orEmpty()
        val wanted = theirs.filterNot(refused)
        val took = wanted.isNotEmpty() && kept.getOrPut(documentId) { HashSet() }.addAll(wanted)
        return WorkMerge(took = took, ahead = (of(documentId).filterNot(unsent) - theirs).isNotEmpty())
    }
}

/** A log kept for the person as a whole, in memory: lines, part by part. */
internal class FakeJournal(override val name: String = "carnet") : LibraryWork {
    val kept = java.util.TreeMap<String, MutableSet<String>>()

    /** True: this device cannot read its own log (its file is damaged). */
    var broken = false

    fun add(part: String, vararg lines: String) {
        kept.getOrPut(part) { HashSet() }.addAll(lines)
    }

    fun of(part: String): Set<String> = kept[part].orEmpty()

    override suspend fun parts(): List<String> {
        if (broken) throw IllegalStateException("the log cannot be read")
        return kept.keys.toList()
    }

    override suspend fun stamp(documentId: String): String = of(documentId).sorted().joinToString(",")

    override suspend fun export(documentId: String, directory: File) {
        val lines = of(documentId)
        if (lines.isNotEmpty()) File(directory, "lines.txt").writeText(lines.sorted().joinToString("\n"))
    }

    override suspend fun merge(documentId: String, directory: File): WorkMerge {
        if (broken) throw IllegalStateException("the log cannot be read")
        val theirs = File(directory, "lines.txt").takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.toSet().orEmpty()
        val took = theirs.isNotEmpty() && kept.getOrPut(documentId) { HashSet() }.addAll(theirs)
        return WorkMerge(took = took, ahead = (of(documentId) - theirs).isNotEmpty())
    }
}

/** Who keeps the key of the cloud AI on a device, in memory. */
internal class FakeSecrets(var value: String? = null, var at: Long = 0) : SecretsPort {
    /** True: the device's key storage refuses to keep anything. */
    var refusing = false

    /** True: the key cannot even be read just now. */
    var unreadable = false
    var adopted = 0

    override suspend fun cloudKey(): PortableSecret {
        if (unreadable) throw IllegalStateException("Keystore operation failed")
        return PortableSecret(value, at)
    }

    override suspend fun adoptCloudKey(secret: PortableSecret): Boolean {
        if (refusing) return false
        adopted++
        value = secret.value
        at = secret.at
        return true
    }
}

/** One device of the person: its own storage, its own ledger, and the folder it shares with the others. */
internal class Device(
    val name: String,
    val data: LectioData,
    val directory: File,
    remote: RemoteStore,
    /** With it, the device keeps AI work beside the library's own; without, it synchronises as a device that keeps none does. */
    val notes: FakeWork? = null,
    val secrets: FakeSecrets? = null,
    /** Which of the library's own works this device knows: an older version of the app knows fewer. */
    knows: (DocumentWork) -> Boolean = { true },
    /** True for a device that carries what the person did with their documents; a version from before that one does not. */
    history: Boolean = false,
    /** The logs this device keeps for the person as a whole. */
    journals: List<LibraryWork> = emptyList(),
    clock: () -> Long,
) {
    var unmetered = true
    val ledgers = LedgerStore(File(directory, "sync/ledger.json"))
    val engine =
        SyncEngine(
            data.sync, data.pronunciation, remote, ledgers, File(directory, "sync-work"), clock, { unmetered }, name,
            if (notes == null) emptyList() else data.works.filter(knows) + notes, secrets, if (history) data.history else emptyList(), journals,
        )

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

    protected fun device(name: String, remote: RemoteStore = this.remote, history: Boolean = false, journals: List<LibraryWork> = emptyList()): Device {
        val directory = folder.newFolder(name)
        val data = LectioData.createForTest(context, directory).also { opened += it }
        return Device(name, data, directory, remote, history = history, journals = journals) { now }
    }

    /** A device that keeps what an AI wrote, and the key that paid for it. [knows] narrows it to what an older version carries. */
    protected fun smartDevice(name: String, key: String? = null, keyAt: Long = 0, history: Boolean = false, knows: (DocumentWork) -> Boolean = { true }): Device {
        val directory = folder.newFolder(name)
        val data = LectioData.createForTest(context, directory).also { opened += it }
        return Device(name, data, directory, remote, FakeWork(), FakeSecrets(key, keyAt), knows, history) { now }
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
