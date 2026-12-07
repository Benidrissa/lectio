package io.github.benidrissa.lectio.quiz

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocStats
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.text.ContentBuilder

/** Test documents: realistic articles written for these tests, built into content the way the importer does. */
object Articles {
    private fun h(text: String, level: Int = 2) = RawBlock(BlockKind.HEADING, text, level)

    private fun p(text: String) = RawBlock(BlockKind.PARAGRAPH, text)

    val frenchBlocks: List<RawBlock> =
        listOf(
            h("Sommeil et mémoire : ce que montrent les études", 1),
            h("Résumé"),
            p(
                "Cet article passe en revue les travaux sur le rôle du sommeil dans la mémoire. Les études montrent que le sommeil consolide les souvenirs récents " +
                    "et que sa privation dégrade l'apprentissage. Une sieste courte aide la mémoire, mais elle ne remplace pas une nuit complète. " +
                    "Nous en tirons des recommandations simples pour les étudiants et les professionnels.",
            ),
            h("Introduction"),
            p(
                "Pendant longtemps, le sommeil a été considéré comme un simple temps de repos pour le corps. Depuis les années 1920, les chercheurs observent pourtant " +
                    "que des participants qui dorment après une leçon retiennent mieux que ceux qui restent éveillés. La question est devenue centrale pour l'éducation : " +
                    "à quel moment faut-il apprendre, et combien faut-il dormir ?",
            ),
            p(
                "Cet article présente d'abord les mécanismes de la consolidation, puis compare la sieste et la nuit complète. Il examine ensuite les effets de la " +
                    "privation de sommeil avant de proposer des recommandations pratiques.",
            ),
            h("Le sommeil et la consolidation des souvenirs"),
            p(
                "La consolidation mnésique désigne le processus par lequel un souvenir fragile devient stable et durable. Elle se déroule en grande partie pendant le " +
                    "sommeil, notamment pendant le sommeil lent profond. Lors de cette phase, l'hippocampe rejoue les événements de la journée, et le cortex les intègre " +
                    "peu à peu aux connaissances déjà acquises.",
            ),
            p(
                "Une étude menée auprès de 48 étudiants a comparé deux groupes qui apprenaient une liste de mots. Le groupe qui avait dormi huit heures a retrouvé " +
                    "85 % des mots le lendemain, alors que le groupe resté éveillé n'en a retrouvé que 60 %. Les auteurs concluent que le sommeil protège les souvenirs " +
                    "de l'oubli.",
            ),
            p(
                "Le sommeil paradoxal joue un rôle différent. Il favorise surtout la mémoire émotionnelle et la créativité, car il relie des informations qui semblaient " +
                    "sans rapport. La mémoire de travail est un système à capacité limitée qui maintient quelques éléments à l'esprit pendant une tâche. Elle se vide " +
                    "chaque nuit et se prépare ainsi à de nouveaux apprentissages.",
            ),
            h("Sieste ou nuit complète : une comparaison"),
            p(
                "Faut-il préférer une sieste ou une nuit complète ? Les deux ont des effets mesurables, mais ils ne sont pas équivalents. Une sieste de vingt minutes " +
                    "améliore l'attention et la mémoire à court terme. En revanche, elle ne suffit pas à consolider des apprentissages complexes.",
            ),
            p(
                "Selon une expérience menée en 2019, une sieste de quatre-vingt-dix minutes est plus efficace qu'une sieste de vingt minutes pour la mémoire des textes " +
                    "longs. Contrairement à la sieste courte, elle contient du sommeil lent profond, ce qui favorise la consolidation. La sieste courte est moins efficace " +
                    "que la nuit complète. Les participants qui avaient dormi huit heures ont obtenu 12 % de bonnes réponses en plus.",
            ),
            p(
                "La sieste est plus utile que le café pour retenir des listes de mots, alors que la caféine améliore surtout la vigilance. Le café masque la fatigue " +
                    "sans la réduire, tandis que le sommeil la supprime réellement. Les chercheurs recommandent donc de ne pas compter sur la caféine pour compenser " +
                    "une nuit trop courte.",
            ),
            h("Les effets de la privation de sommeil"),
            p(
                "Dormir moins de six heures par nuit pendant une semaine réduit nettement les performances cognitives. Les personnes privées de sommeil font plus " +
                    "d'erreurs d'attention et oublient plus facilement les informations nouvelles. Une privation de vingt-quatre heures altère la mémoire autant qu'un " +
                    "taux d'alcool dans le sang de 0,1 %.",
            ),
            p(
                "Les effets ne se limitent pas à la mémoire. La privation de sommeil augmente l'irritabilité, diminue la motivation et affaiblit les défenses " +
                    "immunitaires. Un adolescent qui dort cinq heures par nuit court plus de risques d'échouer à ses examens qu'un adolescent qui dort neuf heures.",
            ),
            h("Recommandations"),
            p(
                "Pour mieux retenir, il est recommandé d'apprendre dans la journée et de dormir suffisamment la nuit suivante. Les adultes devraient viser entre sept " +
                    "et neuf heures de sommeil. Une sieste de vingt minutes, en début d'après-midi, peut compléter une nuit courte sans gêner l'endormissement du soir.",
            ),
            p(
                "Il convient aussi d'éviter les écrans dans l'heure qui précède le coucher. Les étudiants ont intérêt à réviser un chapitre difficile avant de dormir " +
                    "plutôt que de veiller tard la veille d'un examen.",
            ),
            h("Conclusion"),
            p(
                "En conclusion, le sommeil n'est pas un temps perdu pour l'apprentissage : c'est une étape de la mémorisation. Les résultats montrent que dormir après " +
                    "avoir appris protège les souvenirs et que la privation de sommeil les fragilise. Une sieste aide à tenir, mais une nuit complète reste la meilleure " +
                    "façon de consolider ce que l'on a lu.",
            ),
            p(
                "Les études disponibles portent surtout sur des étudiants et sur de courtes périodes. Des recherches plus longues seraient nécessaires pour confirmer " +
                    "ces effets chez les adultes plus âgés.",
            ),
            h("Références"),
            p("Walker, M. (2017). Why We Sleep: Unlocking the Power of Sleep and Dreams. New York : Scribner."),
            p("Diekelmann, S., et Born, J. (2010). The memory function of sleep. Nature Reviews Neuroscience, 11(2), 114-126."),
            h("Annexe"),
            p(
                "Le questionnaire utilisé pour évaluer la qualité du sommeil comporte dix-neuf questions. Chaque participant l'a rempli chaque matin pendant deux " +
                    "semaines avant le début de l'expérience.",
            ),
            h("Exercices"),
            p(
                "Expliquez en quelques lignes la différence entre le sommeil lent profond et le sommeil paradoxal. Citez ensuite deux conséquences de la privation " +
                    "de sommeil sur la mémoire.",
            ),
        )

    val englishBlocks: List<RawBlock> =
        listOf(
            h("Reading on paper and on screen", 1),
            h("Abstract"),
            p(
                "This review compares reading on paper with reading on screen. Most studies find that readers understand long informational texts slightly better " +
                    "on paper. The gap is small for short texts, and it depends on how much time readers have.",
            ),
            h("Introduction"),
            p(
                "Millions of students now read their course material on tablets and phones. Teachers often ask whether this change affects what students remember. " +
                    "Research on the question started in the 1990s and has grown quickly since then.",
            ),
            h("Comprehension on paper and on screen"),
            p(
                "Reading comprehension is the ability to build a coherent mental picture of what a text says. A meta-analysis of 54 studies found that comprehension " +
                    "was higher on paper than on screen, with an effect size of 0.21. The difference was larger for informational texts than for stories.",
            ),
            p(
                "Readers who work on paper tend to judge their own understanding more accurately, whereas readers on screen are more often overconfident. " +
                    "Screen reading refers to any reading done on a device with a backlit display. Unlike paper, a screen invites frequent scrolling, which makes it " +
                    "harder to remember where a fact appeared on the page.",
            ),
            p(
                "Paper is better than screens for long texts that readers must study carefully. Screens are as good as paper for short news items, which readers " +
                    "usually skim in a few minutes. The authors conclude that the medium matters less than the way readers use it.",
            ),
            h("Time and attention"),
            p(
                "Under time pressure, readers on screen skim more and read fewer paragraphs in full. In one experiment, 72 undergraduates read a 2,000 word article " +
                    "in twenty minutes. Those who read on paper answered 11 % more questions correctly than those who read on a laptop.",
            ),
            p(
                "Notifications are a second problem. A reader who is interrupted every five minutes needs more time to finish a chapter and remembers fewer details. " +
                    "Turning off notifications is therefore more effective than increasing the font size.",
            ),
            h("Recommendations"),
            p(
                "Readers should print long documents that they need to remember. They should read short items on screen and switch off notifications while they " +
                    "study. Teachers should ask students to summarise a chapter from memory after reading it, whatever the medium.",
            ),
            h("Conclusion"),
            p(
                "In conclusion, paper keeps a small advantage for long informational texts, and the advantage grows when time is short. Most of the studies involve " +
                    "university students, so the findings may not apply to younger or older readers. The results suggest that habits matter more than devices.",
            ),
            h("References"),
            p("Delgado, P., Vargas, C., Ackerman, R., and Salmeron, L. (2018). Don't throw away your printed books. Educational Research Review, 25, 23-38."),
        )

    /** A document without any key section: only body sections, so that `KEY_SECTIONS` falls back to the first and last text sections. */
    val plainBlocks: List<RawBlock> =
        listOf(
            h("Les saisons de la forêt", 1),
            h("Le printemps"),
            p(
                "Au printemps, la forêt se réveille et les arbres retrouvent leurs feuilles. La sève monte dans les troncs et nourrit les bourgeons. Les oiseaux " +
                    "construisent leurs nids dans les branches basses.",
            ),
            h("L'été"),
            p(
                "En été, la canopée forme un toit épais qui laisse passer peu de lumière. Le sol reste frais et humide, ce qui favorise les champignons. " +
                    "Les insectes sont plus nombreux que pendant les autres saisons.",
            ),
            h("L'automne"),
            p(
                "À l'automne, les feuilles changent de couleur avant de tomber. Les arbres stockent des réserves dans leurs racines pour passer l'hiver. " +
                    "Les écureuils cachent des noisettes dans le sol.",
            ),
            h("L'hiver"),
            p(
                "En hiver, la forêt semble endormie, mais la vie continue sous la neige. Les cerfs cherchent leur nourriture dans l'écorce des jeunes arbres. " +
                    "Les graines attendent la chaleur pour germer.",
            ),
        )

    fun content(blocks: List<RawBlock>, language: String): DocumentContent = ContentBuilder.build(blocks, language)

    fun info(id: String, title: String, language: String, content: DocumentContent): DocumentInfo =
        DocumentInfo(
            id = id,
            title = title,
            language = language,
            format = DocFormat.TEXT,
            source = SourceKind.FILE,
            docType = DocType.SCIENTIFIC_ARTICLE,
            detectedType = DocType.SCIENTIFIC_ARTICLE,
            stats = DocStats(wordCount = content.sections.sumOf { it.wordCount }, sectionCount = content.sections.size),
            addedAt = 0,
        )

    /** A long body of text made of [paragraphs] distinct paragraphs of about [wordsEach] words, to exercise the chunking of models. */
    fun longBlocks(paragraphs: Int, wordsEach: Int): List<RawBlock> {
        val topics = listOf("la mémoire", "le sommeil", "la lecture", "l'attention", "le rappel", "la révision")
        val blocks = ArrayList<RawBlock>()
        blocks.add(h("Un long chapitre", 1))
        for (i in 0 until paragraphs) {
            val topic = topics[i % topics.size]
            val sentence = "Le chapitre numéro ${i + 1} explique que $topic dépend de la régularité des séances et du temps accordé à chacune d'elles. "
            val text = StringBuilder()
            while (text.split(" ").size < wordsEach) text.append(sentence)
            blocks.add(p(text.toString().trim()))
        }
        return blocks
    }
}
