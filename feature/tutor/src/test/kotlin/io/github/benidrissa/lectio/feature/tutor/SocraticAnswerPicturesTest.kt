package io.github.benidrissa.lectio.feature.tutor

import io.github.benidrissa.lectio.model.AiPreference
import io.github.benidrissa.lectio.model.CloudFiles
import io.github.benidrissa.lectio.model.DocumentPictures
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.SocraticPicture
import io.github.benidrissa.lectio.model.SocraticPictureStore
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.tutor.Socratic
import io.github.benidrissa.lectio.tutor.SocraticLimits
import io.github.benidrissa.lectio.tutor.SocraticTutor
import io.github.benidrissa.lectio.tutor.SocraticUnits
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Keeps pictures in a directory of the test, under references it counts, and remembers what it was asked. */
internal class FakePictures(private val directory: File) : SocraticPictureStore {
    var known = DocumentPictures()
    val sources = ArrayList<String>()
    val waiting = ArrayList<File>()
    var unreadable = false
    var refuseKeep = false

    /** What was erased at once, how many times a visit let go of what nothing refers to, and what was said to be in use again. */
    val erased = ArrayList<String>()
    var pruned = 0
    val touched = ArrayList<String>()

    /** Run when a picture has just been kept: something that happens while the message is leaving. */
    var onKeep: (() -> Unit)? = null
    private var count = 0

    override suspend fun read(documentId: String): DocumentPictures = known

    override suspend fun prepare(source: String): File? {
        sources.add(source)
        if (unreadable) return null
        return File(directory, "waiting-${sources.size}.jpg").apply { writeText("jpeg ${sources.size}") }.also { waiting.add(it) }
    }

    override suspend fun keep(documentId: String, prepared: File): String? {
        if (refuseKeep || !prepared.isFile) {
            prepared.delete()
            return null
        }
        val reference = "%016x".format(++count)
        prepared.copyTo(file(documentId, reference), overwrite = true)
        prepared.delete()
        known = known.copy(pictures = known.pictures + (reference to SocraticPicture(width = 4, height = 3)))
        onKeep?.invoke()
        return reference
    }

    override fun file(documentId: String, reference: String): File = File(directory, "$reference.jpg")

    override suspend fun deposited(documentId: String, reference: String, fileId: String) {
        known = known.copy(pictures = known.pictures + (reference to (known.pictures[reference] ?: SocraticPicture()).copy(fileId = fileId)))
    }

    override suspend fun remove(documentId: String, references: Collection<String>) {
        references.forEach { file(documentId, it).delete() }
        erased.addAll(references)
        known = known.copy(pictures = known.pictures - references.toSet())
    }

    override suspend fun prune(documentId: String) {
        pruned++
    }

    override suspend fun touch(documentId: String, reference: String) {
        touched.add(reference)
    }
}

/** The reader joins a picture to an answer: it waits beside the field, leaves with the message, and never leaves by itself. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocraticAnswerPicturesTest {
    @get:Rule val temp = TemporaryFolder()

    private val graph = FakeGraph()
    private val ai = ScriptedAi(graph.ai)
    private val files = FakeFiles()
    private lateinit var pictures: FakePictures
    private val replies = ArrayDeque<String>()
    private var clock = 1_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        pictures = FakePictures(temp.root)
        graph.ai.set(CloudReady)
        ai.answer = { replies.removeFirstOrNull() ?: "Je lis : on gagne du temps. C'est cela.\n[idée 1/3]" }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModelOf(maxPictures: Int = 8): SocraticViewModel {
        val tutor = SocraticTutor(ai, SocraticLimits(maxPictures = maxPictures), phoneOnly = { graph.ai.status.value.preference == AiPreference.LOCAL_ONLY })
        val viewModel = SocraticViewModel(ArticleId, graph.documents, ai, graph.socratic, tutor, now = { clock++ }, cut = FineCut, files = files, pictures = pictures)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect { } }
        return viewModel
    }

    private suspend fun key(): String = SocraticUnits.of(graph.documents.content(ArticleId), FineCut).first().key

    /** A chapter under way: the tutor has spoken, the reader is to answer. */
    private suspend fun TestScope.started(maxPictures: Int = 8): SocraticViewModel {
        replies.add(FirstAnswer)
        val viewModel = viewModelOf(maxPictures)
        viewModel.open(key())
        viewModel.start()
        return viewModel
    }

    private suspend fun turns() = graph.socratic.read(ArticleId).chapters.getValue(key()).turns

    @Test
    fun `a picture that is chosen waits beside the field, and nothing is sent`() =
        runTest {
            val viewModel = started()
            val requests = ai.requests.size
            assertEquals(8, viewModel.state.value.open!!.picturesLeft)
            assertNull(viewModel.state.value.open!!.draftPicture)

            // A photo the screen wrote into its own file: read, then deleted.
            val photo = temp.newFile("photo.jpg").apply { writeText("raw") }
            viewModel.attach("file://${photo.path}", photo)
            assertEquals(listOf("file://${photo.path}"), pictures.sources)
            assertFalse(photo.exists())
            val first = pictures.waiting.single()
            assertEquals(first.path, viewModel.state.value.open!!.draftPicture)

            // Another one takes its place, and the first does not stay behind.
            viewModel.attach("content://picker/2")
            assertEquals(pictures.waiting[1].path, viewModel.state.value.open!!.draftPicture)
            assertFalse(first.exists())

            assertEquals(requests, ai.requests.size)
            assertTrue(files.deposits.isEmpty())
            assertTrue(pictures.known.pictures.isEmpty())
            assertEquals(2, turns().size)
        }

    @Test
    fun `the picture leaves with the message, kept with the document, deposited once, shown to the tutor and in the bubble`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            viewModel.onDraft("Voici mon calcul")
            viewModel.send()

            val reference = pictures.known.pictures.keys.single()
            assertFalse("the waiting file is gone", pictures.waiting.single().exists())
            assertTrue(pictures.file(ArticleId, reference).isFile)
            // Deposited as a picture, for thirty days, under a name that says nothing.
            assertEquals(listOf(Triple("reponse.jpg", 30, true)), files.deposits)
            assertEquals(listOf(CloudFiles.JPEG), files.types)
            assertEquals("file_1", pictures.known.pictures.getValue(reference).fileId)

            val request = ai.requests.last()
            assertEquals(listOf("file_1"), request.images.map { it.fileId })
            assertTrue(request.prompt.startsWith("Voici mon calcul\n\n[Application : image jointe à ce message (réf. $reference).]"))

            val kept = turns()
            assertEquals(4, kept.size)
            assertEquals("Voici mon calcul", kept[2].text)
            assertEquals(reference, Socratic.pictureOf(kept[2]))
            val open = viewModel.state.value.open!!
            assertEquals(pictures.file(ArticleId, reference).path, open.messages[1].picture)
            assertEquals("Voici mon calcul", open.messages[1].text)
            assertNull(open.draftPicture)
            assertEquals(7, open.picturesLeft)
            assertEquals("", viewModel.draft)

            // The next message sends no picture again: the earlier one is named where it was, and nothing is asked about it.
            viewModel.onDraft("Et ensuite ?")
            viewModel.send()
            assertEquals(1, files.deposits.size)
            assertTrue(files.asked.isEmpty())
            val next = ai.requests.last()
            assertTrue(next.images.isEmpty())
            assertEquals(listOf("file_1"), next.history.flatMap { it.images }.map { it.fileId })
        }

    @Test
    fun `a picture alone is an answer`() =
        runTest {
            val viewModel = started()
            // Nothing typed and nothing joined: nothing to send.
            viewModel.send()
            assertEquals(1, ai.requests.size)

            viewModel.attach("content://picker/1")
            viewModel.send()
            assertEquals(2, ai.requests.size)
            val kept = turns()
            assertEquals("", kept[2].text)
            val message = viewModel.state.value.open!!.messages[1]
            assertEquals("", message.text)
            assertTrue(message.picture != null)
            assertEquals(1, ai.requests.last().images.size)
        }

    @Test
    fun `when the answer fails the picture comes back beside the field with the message, and is not kept twice`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            viewModel.onDraft("Voici mon calcul")
            graph.ai.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            viewModel.send()

            val reference = pictures.known.pictures.keys.single()
            val open = viewModel.state.value.open!!
            assertEquals("Pas de réseau.", open.error?.message)
            assertEquals("Voici mon calcul", viewModel.draft)
            assertEquals(pictures.file(ArticleId, reference).path, open.draftPicture)
            // The message is not part of the conversation: only what the tutor said is on screen.
            assertEquals(2, turns().size)
            assertEquals(1, open.messages.size)

            graph.ai.failure = null
            viewModel.dismissError()
            viewModel.send()
            // The same picture, under the same reference: not kept again, said to be in use again (it must not be let go of
            // meanwhile), and its deposit asked about before it is named again.
            assertEquals(setOf(reference), pictures.known.pictures.keys)
            assertEquals(listOf(reference), pictures.touched)
            assertEquals(1, files.deposits.size)
            assertEquals(listOf("file_1"), files.asked)
            assertEquals(listOf("file_1"), ai.requests.last().images.map { it.fileId })
            assertEquals(reference, Socratic.pictureOf(turns()[2]))
            assertNull(viewModel.state.value.open!!.draftPicture)
        }

    @Test
    fun `a picture taken back is let go of, whether it was waiting or already kept`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            val waiting = pictures.waiting.single()
            viewModel.detach()
            assertFalse(waiting.exists())
            assertNull(viewModel.state.value.open!!.draftPicture)

            // Kept for a message that got no answer, then taken back: erased from the document.
            viewModel.attach("content://picker/2")
            viewModel.onDraft("Voici")
            graph.ai.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            viewModel.send()
            val reference = pictures.known.pictures.keys.single()
            viewModel.detach()
            assertTrue(pictures.known.pictures.isEmpty())
            assertEquals(listOf(reference), pictures.erased)
            assertFalse(pictures.file(ArticleId, reference).exists())
            assertNull(viewModel.state.value.open!!.draftPicture)
            // The message goes alone.
            graph.ai.failure = null
            viewModel.send()
            assertTrue(ai.requests.last().images.isEmpty())
            assertNull(Socratic.pictureOf(turns()[2]))
        }

    @Test
    fun `what cannot be read as a picture, or cannot be kept, is said and sends nothing`() =
        runTest {
            val viewModel = started()
            pictures.unreadable = true
            viewModel.attach("content://picker/1")
            assertTrue(viewModel.state.value.open!!.pictureProblem)
            assertNull(viewModel.state.value.open!!.draftPicture)
            viewModel.dismissPictureNotice()
            assertFalse(viewModel.state.value.open!!.pictureProblem)

            pictures.unreadable = false
            pictures.refuseKeep = true
            viewModel.attach("content://picker/2")
            viewModel.onDraft("Voici mon calcul")
            val requests = ai.requests.size
            viewModel.send()
            val open = viewModel.state.value.open!!
            assertTrue(open.pictureProblem)
            assertEquals("Voici mon calcul", viewModel.draft)
            assertEquals(requests, ai.requests.size)
            assertTrue(files.deposits.isEmpty())
            assertEquals(2, turns().size)
        }

    @Test
    fun `a chapter started again loses its pictures, and the one that was waiting`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            viewModel.onDraft("Voici mon calcul")
            viewModel.send()
            val reference = pictures.known.pictures.keys.single()
            viewModel.attach("content://picker/2")
            val waiting = pictures.waiting.last()

            viewModel.restart()
            assertTrue(pictures.known.pictures.isEmpty())
            assertEquals(listOf(reference), pictures.erased)
            assertFalse(pictures.file(ArticleId, reference).exists())
            assertFalse(waiting.exists())
            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.NEW, open.status)
            assertNull(open.draftPicture)
        }

    @Test
    fun `a chapter allows a few pictures, and a picture cannot be joined before the chapter has started`() =
        runTest {
            val fresh = viewModelOf()
            fresh.open(key())
            val early = temp.newFile("early.jpg")
            fresh.attach("file://${early.path}", early)
            assertTrue(pictures.sources.isEmpty())
            assertFalse("what the screen wrote does not stay behind", early.exists())

            val viewModel = started(maxPictures = 1)
            assertEquals(1, viewModel.state.value.open!!.picturesLeft)
            viewModel.attach("content://picker/1")
            viewModel.send()
            assertEquals(0, viewModel.state.value.open!!.picturesLeft)
            val asked = pictures.sources.size
            viewModel.attach("content://picker/2")
            assertEquals(asked, pictures.sources.size)
            assertNull(viewModel.state.value.open!!.draftPicture)
        }

    @Test
    fun `on a device the picture has not reached the bubble says so, and the tutor is asked without it`() =
        runTest {
            val first = started()
            first.attach("content://picker/1")
            first.onDraft("Voici mon calcul")
            first.send()
            val reference = pictures.known.pictures.keys.single()

            // The conversation came through the synchronisation; the picture has not come yet, and the service has erased its deposit.
            pictures.file(ArticleId, reference).delete()
            files.held.clear()
            val second = viewModelOf()
            second.open(key())
            val message = second.state.value.open!!.messages[1]
            assertNull(message.picture)
            assertTrue(message.pictureMissing)
            second.onDraft("Et ensuite ?")
            second.send()
            assertNull(second.state.value.open!!.error)
            assertEquals(1, files.deposits.size)
            val request = ai.requests.last()
            assertTrue(request.history.all { it.images.isEmpty() })
            // Its message still says that a picture was joined, and that the tutor is not shown it.
            assertTrue(request.history[2].text.contains("image jointe à ce message (réf. $reference)"))
            assertTrue(request.history[2].text.contains("n'est pas disponible cette fois"))
        }

    @Test
    fun `a deposit the service no longer keeps is made again from the picture`() =
        runTest {
            val first = started()
            first.attach("content://picker/1")
            first.onDraft("Voici mon calcul")
            first.send()

            files.held.clear()
            val second = viewModelOf()
            second.open(key())
            second.onDraft("Et ensuite ?")
            second.send()
            assertEquals(listOf("file_1"), files.asked)
            assertEquals(2, files.deposits.size)
            assertEquals("file_2", pictures.known.pictures.values.single().fileId)
            assertEquals(listOf("file_2"), ai.requests.last().history.flatMap { it.images }.map { it.fileId })
        }

    @Test
    fun `a picture is never sent for a person who chose the phone alone`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            viewModel.onDraft("Voici")
            graph.ai.set(CloudReady.copy(preference = AiPreference.LOCAL_ONLY))
            val requests = ai.requests.size
            viewModel.send()
            assertEquals(requests, ai.requests.size)
            assertTrue(files.deposits.isEmpty())
            assertTrue(pictures.known.pictures.isEmpty())
        }

    @Test
    fun `the choice of the phone alone made while a message is leaving stops its picture before it is deposited`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            viewModel.onDraft("Voici")
            val requests = ai.requests.size
            // The person turns the cloud off in the settings in the instant the picture is being kept.
            pictures.onKeep = { graph.ai.set(CloudReady.copy(preference = AiPreference.LOCAL_ONLY)) }
            viewModel.send()
            assertTrue(files.deposits.isEmpty())
            assertTrue(files.asked.isEmpty())
            assertEquals(requests, ai.requests.size)
            assertEquals(2, turns().size)
        }

    @Test
    fun `a picture kept for a message that was given up is not left behind`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            viewModel.onDraft("Voici mon calcul")
            // The deposit of the picture hangs; the person starts the chapter again meanwhile.
            files.gate = CompletableDeferred()
            viewModel.send()
            val reference = pictures.known.pictures.keys.single()
            assertTrue(viewModel.state.value.open!!.sendingPicture)
            viewModel.restart()
            assertEquals(listOf(reference), pictures.erased)
            assertTrue(pictures.known.pictures.isEmpty())
            assertFalse(pictures.file(ArticleId, reference).exists())
            assertTrue(files.deposits.isEmpty())
            val open = viewModel.state.value.open!!
            assertEquals(ChapterStatus.NEW, open.status)
            assertFalse(open.sendingPicture)
            assertNull(open.draftPicture)
        }

    @Test
    fun `the message that is leaving shows its picture from the first moment`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            val waiting = pictures.waiting.single().path
            files.gate = CompletableDeferred()
            var seenWhileKeeping: String? = null
            pictures.onKeep = { seenWhileKeeping = viewModel.state.value.open!!.messages.last().picture }
            viewModel.send()
            // Before it had a reference, the bubble showed the picture that was waiting; now it shows the one that is kept.
            assertEquals(waiting, seenWhileKeeping)
            val reference = pictures.known.pictures.keys.single()
            assertEquals(pictures.file(ArticleId, reference).path, viewModel.state.value.open!!.messages.last().picture)
            files.gate!!.complete(Unit)
            assertEquals(pictures.file(ArticleId, reference).path, viewModel.state.value.open!!.messages[1].picture)
        }

    @Test
    fun `each visit asks the store to let go of the pictures no message refers to`() =
        runTest {
            started()
            assertEquals(1, pictures.pruned)
            viewModelOf()
            assertEquals(2, pictures.pruned)
        }

    @Test
    fun `a picture that waited beside the field and is gone meanwhile is said to be, and the message does not leave without it`() =
        runTest {
            val viewModel = started()
            viewModel.attach("content://picker/1")
            viewModel.onDraft("Voici mon calcul")
            graph.ai.failure = LlmException(LlmFailure.NETWORK, "Pas de réseau.")
            viewModel.send()
            val reference = pictures.known.pictures.keys.single()

            // Days later, on the same screen: the picture was let go of meanwhile.
            pictures.file(ArticleId, reference).delete()
            graph.ai.failure = null
            val requests = ai.requests.size
            viewModel.dismissError()
            viewModel.send()
            val open = viewModel.state.value.open!!
            assertTrue(open.pictureProblem)
            assertEquals("Voici mon calcul", viewModel.draft)
            assertNull(open.draftPicture)
            assertEquals(requests, ai.requests.size)
            assertEquals(2, turns().size)
        }
}
