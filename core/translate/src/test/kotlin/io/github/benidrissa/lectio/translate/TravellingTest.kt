package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.WorkMerge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The translations follow the person from device to device: what was paid for on one is found on the other, nothing of it is lost
 * to a synchronisation, and what the person erased does not come back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TravellingTest {
    private val direction = TranslationDirection.FR_TO_EN
    private val content = numberedDoc(600, sentences = 2)

    /** A device: its own directory, and a store over it. A second store over the same directory is the same device after a restart. */
    private class Device(val dir: File = tempDir("device")) {
        val store = TranslationStore({ File(dir, it) }, { 7L }, Dispatchers.IO)

        fun restarted() = TranslationStore({ File(dir, it) }, { 7L }, Dispatchers.IO)
    }

    private fun entry(block: Int, text: String = "One. Two.", at: Long = 5, engine: AiEngineKind = AiEngineKind.CLOUD) =
        TranslatedBlock(block, text, listOf(0, 5), listOf(0, 1), engine = engine, model = "m", translatedAt = at)

    private suspend fun Device.put(block: Int, text: String = "One. Two.", at: Long = 5, engine: AiEngineKind = AiEngineKind.CLOUD) =
        store.put("doc", direction, content.blocks[block], entry(block, text, at, engine))

    private suspend fun Device.text(block: Int): String? = store.best("doc", direction, content.blocks[block])?.text

    /** What [this] device has is carried to [to], as a synchronisation carries it. */
    private suspend fun Device.carryTo(to: Device, erasedAt: Long = 0, forgetGlossary: Boolean = false, ignoreTheirGlossary: Boolean = false): WorkMerge {
        val archive = tempDir("archive")
        store.exportTo("doc", archive)
        return to.store.mergeFrom("doc", archive, erasedAt, forgetGlossary, ignoreTheirGlossary)
    }

    @Test
    fun `what was paid for on one device is found on the other, by both engines`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        phone.put(3)
        phone.put(300, "Far. Away.")
        phone.put(4, "By. Phone.", engine = AiEngineKind.LOCAL_MODEL)

        val first = phone.carryTo(tablet)

        assertTrue(first.took)
        assertFalse(first.ahead)
        assertEquals("One. Two.", tablet.text(3))
        assertEquals("Far. Away.", tablet.text(300))
        assertEquals(AiEngineKind.LOCAL_MODEL, tablet.store.best("doc", direction, content.blocks[4])!!.engine)
        // Kept for good: it is there after a restart.
        assertEquals("Far. Away.", tablet.restarted().best("doc", direction, content.blocks[300])!!.text)
        // And a second synchronisation has nothing to do, in either direction.
        assertEquals(WorkMerge(took = false, ahead = false), phone.carryTo(tablet))
        assertEquals(WorkMerge(took = false, ahead = false), tablet.carryTo(phone))
    }

    @Test
    fun `each device keeps what it had and takes what it lacked`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        phone.put(1)
        tablet.put(2, "Deux. Phrases.")

        val onTablet = phone.carryTo(tablet)
        assertTrue(onTablet.took)
        // The tablet holds a paragraph the phone's archive lacks: what it has is worth sending.
        assertTrue(onTablet.ahead)
        val onPhone = tablet.carryTo(phone)
        assertTrue(onPhone.took)
        assertFalse(onPhone.ahead)

        for (device in listOf(phone, tablet)) {
            assertEquals("One. Two.", device.text(1))
            assertEquals("Deux. Phrases.", device.text(2))
        }
    }

    @Test
    fun `a paragraph translated on both keeps the later translation, on both`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        phone.put(1, "First. Try.", at = 100)
        // The person asked for it again on the tablet, later.
        tablet.put(1, "Second. Try.", at = 900)

        // Whichever way the two meet first, both end with the later one.
        val onPhone = tablet.carryTo(phone)
        assertTrue(onPhone.took)
        assertFalse(onPhone.ahead)
        val onTablet = phone.carryTo(tablet)
        assertFalse(onTablet.took)
        assertFalse(onTablet.ahead)
        assertEquals("Second. Try.", phone.text(1))
        assertEquals("Second. Try.", tablet.text(1))
    }

    @Test
    fun `the older translation never replaces the later one, and says it has more to give`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        phone.put(1, "First. Try.", at = 100)
        tablet.put(1, "Second. Try.", at = 900)

        val onTablet = phone.carryTo(tablet)

        assertFalse(onTablet.took)
        assertTrue(onTablet.ahead)
        assertEquals("Second. Try.", tablet.text(1))
    }

    @Test
    fun `two translations of the same moment become the same one on both devices`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        phone.put(1, "Alpha. One.", at = 500)
        tablet.put(1, "Bravo. Two.", at = 500)

        // Each takes the other's archive as it was before the two met.
        val fromPhone = tempDir("archive").also { phone.store.exportTo("doc", it) }
        val fromTablet = tempDir("archive").also { tablet.store.exportTo("doc", it) }
        phone.store.mergeFrom("doc", fromTablet, 0, forgetGlossary = false, ignoreTheirGlossary = false)
        tablet.store.mergeFrom("doc", fromPhone, 0, forgetGlossary = false, ignoreTheirGlossary = false)

        assertEquals(phone.text(1), tablet.text(1))
        assertNotNull(phone.text(1))
    }

    @Test
    fun `a session that is translating does not write over what was just taken`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        // The tablet's reader is open on this very page: the file is in the store's memory.
        tablet.put(1)
        assertNotNull(tablet.text(1))
        phone.put(2, "From. Phone.")

        phone.carryTo(tablet)
        // The session goes on, and writes the same file again.
        tablet.put(3, "Next. One.")

        assertEquals("From. Phone.", tablet.text(2))
        val after = tablet.restarted()
        for (block in 1..3) assertNotNull("block $block", after.best("doc", direction, content.blocks[block]))
    }

    @Test
    fun `what the person erased does not come back, and what was written since is kept`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        phone.put(1, "Old. One.", at = 100)
        phone.put(2, "Old. Two.", at = 200)
        phone.carryTo(tablet)
        // The person erased the translations on the phone at 500, then read on: one paragraph was translated again.
        phone.store.clear("doc")
        phone.put(2, "New. Two.", at = 800)
        // Meanwhile the tablet, which knows nothing of it yet, translated another paragraph.
        tablet.put(3, "Later. Three.", at = 900)

        val onTablet = phone.carryTo(tablet, erasedAt = 500)

        assertTrue(onTablet.took)
        assertNull(tablet.text(1))
        assertEquals("New. Two.", tablet.text(2))
        // Paid for after the erasing: it stays, and goes to the phone.
        assertEquals("Later. Three.", tablet.text(3))
        assertTrue(onTablet.ahead)
        val onPhone = tablet.carryTo(phone, erasedAt = 500)
        assertTrue(onPhone.took)
        assertFalse(onPhone.ahead)
        assertNull(phone.text(1))
        assertEquals("Later. Three.", phone.text(3))
    }

    @Test
    fun `a device that erased does not take back what the folder still holds`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        tablet.put(1, "Old. One.", at = 100)
        // The phone erased at 500; the folder still holds the tablet's archive from before.

        val onPhone = tablet.carryTo(phone, erasedAt = 500, ignoreTheirGlossary = true)

        assertFalse(onPhone.took)
        assertNull(phone.text(1))
    }

    @Test
    fun `what a folder claims is not believed blindly`() = runBlocking {
        val tablet = Device()
        tablet.put(1)
        val archive = tempDir("archive")
        val shard = File(archive, "fr_to_en/cloud/0.json").apply { parentFile.mkdirs() }
        shard.writeText(
            """{"v":1,"blocks":[
                {"b":2,"h":"0011223344556677","t":"Honest. One.","u":[{"f":0,"t":0,"s":0},{"f":1,"t":1,"s":8}],"at":9},
                {"b":999,"h":"0011223344556677","t":"Of. Another. File.","u":[{"f":0,"t":0,"s":0}],"at":9},
                {"b":-4,"h":"x","t":"Below. Zero.","u":[{"f":0,"t":0,"s":0}],"at":9},
                {"b":5,"h":"x","t":"Bad.","u":[{"f":3,"t":1,"s":77}],"at":9},
                "pas un objet"
            ]}""",
        )
        File(archive, "fr_to_en/cloud/1.json").writeText("pas du JSON")
        File(archive, "fr_to_en/cloud/notes.json").writeText(shard.readText())
        File(archive, "klingon_to_fr/cloud").mkdirs()
        File(archive, "klingon_to_fr/cloud/0.json").writeText(shard.readText())

        val merged = tablet.store.mergeFrom("doc", archive, 0, forgetGlossary = false, ignoreTheirGlossary = false)

        assertTrue(merged.took)
        val written = File(tablet.dir, "doc/fr_to_en/cloud/0.json").readText()
        assertTrue(written.contains("Honest. One."))
        assertFalse(written.contains("Of. Another. File."))
        assertFalse(written.contains("Below. Zero."))
        assertFalse(written.contains("Bad."))
        // Only the files this app names are ever written: a language it does not translate, a file that is not a numbered one.
        assertFalse(File(tablet.dir, "doc/klingon_to_fr").exists())
        assertFalse(File(tablet.dir, "doc/fr_to_en/cloud/notes.json").exists())
        assertFalse(File(tablet.dir, "doc/fr_to_en/cloud/1.json").exists())
        // What the tablet had is untouched.
        assertEquals("One. Two.", tablet.text(1))
    }

    @Test
    fun `the terms settled on one device steer the other, and the first translation of a term stays`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        phone.store.addTerms("doc", direction, listOf("réseau" to "network", "couche" to "layer"))
        tablet.store.addTerms("doc", direction, listOf("Couche" to "tier", "trame" to "frame"))

        val onTablet = phone.carryTo(tablet)

        assertTrue(onTablet.took)
        assertEquals(listOf("Couche" to "tier", "trame" to "frame", "réseau" to "network"), tablet.store.glossary("doc", direction))
        assertEquals(listOf("Couche" to "tier", "trame" to "frame", "réseau" to "network"), tablet.restarted().glossary("doc", direction))
        // The tablet has a term the phone's archive lacks.
        assertTrue(onTablet.ahead)
        val onPhone = tablet.carryTo(phone)
        assertTrue(onPhone.took)
        assertFalse(onPhone.ahead)
        assertEquals(listOf("réseau" to "network", "couche" to "layer", "trame" to "frame"), phone.store.glossary("doc", direction))
        // Each keeps its own word for « couche »: that is not something to send back and forth for ever.
        assertEquals(WorkMerge(took = false, ahead = false), phone.carryTo(tablet))
    }

    @Test
    fun `the unfinished work of a paragraph gives way to its translation when it arrives`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        val block = content.blocks[6]
        tablet.store.putPartials("doc", direction, listOf(block to listOf(Acc(0, 0, "Half.", emptySet()))))
        assertNotNull(tablet.store.partialOf("doc", direction, block, sentences = 2))
        phone.put(6, "Whole. Thing.")

        phone.carryTo(tablet)

        assertNull(tablet.store.partialOf("doc", direction, block, sentences = 2))
        assertEquals("Whole. Thing.", tablet.text(6))
    }

    @Test
    fun `the stamp changes when something is taken or written, and only then`() = runBlocking {
        val phone = Device()
        val tablet = Device()
        assertEquals("", tablet.store.stamp("doc"))
        phone.put(1)
        phone.carryTo(tablet)
        val taken = tablet.store.stamp("doc")
        assertNotEquals("", taken)

        // Nothing new: the files are not even rewritten.
        phone.carryTo(tablet)
        assertEquals(taken, tablet.store.stamp("doc"))

        Thread.sleep(20)
        tablet.put(2)
        assertNotEquals(taken, tablet.store.stamp("doc"))
    }

    // ---- through the translator: what it has cost, the language, the way of reading --------------------------------------------

    private fun stateFile(dir: File) = File(dir, "doc/${TranslationStore.STATE_FILE}")

    @Test
    fun `what a document has cost and its corrected language follow, the way of reading only reaches a device that has none`() = runTest {
        val phoneDir = tempDir("phone")
        stateFile(phoneDir).apply { parentFile.mkdirs() }.writeText("""{"v":1,"display":"TRANSLATION","sourceLanguage":"en","spentUsd":0.5,"acceptedUsd":0.25}""")
        val phone = rig(content, dir = phoneDir)
        val tablet = rig(content, dir = tempDir("tablet"))

        val archive = tempDir("archive")
        phone.translator.work.export("doc", archive)
        val first = tablet.translator.work.merge("doc", archive)

        assertTrue(first.took)
        assertFalse(first.ahead)
        val there = tablet.translator.document("doc").first()
        assertEquals(TranslationDisplay.TRANSLATION, there.display)
        assertEquals("en", there.sourceLanguage)
        assertEquals(0.5, there.spentUsd, 1e-9)

        // From now on the tablet has its own way of reading: the phone's does not replace it.
        tablet.translator.setDisplay("doc", TranslationDisplay.BOTH)
        phone.translator.setDisplay("doc", TranslationDisplay.ORIGINAL)
        val again = tempDir("archive")
        phone.translator.work.export("doc", again)
        val second = tablet.translator.work.merge("doc", again)
        assertFalse(second.took)
        assertEquals(TranslationDisplay.BOTH, tablet.translator.document("doc").first().display)
    }

    @Test
    fun `the spending is the larger of the two figures, and the device that spent more has it to send`() = runTest {
        val phoneDir = tempDir("phone")
        val tabletDir = tempDir("tablet")
        stateFile(phoneDir).apply { parentFile.mkdirs() }.writeText("""{"v":1,"spentUsd":0.5,"acceptedUsd":0.25}""")
        stateFile(tabletDir).apply { parentFile.mkdirs() }.writeText("""{"v":1,"spentUsd":0.8,"acceptedUsd":0.75}""")
        val phone = rig(content, dir = phoneDir)
        val tablet = rig(content, dir = tabletDir)

        val fromPhone = tempDir("archive").also { phone.translator.work.export("doc", it) }
        val onTablet = tablet.translator.work.merge("doc", fromPhone)
        assertFalse(onTablet.took)
        assertTrue(onTablet.ahead)

        val fromTablet = tempDir("archive").also { tablet.translator.work.export("doc", it) }
        val onPhone = phone.translator.work.merge("doc", fromTablet)
        assertTrue(onPhone.took)
        assertFalse(onPhone.ahead)
        assertEquals(0.8, phone.translator.document("doc").first().spentUsd, 1e-9)
    }

    @Test
    fun `nothing kept says nothing, and something kept says so`() = runTest {
        val phone = rig(content, dir = tempDir("phone"))
        assertEquals("", phone.translator.work.stamp("doc"))
        // How the document is shown is a way of reading on this device: not something to carry by itself.
        phone.translator.setDisplay("doc", TranslationDisplay.BOTH)
        assertEquals("", phone.translator.work.stamp("doc"))

        phone.translator.setSourceLanguage("doc", "en")
        val corrected = phone.translator.work.stamp("doc")
        assertNotEquals("", corrected)
        assertEquals(corrected, phone.translator.work.stamp("doc"))
    }

    @Test
    fun `erasing the translations is dated, and reaches the other device instead of being undone by it`() = runTest {
        val phoneDir = tempDir("phone")
        val tabletDir = tempDir("tablet")
        // Both devices hold the same two paragraphs, translated at 500.
        for (dir in listOf(phoneDir, tabletDir)) {
            val store = TranslationStore({ File(dir, it) }, { 500L }, Dispatchers.IO)
            store.put("doc", direction, content.blocks[1], entry(1, at = 500))
            store.put("doc", direction, content.blocks[2], entry(2, at = 500))
        }
        val phone = rig(content, dir = phoneDir)
        val tablet = rig(content, dir = tabletDir)
        advanceTimeBy(1_000)

        phone.translator.clear("doc")
        assertEquals(0L, phone.translator.storedBytes())

        // The tablet's archive, from before, does not bring them back to the phone.
        val fromTablet = tempDir("archive").also { tablet.translator.work.export("doc", it) }
        val onPhone = phone.translator.work.merge("doc", fromTablet)
        assertEquals(0L, phone.translator.storedBytes())
        assertTrue(onPhone.ahead)

        // The phone's archive carries the erasing to the tablet.
        val fromPhone = tempDir("archive").also { phone.translator.work.export("doc", it) }
        val onTablet = tablet.translator.work.merge("doc", fromPhone)
        assertTrue(onTablet.took)
        assertFalse(onTablet.ahead)
        assertEquals(0L, tablet.translator.storedBytes())
    }

    @Test
    fun `an erasing dated in the future is not believed`() = runTest {
        val tabletDir = tempDir("tablet")
        val store = TranslationStore({ File(tabletDir, it) }, { 500L }, Dispatchers.IO)
        store.put("doc", direction, content.blocks[1], entry(1, at = 500))
        val tablet = rig(content, dir = tabletDir)
        val archive = tempDir("archive")
        // A device whose clock was wrong by years, or a file changed by hand: believed, it would erase every translation to come.
        File(archive, TranslationStore.STATE_FILE).writeText("""{"v":1,"erasedAt":99999999999999}""")

        tablet.translator.work.merge("doc", archive)

        assertTrue(tablet.translator.storedBytes() > 0)
    }

    @Test
    fun `a document that is gone takes nothing`() = runTest {
        val phone = rig(content, dir = tempDir("phone"))
        val archive = tempDir("archive")
        File(archive, TranslationStore.STATE_FILE).writeText("""{"v":1,"spentUsd":3.0}""")

        assertEquals(WorkMerge(), phone.translator.work.merge("un-autre-document", archive))
    }
}
