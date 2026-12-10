package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.TranslationDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The checks that were too strict, and the mistakes they exist for. A correct translation is not sent back (each time is a request that
 * is paid for); a number changed, a figure dropped, a sentence left untranslated still are.
 */
class CheckLenientTest {
    private val frEn = TranslationDirection.FR_TO_EN
    private val enFr = TranslationDirection.EN_TO_FR

    private fun check(source: String, target: String, direction: TranslationDirection = frEn, kind: BlockKind = BlockKind.PARAGRAPH) = Check.unit(direction, kind, source, target)

    private fun ok(problems: Set<Problem>) = assertEquals(emptySet<Problem>(), problems)

    // ---- numbers, by value --------------------------------------------------------------------------------------------------------

    @Test
    fun `two centuries in Roman numerals are the same in digits`() {
        ok(check("Cette pratique s'est répandue du XIXe au XXe siècle dans toute la ville et pour le groupe.", "This practice spread from the 19th to the 20th century throughout the city and for the group."))
        ok(check("This practice spread from the 19th to the 20th century throughout the city and for the group.", "Cette pratique s'est répandue du XIXe au XXe siècle dans toute la ville et pour le groupe.", enFr))
        assertTrue(Problem.DIGITS in check("Cette pratique s'est répandue du XIXe au XXe siècle dans toute la ville et pour le groupe.", "This practice spread from the 18th to the 20th century throughout the city and for the group."))
    }

    @Test
    fun `an ordinal in words, in either direction`() {
        ok(check("Le 2e étage de la maison est occupé par le groupe de la ville depuis hier.", "The second floor of the house has been occupied by the group in the city since yesterday."))
        ok(check("The third chapter of the report describes the results for the city and the group.", "Le 3e chapitre du rapport décrit les résultats pour la ville et le groupe.", enFr))
        ok(check("La vingt-deuxième édition du rapport est connue dans la ville et pour le groupe.", "The 22nd edition of the report is known in the city and for the group."))
        assertTrue(Problem.DIGITS in check("Le 2e étage de la maison est occupé par le groupe de la ville depuis hier.", "The third floor of the house has been occupied by the group in the city since yesterday."))
    }

    @Test
    fun `a number in words against the same number in figures`() {
        ok(check("Le rapport compte quarante-deux pages et décrit les résultats de la ville et du groupe.", "The report has 42 pages and describes the results of the city and of the group."))
        ok(check("The report has two hundred and five pages and describes the results of the city and of the group.", "Le rapport compte 205 pages et décrit les résultats de la ville et du groupe.", enFr))
        ok(check("Le rapport compte quatre-vingt-dix-sept pages et décrit les résultats de la ville et du groupe.", "The report has ninety-seven pages and describes the results of the city and of the group."))
        ok(check("La ville compte trois mille cinq cents habitants et le groupe en décrit les résultats.", "The city has 3,500 inhabitants and the group describes the results."))
        // A number that changed in words is still caught.
        assertTrue(Problem.DIGITS in check("Le rapport compte quarante-deux pages et décrit les résultats de la ville et du groupe.", "The report has 43 pages and describes the results of the city and of the group."))
        assertTrue(Problem.DIGITS in check("Le rapport compte quarante-deux pages et décrit les résultats de la ville et du groupe.", "The report has forty-three pages and describes the results of the city and of the group."))
    }

    @Test
    fun `a decimal comma and grouped thousands`() {
        ok(check("Le coût est de 1 234,5 euros et le taux de 3,5 % dans la ville et pour le groupe.", "The cost is 1,234.5 euros and the rate is 3.5% in the city and for the group."))
        ok(check("The population was 12,345 and the rate 0.25 in the city and for the group of the report.", "La population était de 12 345 et le taux de 0,25 dans la ville et pour le groupe du rapport.", enFr))
        ok(check("Le montant est de 1.234 euros pour la ville et pour le groupe du rapport.", "The amount is 1,234 euros for the city and for the group of the report."))
        assertTrue(Problem.DIGITS in check("Le coût est de 1 234,5 euros et le taux de 3,5 % dans la ville et pour le groupe.", "The cost is 1,234.5 euros and the rate is 35% in the city and for the group."))
        assertTrue(Problem.DIGITS in check("Le coût est de 1 234 euros dans la ville et pour le groupe de la mesure du résultat.", "The cost is 1,243 euros in the city and for the group of the measurement of the result."))
    }

    @Test
    fun `a year that is changed or dropped is caught, a year that is kept is not`() {
        ok(check("La ville a été fondée en 1998 et le groupe en 2004, selon le rapport de la mesure.", "The city was founded in 1998 and the group in 2004, according to the report on the measurement."))
        assertTrue(Problem.DIGITS in check("La ville a été fondée en 1998 et le groupe en 2004, selon le rapport de la mesure.", "The city was founded in 1989 and the group in 2004, according to the report on the measurement."))
        assertTrue(Problem.DIGITS in check("La ville a été fondée en 1998 et le groupe l'a rejointe, selon le rapport de la mesure du résultat.", "The city was founded and the group joined it, according to the report on the measurement of the result."))
        ok(check("Les années 1990 ont été décisives pour la ville et pour le groupe de la mesure du résultat.", "The 1990s were decisive for the city and for the group of the measurement of the result."))
    }

    @Test
    fun `a time of day on 12 hours or on 24`() {
        ok(check("La réunion de la ville et du groupe commence à 15 h 30 et dure jusqu'à la mesure du résultat.", "The meeting of the city and of the group starts at 3:30 p.m. and lasts until the measurement of the result."))
        ok(check("The meeting of the city and of the group starts at 3 p.m. and lasts until the measurement of the result.", "La réunion de la ville et du groupe commence à 15 h et dure jusqu'à la mesure du résultat.", enFr))
        // A duration written "2 h" is two hours, and stays 2.
        ok(check("La marche dure 2 h dans la ville et pour le groupe de la mesure du résultat attendu.", "The walk lasts 2 hours in the city and for the group of the measurement of the expected result."))
    }

    @Test
    fun `the figure 1 is still not compared and a percentage is not a hundred`() {
        ok(check("Il y a une seule réponse pour la ville et pour le groupe de la mesure du résultat attendu.", "There is 1 single answer for the city and for the group of the measurement of the expected result."))
        ok(check("Environ 50 pour cent de la ville et du groupe a répondu à la mesure du résultat attendu.", "About 50 percent of the city and of the group answered the measurement of the expected result."))
    }

    @Test
    fun `numbers that only one side spells out are a doubt, not a failure`() {
        val problems = check("Les deux frères de la ville et du groupe ont répondu à la mesure du résultat attendu.", "Both brothers of the city and of the group answered the measurement of the expected result.")
        assertEquals(setOf(Problem.UNSURE), problems)
        // A doubt does not fail the answer at the first level: it is kept, flagged.
        assertTrue(Check.accepts(problems, 0))
        assertTrue(Check.blocking(problems).isEmpty())
    }

    @Test
    fun `a table row that ends in an empty cell keeps its tabs`() {
        ok(check("Total\t12\t\nMoyenne\t4\t\nEcart\t1\t2", "Total\t12\t\nAverage\t4\t\nGap\t1\t2", kind = BlockKind.TABLE))
        assertTrue(Problem.STRUCTURE in check("Total\t12\t\nMoyenne\t4\t\nEcart\t1\t2", "Total\t12\nAverage\t4\t\nGap\t1\t2", kind = BlockKind.TABLE))
    }

    // ---- names, titles, quotations, code -------------------------------------------------------------------------------------------

    @Test
    fun `a list of titles of works kept in French is not an echo`() {
        val titles = "Les Mots et les choses, Surveiller et punir, Histoire de la folie à l'âge classique"
        val problems = check(titles, titles)
        assertFalse(Problem.ECHO in problems)
        assertFalse(Problem.LANGUAGE in problems)
        assertTrue(Check.accepts(problems, 0))
        // In a sentence that carries them, ending with a stop.
        val sentence = "Parmi ses ouvrages figurent Les Mots et les choses, Surveiller et punir et Histoire de la folie à l'âge classique."
        val translated = "Among his works are Les Mots et les choses, Surveiller et punir and Histoire de la folie à l'âge classique."
        assertTrue(Check.accepts(check(sentence, translated), 0))
        // And a bibliographic entry in an ordinary block.
        val entry = "Foucault, M. Les Mots et les choses : une archéologie des sciences humaines. Paris : Gallimard."
        assertTrue(Check.accepts(check(entry, entry), 0))
    }

    @Test
    fun `English titles kept in an English document are not an echo either`() {
        val titles = "The Lord of the Rings, The Origin of Species, A Tale of Two Cities, Pride and Prejudice"
        assertTrue(Check.accepts(check(titles, titles, enFr), 0))
    }

    @Test
    fun `a few quoted words are a name, a quoted sentence left as it is is a sentence that was not translated`() {
        val motto = "La devise de la ville est « Fluctuat nec mergitur »"
        assertTrue(Names.mostly("« Je pense, donc je suis »", BlockKind.PARAGRAPH))
        assertTrue(Check.accepts(check(motto, "The motto of the city is « Fluctuat nec mergitur »"), 0))
        val source = "« Je pense, donc je suis, et il est dans la ville ce que nous avons dans le groupe pour la mesure »"
        assertFalse(Names.mostly(source, BlockKind.PARAGRAPH))
        assertTrue(Problem.ECHO in check(source, source))
        assertFalse(Check.accepts(check(source, source), 0))
        // The same words as prose, untranslated, are caught.
        val prose = "Je pense que le résultat de la mesure est connu dans la ville et pour le groupe de la mesure."
        assertTrue(Problem.ECHO in check(prose, prose))
    }

    @Test
    fun `a label is short and is not an item of a list`() {
        // Twelve words at most, with no mark of the end of a sentence, in a paragraph or a heading.
        assertTrue(Names.mostly("Le résultat de la mesure dans la ville", BlockKind.HEADING))
        val long = "Le résultat de la mesure du groupe est connu dans la ville et pour le groupe de la mesure"
        assertFalse(Names.mostly(long, BlockKind.PARAGRAPH))
        assertTrue(Problem.ECHO in check(long, long))
        // An item of a list returned as it came was not translated, however short.
        val item = "vérifier le résultat de la mesure dans la ville"
        assertFalse(Names.mostly(item, BlockKind.LIST_ITEM))
        assertTrue(Problem.ECHO in Check.unit(TranslationDirection.FR_TO_EN, BlockKind.LIST_ITEM, item, item))
    }

    @Test
    fun `an answer that returns most segments as they came did not translate, even when each could pass for a title`() {
        val titles = listOf("Le résultat de la mesure dans la ville", "Les groupes de la ville et leurs mesures", "La mesure du résultat dans le groupe")
        assertTrue(titles.all { Check.looksUntranslated(TranslationDirection.FR_TO_EN, it, it) })
        assertFalse(Check.looksUntranslated(TranslationDirection.FR_TO_EN, titles[0], "The result of the measurement in the city"))
    }

    @Test
    fun `a segment that is mostly code is not judged by its language, a sentence with a call in it is`() {
        assertTrue(Names.mostly("parser.read_all() list_of_blocks.append(block_index) le_flux.close() de la suite.", BlockKind.PARAGRAPH))
        assertFalse(Names.mostly("Le résultat de la mesure appelle parser.read_all() dans la ville et pour le groupe.", BlockKind.PARAGRAPH))
    }

    @Test
    fun `a sentence left untranslated is still caught, in both directions`() {
        val fr = "Le résultat de la mesure du groupe est connu dans la ville et pour le groupe de la mesure."
        assertTrue(Problem.ECHO in check(fr, fr))
        assertTrue(Problem.LANGUAGE in check(fr, "Le résultat de la mesure du groupe est connu dans la ville et pour le groupe de mesure."))
        val en = "The result of the measurement of the group is known in the city and for the group of the measurement."
        assertTrue(Problem.ECHO in check(en, en, enFr))
        assertFalse(Check.accepts(check(en, en, enFr), 0))
        // A French sentence that merely names a person and a place is still a sentence.
        val named = "Pierre a dit que Marie et lui sont allés voir le résultat de la mesure dans la ville de Paris hier."
        assertTrue(Problem.ECHO in check(named, named))
    }

    @Test
    fun `two lines of a cell are not glued into one token`() {
        // "a_b" is code-like and the rest is not: glued with the lines that follow it, it would make half of the tokens code-like.
        assertFalse(Names.mostly("a_b\u2028le prix moyen\u2028de la récolte\tau kilo", BlockKind.TABLE))
    }
}
