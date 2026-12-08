package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.EnglishVariant
import io.github.benidrissa.lectio.model.TranslationDirection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The evaluation kit itself, on a small set of its own: it must work the day the real set is put in the directory. */
@OptIn(ExperimentalCoroutinesApi::class)
class EvalKitTest {
    private val evalSet = """
{"schemaVersion":1,"passages":[
 {"id":"fr-en-t1","direction":"fr-en","task":"translate-passage","documentTitle":"Titre du document","sectionPath":["Méthodes"],"documentKind":"report (invented)",
  "blocks":[{"kind":"HEADING","level":2,"sentences":["Méthodes"]},
            {"kind":"PARAGRAPH","level":0,"sentences":["Nous avons recruté 48 étudiants dans la ville et pour le groupe de la mesure.","Ils ont dormi 8 heures dans la ville et pour le groupe de la mesure."]}],
  "mustPreserve":["48"],"mustNotContain":["Voici"]},
 {"id":"en-fr-t1","direction":"en-fr","task":"translate-passage","documentTitle":"Sleep and memory","sectionPath":["Methods","Sample"],"documentKind":"scientific article",
  "blocks":[{"kind":"PARAGRAPH","level":0,"sentences":["We recruited 48 students in the city and for the group of the measurement."]},
            {"kind":"FORMULA","level":0,"sentences":["E = mc²"]}],
  "mustPreserve":["E = mc²"]},
 {"id":"fr-en-w1","direction":"fr-en","task":"word-help","documentTitle":"Chronique","sectionPath":["Société"],"documentKind":"web page (news)",
  "blocks":[{"kind":"PARAGRAPH","level":0,"sentences":["Face à la sécheresse, la municipalité a dû relever le défi.","Il viendra sans doute demain."]}],
  "lookups":[{"id":"w1","sentence":0,"text":"relever","kind":"word"},{"id":"p1","sentence":1,"text":"sans doute","kind":"phrase"}]}
]}
"""

    private fun dir(): File = tempDir("eval").also { File(it, "evalset.json").writeText(evalSet) }

    private fun json(file: File) = Json.parseToJsonElement(file.readText())

    @Test
    fun `the requests of the set are written, with the system prompt and the user message apart, and an index`() {
        val dir = dir()
        val index = EvalKit.dump(dir)
        val files = File(dir, "requests").list()!!.sorted()
        assertEquals(
            listOf("en-fr-t1.system.txt", "en-fr-t1.user.txt", "fr-en-t1.system.txt", "fr-en-t1.user.txt", "fr-en-w1-p1.system.txt", "fr-en-w1-p1.user.txt", "fr-en-w1-w1.system.txt", "fr-en-w1-w1.user.txt", "index.json"),
            files,
        )
        assertEquals(PromptBook.cloudSystem(TranslationDirection.FR_TO_EN, EnglishVariant.BRITISH), File(dir, "requests/fr-en-t1.system.txt").readText())
        assertEquals(PromptBook.cloudSystem(TranslationDirection.EN_TO_FR, EnglishVariant.BRITISH), File(dir, "requests/en-fr-t1.system.txt").readText())
        val user = File(dir, "requests/fr-en-t1.user.txt").readText()
        assertTrue(user.contains("Title: Titre du document") && user.contains("Section: Méthodes") && user.contains("⟦block 1: heading, level 2⟧") && user.contains("⟦2.2⟧ Ils ont dormi 8 heures"))
        // The formula of the second passage is kept: it is not in the request, as in the engine.
        val second = File(dir, "requests/en-fr-t1.user.txt").readText()
        assertTrue(second.contains("Section: Methods › Sample") && second.contains("Kind: scientific article") && !second.contains("E = mc"))
        // A word help is the word-help request, not a translation.
        val word = File(dir, "requests/fr-en-w1-w1.user.txt").readText()
        assertTrue(word.contains("<selection id=\"ev001\">relever</selection id=\"ev001\">") && word.contains("<sentence id=\"ev001\">Face à la sécheresse"))
        assertTrue(File(dir, "requests/fr-en-w1-w1.system.txt").readText().startsWith("You are a bilingual dictionary"))

        val written = json(File(dir, "requests/index.json")) as JsonArray
        assertEquals(index, written)
        assertEquals(4, written.size)
        val first = written.first { it.jsonObject["id"]!!.jsonPrimitive.content == "fr-en-t1" }.jsonObject
        assertEquals("fr-en", first["direction"]!!.jsonPrimitive.content)
        assertEquals("translate", first["kind"]!!.jsonPrimitive.content)
        assertEquals("LOW", first["effort"]!!.jsonPrimitive.content)
        assertEquals(16_000, first["outputBudget"]!!.jsonPrimitive.int)
        assertEquals(true, first["cacheSystem"]!!.jsonPrimitive.boolean)
        assertEquals(2, first["blocks"]!!.jsonPrimitive.int)
        assertEquals(3, first["sentences"]!!.jsonPrimitive.int)
        val lookup = written.first { it.jsonObject["id"]!!.jsonPrimitive.content == "fr-en-w1-p1" }.jsonObject
        assertEquals("lookup", lookup["kind"]!!.jsonPrimitive.content)
        assertEquals(600, lookup["outputBudget"]!!.jsonPrimitive.int)
    }

    @Test
    fun `the kit sends what the engine sends`() = runTest {
        val p = EvalKit.load(dir().resolve("evalset.json")).first()
        val kit = EvalKit.requests(p).single()
        val llm = ScriptedLlm()
        val rig = rig(EvalKit.content(p), llm)
        val session = rig.open()
        session.follow(0, 1)
        advanceUntilIdle()
        // The fake model only knows the corpus, so it may be asked again: it is the first request that the kit must have written.
        val sent = llm.requests.first()
        fun normal(text: String) = Regex("""id="\w+"""").replace(text, "id=\"X\"")
        assertEquals(sent.system, kit.request.system)
        assertEquals(normal(sent.prompt), normal(kit.request.prompt))
        assertEquals(sent.effort, kit.request.effort)
        assertEquals(sent.maxOutputTokens, kit.request.maxOutputTokens)
        assertEquals(sent.cacheSystem, kit.request.cacheSystem)
        session.close()
    }

    private fun reply(dir: File, variant: String, stem: String, text: String) {
        File(dir, "replies/$variant").mkdirs()
        File(dir, "replies/$variant/$stem.txt").writeText(text)
    }

    @Test
    fun `an answer is read as the engine reads it, and the file says what would be repaired`() {
        val dir = dir()
        reply(
            dir, "good", "fr-en-t1",
            "⟦1.1⟧ Methods\n⟦2.1⟧ We recruited 48 students in the city and for the group of the measurement.\n⟦2.2⟧ They slept 8 hours in the city and for the group of the measurement.",
        )
        reply(dir, "short", "fr-en-t1", "Here you go:\n⟦1.1⟧ Methods\n⟦2.1⟧ We recruited 48 students in the city and for the group of the measurement.")
        reply(dir, "echo", "fr-en-t1", "⟦1.1⟧ Méthodes\n⟦2.1⟧ Nous avons recruté 48 étudiants dans la ville et pour le groupe de la mesure.\n⟦2.2⟧ Ils ont dormi 8 heures dans la ville et pour le groupe de la mesure.")
        reply(
            dir, "french", "en-fr-t1",
            "⟦1.1⟧ Nous avons recruté 48 étudiants dans la ville et pour le groupe de la mesure !",
        )
        reply(dir, "good", "fr-en-w1-w1", "TRANSLATION: to take up\nSENSE: relever un défi : l'affronter\nOTHER: to lift — lever")
        assertEquals(5, EvalKit.check(dir))

        val good = json(File(dir, "parsed/good/fr-en-t1.json")).jsonObject
        assertEquals(3, good["units"]!!.jsonPrimitive.int)
        assertEquals(0, good["failedUnits"]!!.jsonPrimitive.int)
        assertFalse(good["repair"]!!.jsonObject["requestSent"]!!.jsonPrimitive.boolean)
        assertEquals("Methods", good["blocks"]!!.jsonArray[0].jsonObject["translated"]!!.jsonPrimitive.content)
        val preserved = good["set"]!!.jsonObject["mustPreserve"]!!.jsonArray.single().jsonObject
        assertEquals(true, preserved["present"]!!.jsonPrimitive.boolean)
        assertEquals(true, good["set"]!!.jsonObject["mustNotContain"]!!.jsonArray.single().jsonObject["absent"]!!.jsonPrimitive.boolean)

        val short = json(File(dir, "parsed/short/fr-en-t1.json")).jsonObject
        val repair = short["repair"]!!.jsonObject
        assertTrue(repair["requestSent"]!!.jsonPrimitive.boolean)
        assertEquals("only the segments below", repair["mode"]!!.jsonPrimitive.content)
        val segment = repair["segments"]!!.jsonArray.single().jsonObject
        assertEquals(2, segment["block"]!!.jsonPrimitive.int)
        assertEquals(listOf("2"), segment["sentences"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(1, short["strayLines"]!!.jsonPrimitive.int)
        assertEquals(true, short["flags"]!!.jsonObject["PARTIAL"]!!.jsonPrimitive.boolean)

        val echo = json(File(dir, "parsed/echo/fr-en-t1.json")).jsonObject
        assertTrue(echo["problems"]!!.jsonObject.containsKey("ECHO"))
        assertEquals("the same request again, once", echo["repair"]!!.jsonObject["mode"]!!.jsonPrimitive.content)

        val french = json(File(dir, "parsed/french/en-fr-t1.json")).jsonObject
        val unit = french["blocks"]!!.jsonArray[0].jsonObject["units"]!!.jsonArray.single().jsonObject
        assertEquals("Nous avons recruté 48 étudiants dans la ville et pour le groupe de la mesure !", unit["text"]!!.jsonPrimitive.content)
        assertEquals(true, unit["changedByNormaliser"]!!.jsonPrimitive.boolean)

        val word = json(File(dir, "parsed/good/fr-en-w1-w1.json")).jsonObject
        assertEquals("to take up", word["translation"]!!.jsonPrimitive.content)
        assertEquals("relever un défi : l’affronter", word["sense"]!!.jsonPrimitive.content)
        assertTrue(word["readable"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `the style checks find what they were written to find`() {
        fun ids(direction: TranslationDirection, text: String, kind: BlockKind = BlockKind.PARAGRAPH, english: EnglishVariant = EnglishVariant.AMERICAN) =
            EvalStyle.findings(direction, kind, text, english).map { it.id }.toSet()

        val en = TranslationDirection.FR_TO_EN
        assertEquals(emptySet<String>(), ids(en, "The 19th century began on March 1, and the cost was €12.50 (3.5%)."))
        assertTrue("E1" in ids(en, "He said « no »."))
        assertTrue("E10" in ids(en, "In the XIXe century, on the 1er of March."))
        assertTrue("E11" in ids(en, "Then Mme Dupont came."))
        assertTrue("E14" in ids(en, "At 10 h 30 sharp."))
        assertTrue("E9" in ids(en, "It cost 12 € in all."))
        assertTrue("E12" in ids(en, "Words — spaced — dash.") && "E12" !in ids(en, "Words — spaced — dash.", english = EnglishVariant.BRITISH))
        assertTrue("G1" in ids(en, "Here is the translation:\nHello."))
        val fr = TranslationDirection.EN_TO_FR
        assertEquals(emptySet<String>(), ids(fr, "Il a dit « non » à 12 %, c’est tout !"))
        assertTrue("F2" in ids(fr, "Il a dit « non » à Paris."))
        assertTrue("F4" in ids(fr, "Vraiment?"))
        assertTrue("F9" in ids(fr, "Cela coûte $12 au total."))
        assertTrue("F10" in ids(fr, "Le 2ème étage."))
        assertTrue("F11" in ids(fr, "Il a vu Dr. Martin."))
        assertTrue("F12" in ids(fr, "Il est venu en March."))
        assertTrue("F16" in ids(fr, "Le coeur de l’oeuvre."))
        assertTrue("F20" in ids(fr, "Les Effets Du Sommeil Sur La Mémoire Humaine", BlockKind.HEADING))
        assertEquals(emptySet<String>(), ids(fr, "Les effets du sommeil sur la mémoire", BlockKind.HEADING))
    }
}
