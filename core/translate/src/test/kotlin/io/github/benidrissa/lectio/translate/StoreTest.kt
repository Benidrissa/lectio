package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.TranslatedBlock
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationDisplay
import io.github.benidrissa.lectio.model.TranslationFlag
import io.github.benidrissa.lectio.model.firstSourceSentence
import io.github.benidrissa.lectio.model.targetSentence
import io.github.benidrissa.lectio.model.withTranslation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StoreTest {
    private val direction = TranslationDirection.FR_TO_EN
    private val content = numberedDoc(600, sentences = 2)

    private fun store(dir: File) = TranslationStore({ File(dir, it) }, { 7L }, Dispatchers.IO)

    private fun entry(block: Int, engine: AiEngineKind = AiEngineKind.CLOUD, flags: Set<TranslationFlag> = emptySet()) =
        TranslatedBlock(block, "A. B.", listOf(0, 3), listOf(0, 1), engine = engine, model = "m", translatedAt = 5, flags = flags)

    @Test
    fun `a translation survives a restart, with its sentence map`() = runBlocking {
        val dir = tempDir("store")
        val a = store(dir)
        val merged = TranslatedBlock(7, "One and two. Three.", listOf(0, 13), listOf(0, 0, 1), engine = AiEngineKind.CLOUD, model = "claude-opus-5-5", flags = setOf(TranslationFlag.UNVERIFIED))
        a.put("doc", direction, content.blocks[7], merged)
        val b = store(dir) // a fresh object: nothing in memory
        val back = b.best("doc", direction, content.blocks[7])
        assertNotNull(back)
        assertEquals("One and two. Three.", back!!.text)
        assertEquals(listOf(0, 13), back.sentenceStarts)
        assertEquals(listOf(0, 0, 1), back.sentenceMap)
        assertEquals(setOf(TranslationFlag.UNVERIFIED), back.flags)
        assertEquals(1, back.targetSentence(2))
        assertEquals(0, back.firstSourceSentence(0))
        assertEquals(2, back.firstSourceSentence(1))
        assertNull(b.best("doc", TranslationDirection.EN_TO_FR, content.blocks[7]))
    }

    @Test
    fun `a block whose source changed is not found, and the cloud wins over the phone`() = runBlocking {
        val dir = tempDir("store2")
        val store = store(dir)
        store.put("doc", direction, content.blocks[3], entry(3, AiEngineKind.LOCAL_MODEL))
        assertEquals(AiEngineKind.LOCAL_MODEL, store.best("doc", direction, content.blocks[3])!!.engine)
        store.put("doc", direction, content.blocks[3], entry(3, AiEngineKind.CLOUD))
        assertEquals(AiEngineKind.CLOUD, store.best("doc", direction, content.blocks[3])!!.engine)
        // Both are kept, apart.
        assertTrue(File(dir, "doc/fr_to_en/cloud/0.json").isFile && File(dir, "doc/fr_to_en/local_model/0.json").isFile)
        assertEquals(AiEngineKind.LOCAL_MODEL, store.get("doc", direction, AiEngineKind.LOCAL_MODEL, content.blocks[3])!!.engine)
        val changed = content.blocks[3].copy(text = content.blocks[3].text + " Modifié.")
        assertNull(store.best("doc", direction, changed))
    }

    @Test
    fun `blocks in different shards, replaced in place`() = runBlocking {
        val dir = tempDir("store3")
        val store = store(dir)
        for (i in listOf(0, 255, 256, 599)) store.put("doc", direction, content.blocks[i], entry(i))
        store.put("doc", direction, content.blocks[255], entry(255).copy(text = "Replaced."))
        assertEquals("Replaced.", store.best("doc", direction, content.blocks[255])!!.text)
        val shards = File(dir, "doc/fr_to_en/cloud").list()!!.filter { it.endsWith(".json") }.sorted()
        assertEquals(listOf("0.json", "1.json", "2.json"), shards)
        assertTrue(File(dir, "doc").walkTopDown().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun `a damaged file is set aside and its blocks are simply translated again`() = runBlocking {
        val dir = tempDir("store4")
        val store = store(dir)
        store.put("doc", direction, content.blocks[1], entry(1))
        val file = File(dir, "doc/fr_to_en/cloud/0.json")
        file.writeText("{\"v\":1,\"blocks\":[{\"b\":1,")
        val fresh = store(dir)
        assertNull(fresh.best("doc", direction, content.blocks[1]))
        assertTrue(File(dir, "doc/fr_to_en/cloud/0.json.bad").exists())
        fresh.put("doc", direction, content.blocks[1], entry(1))
        assertNotNull(fresh.best("doc", direction, content.blocks[1]))
    }

    @Test
    fun `the glossary keeps the first translation of a term and a bound`() = runBlocking {
        val dir = tempDir("store5")
        val store = store(dir)
        store.addTerms("doc", direction, listOf("échantillon" to "sample", "biais" to "bias"))
        store.addTerms("doc", direction, listOf("Échantillon" to "specimen", "puissance" to "power"))
        assertEquals(listOf("échantillon" to "sample", "biais" to "bias", "puissance" to "power"), store.glossary("doc", direction))
        store.addTerms("doc", direction, (1..500).map { "terme$it" to "term$it" })
        assertEquals(TranslationStore.MAX_TERMS, store.glossary("doc", direction).size)
        assertEquals(TranslationStore.MAX_TERMS, store(dir).glossary("doc", direction).size)
    }

    @Test
    fun `the same text elsewhere in the document is found in the files already in memory`() = runBlocking {
        val dir = tempDir("store6")
        val store = store(dir)
        val header = content.blocks[10]
        val elsewhere = header.copy(index = 400)
        store.put("doc", direction, header, entry(10))
        val found = store.sameText("doc", direction, elsewhere)
        assertNotNull(found)
        assertEquals(400, found!!.block)
        assertEquals("A. B.", found.text)
        assertNull(store.sameText("doc", direction, content.blocks[11]))
        assertNull("the other direction is another translation", store.sameText("doc", TranslationDirection.EN_TO_FR, elsewhere))
    }

    @Test
    fun `nothing is written for a document whose directory is gone`() = runBlocking {
        val dir = tempDir("store7")
        val store = TranslationStore({ File(File(dir, it), "translations") }, { 7L }, Dispatchers.IO)
        store.put("deleted", direction, content.blocks[1], entry(1))
        store.addTerms("deleted", direction, listOf("a" to "b"))
        assertFalse(File(dir, "deleted").exists())
        File(dir, "alive").mkdirs()
        store.put("alive", direction, content.blocks[1], entry(1))
        assertTrue(File(dir, "alive/translations/fr_to_en/cloud/0.json").isFile)
    }

    @Test
    fun `clearing a document keeps its state, and trimming removes the oldest first`() = runBlocking {
        val dir = tempDir("store8")
        val store = store(dir)
        for (doc in listOf("a", "b", "c")) {
            store.put(doc, direction, content.blocks[1], entry(1).copy(text = "x".repeat(2000)))
            File(dir, "$doc/fr_to_en/cloud/0.json").setLastModified(System.currentTimeMillis() - (if (doc == "a") 3000 else if (doc == "b") 2000 else 1000))
        }
        File(dir, "a/state.json").writeText("{}")
        val total = store.sizeBytes(listOf("a", "b", "c"))
        assertTrue(total > 6000)
        val removed = store.trim(listOf("a", "b", "c"), maxBytes = total - 1)
        assertEquals(listOf("a"), removed)
        assertFalse(File(dir, "a/fr_to_en").exists())
        assertTrue("the state is not a translation", File(dir, "a/state.json").isFile)
        store.clear("b")
        assertFalse(File(dir, "b/fr_to_en").exists())
        assertEquals(emptyList<String>(), store.trim(listOf("c"), maxBytes = Long.MAX_VALUE))
    }

    @Test
    fun `the state of a document is written whole, read back, shared and never written for a gone document`() = runBlocking {
        val dir = tempDir("state")
        File(dir, "doc").mkdirs()
        val states = DocumentStates({ File(dir, it) }, Dispatchers.IO)
        assertEquals(StoredState(), states.state("doc").value)
        states.update("doc") { it.copy(display = TranslationDisplay.BOTH, sourceLanguage = "en", spentUsd = 1.25, acceptedUsd = 1.0) }
        assertTrue(File(dir, "doc/state.json").isFile)
        assertTrue(File(dir, "doc").walkTopDown().none { it.name.endsWith(".tmp") })
        val fresh = DocumentStates({ File(dir, it) }, Dispatchers.IO)
        assertEquals(StoredState(display = TranslationDisplay.BOTH, sourceLanguage = "en", spentUsd = 1.25, acceptedUsd = 1.0), fresh.state("doc").value)
        assertEquals(DocumentTranslationOf(TranslationDisplay.BOTH, "en", 1.25), fresh.state("doc").value.toPublic().let { DocumentTranslationOf(it.display, it.sourceLanguage, it.spentUsd) })
        // A file that cannot be read gives the defaults, not a crash.
        File(dir, "doc/state.json").writeText("not json")
        assertEquals(StoredState(), DocumentStates({ File(dir, it) }, Dispatchers.IO).state("doc").value)
        // The directory of a deleted document is not made again.
        val gone = DocumentStates({ File(File(dir, it), "translations") }, Dispatchers.IO)
        gone.update("gone") { it.copy(spentUsd = 3.0) }
        assertFalse(File(dir, "gone").exists())
        assertEquals(3.0, gone.state("gone").value.spentUsd, 0.0)
    }

    private data class DocumentTranslationOf(val display: TranslationDisplay, val sourceLanguage: String?, val spentUsd: Double)

    @Test
    fun `the translated view keeps the shape of the document`() {
        val doc = frDoc(heading("Méthodes", 1), para(Corpus.paragraph(1, 2)), heading("Résultats", 1), para(Corpus.paragraph(3, 2)))
        val translated = TranslatedBlock(0, "Methods", listOf(0), listOf(0))
        val view = doc.withTranslation { if (it == 0) translated else null }
        assertEquals("Methods", view.sections[0].title)
        assertEquals("Résultats", view.sections[1].title)
        assertEquals(doc.blocks.map { it.kind }, view.blocks.map { it.kind })
        assertEquals("Methods", view.blocks[0].text)
        assertEquals(doc.blocks[1], view.blocks[1])
    }
}
