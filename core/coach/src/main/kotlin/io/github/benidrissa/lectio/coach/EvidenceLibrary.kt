package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.EvidenceLevel
import io.github.benidrissa.lectio.model.Reference
import io.github.benidrissa.lectio.model.Technique

/**
 * What research says, written from Part 1 of the design ("Analyse critique de la fiche") with its figures. Nothing here is softer or
 * stronger than the studies: where the evidence is narrow, the scope says so.
 */
internal object EvidenceLibrary {
    const val RAYNER_2016 = "rayner2016"
    const val DUGGAN_2009 = "duggan2009"
    const val ST_HILAIRE_2024 = "sthilaire2024"
    const val PAN_CARPENTER_2023 = "pan2023"
    const val PAN_SANA_2021 = "pan2021"
    const val PAN_2025 = "pan2025"
    const val MYERS_2024 = "myers2024"
    const val BUGG_2012 = "bugg2012"
    const val DUNLOSKY_2013 = "dunlosky2013"
    const val CLINTON_LISELL_2022 = "clinton2022"
    const val CLINTON_LISELL_2023 = "clinton2023"

    /** The eleven references of the design's list "Sciences de la lecture et de l'apprentissage", in its order. */
    val references: List<Reference> =
        listOf(
            Reference(
                RAYNER_2016,
                "Rayner, K., Schotter, E. R., Masson, M. E. J., Potter, M. C., et Treiman, R. (2016). So much to read, so little time: How do we read, and can speed reading help? Psychological Science in the Public Interest, 17(1), 4–34.",
                "https://doi.org/10.1177/1529100615623267",
            ),
            Reference(
                DUGGAN_2009,
                "Duggan, G. B., et Payne, S. J. (2009). Text skimming: The process and effectiveness of foraging through text under time pressure. Journal of Experimental Psychology: Applied, 15(3), 228–242.",
                "https://doi.org/10.1037/a0016995",
            ),
            Reference(
                ST_HILAIRE_2024,
                "St. Hilaire, K. J., Chan, J. C. K., et Ahn, D. (2024). Guessing as a learning intervention: A meta-analytic review of the prequestion effect. Psychonomic Bulletin & Review, 31, 411–441.",
                "https://doi.org/10.3758/s13423-023-02353-8",
            ),
            Reference(
                PAN_CARPENTER_2023,
                "Pan, S. C., et Carpenter, S. K. (2023). Prequestioning and pretesting effects: A review. Educational Psychology Review, 35(4), 97.",
                "https://doi.org/10.1007/s10648-023-09814-5",
            ),
            Reference(
                PAN_SANA_2021,
                "Pan, S. C., et Sana, F. (2021). Pretesting versus posttesting. Journal of Experimental Psychology: Applied.",
                "https://doi.org/10.1037/xap0000345",
            ),
            Reference(
                PAN_2025,
                "Pan, S. C., Schweppe, J., Teo, A. Z. J., Indrajaya, A., et Wenzel, N. (2025). Using ChatGPT-generated prequestions to improve memory and text comprehension. Journal of Applied Research in Memory and Cognition.",
                "https://doi.org/10.1037/mac0000254",
            ),
            Reference(
                MYERS_2024,
                "Myers, S. J., Hausman, H., et Rhodes, M. G. (2024). Testing effects for self-generated versus experimenter-provided questions. Journal of Experimental Psychology: Applied, 30(2), 241–257.",
                "https://doi.org/10.1037/xap0000487",
            ),
            Reference(
                BUGG_2012,
                "Bugg, J. M., et McDaniel, M. A. (2012). Selective benefits of question self-generation and answering for remembering expository text. Journal of Educational Psychology, 104(4), 922–931.",
                "https://doi.org/10.1037/a0028661",
            ),
            Reference(
                DUNLOSKY_2013,
                "Dunlosky, J., Rawson, K. A., Marsh, E. J., Nathan, M. J., et Willingham, D. T. (2013). Improving students' learning with effective learning techniques. Psychological Science in the Public Interest, 14(1), 4–58.",
                "https://doi.org/10.1177/1529100612453266",
            ),
            Reference(
                CLINTON_LISELL_2022,
                "Clinton-Lisell, V. (2022). Listening ears or reading eyes: A meta-analysis of reading and listening comprehension comparisons. Review of Educational Research, 92(4), 543–582.",
                "https://doi.org/10.3102/00346543211060871",
            ),
            Reference(
                CLINTON_LISELL_2023,
                "Clinton-Lisell, V. (2023). Does reading while listening to text improve comprehension compared to reading only? Educational Research: Theory and Practice, 34(3), 133–155.",
            ),
        )

    /** Every text goes through the typography pass once: no-break spaces before `:` `;` `?` `!` and inside « guillemets ». */
    fun evidence(technique: Technique): Evidence = evidences.getValue(technique)

    private val evidences: Map<Technique, Evidence> =
        Technique.entries.associateWith { technique ->
            val raw = rawEvidence(technique)
            raw.copy(
                scope = FrenchText.typography(raw.scope),
                summary = FrenchText.typography(raw.summary),
                caveat = FrenchText.typography(raw.caveat),
            )
        }

    private fun rawEvidence(technique: Technique): Evidence =
        when (technique) {
            Technique.SKIM ->
                Evidence(
                    technique = technique,
                    level = EvidenceLevel.MODERATE,
                    scope = "pour les idées principales",
                    summary =
                        "Dans l'étude de Duggan et Payne (2009), survoler un texte a amélioré la mémoire des idées importantes, mais pas celle des détails ni les inférences. " +
                            "L'avantage n'a pas été retrouvé dans l'expérience 2, où le survol ne faisait pas mieux que la lecture de la moitié de chaque paragraphe, " +
                            "ni dans l'expérience 3A, avec une présentation de type site web peu reliée : le bénéfice semble venir de la couverture de tout le texte, " +
                            "non d'un talent pour repérer l'important. Ce n'est pas de la lecture rapide : Rayner et al. (2016) écartent la lecture mot par mot accélérée " +
                            "et la suppression de la voix intérieure.",
                    caveat = "Ce mode retient l'essentiel, pas les détails.",
                    references = listOf(DUGGAN_2009, RAYNER_2016),
                )
            Technique.PREQUESTIONS ->
                Evidence(
                    technique = technique,
                    level = EvidenceLevel.HIGH,
                    scope = "pour l'information visée",
                    summary =
                        "La méta-analyse de St. Hilaire et al. (2024) trouve un effet modéré sur l'information visée par les questions (g = 0,54) et un effet " +
                            "pratiquement nul sur le reste du texte (g = 0,04). L'effet est plus fort quand on essaie de deviner la réponse (g = 0,65) que lorsqu'on se " +
                            "contente de lire la question (g = 0,22). Les études (voir la revue de Pan et Carpenter, 2023) portent surtout sur des questions fournies : Pan et Sana (2021) n'ont pas testé de " +
                            "questions inventées par les lecteurs, Myers et al. (2024) n'ont trouvé aucun bénéfice aux questions que l'on se pose soi-même (posées après " +
                            "la lecture), et Bugg et McDaniel (2012) n'en trouvent que pour les questions conceptuelles. Des pré-questions écrites par une IA ont donné " +
                            "d'aussi bons résultats que celles d'humains (Pan et al., 2025), mais sur un seul texte court et avec un délai court.",
                    caveat = "Les pré-questions aident surtout à retenir ce sur quoi elles portent.",
                    references = listOf(ST_HILAIRE_2024, PAN_CARPENTER_2023, PAN_SANA_2021, PAN_2025, MYERS_2024, BUGG_2012),
                )
            Technique.RECALL ->
                Evidence(
                    technique = technique,
                    level = EvidenceLevel.HIGH,
                    scope = "pour le rappel libre",
                    summary =
                        "Dunlosky et al. (2013) classent l'auto-test parmi les techniques d'utilité élevée, et la relecture comme le surlignage parmi celles d'utilité faible. " +
                            "Le rappel libre, qui consiste à écrire de mémoire les idées principales, est validé. Inventer ses propres questions de révision l'est beaucoup " +
                            "moins : Myers et al. (2024) n'ont trouvé aucun bénéfice, et parfois de moins bons résultats.",
                    caveat = "Seul le rappel libre est validé : inventer ses propres questions de révision l'est beaucoup moins.",
                    references = listOf(DUNLOSKY_2013, MYERS_2024),
                )
            Technique.SPACED_REVIEW ->
                Evidence(
                    technique = technique,
                    level = EvidenceLevel.HIGH,
                    scope = "pour retenir dans la durée",
                    summary =
                        "Dunlosky et al. (2013) rangent la répétition espacée parmi les techniques d'utilité élevée. C'est une technique à part entière, distincte du rappel : " +
                            "elle consiste à répartir les révisions dans le temps plutôt qu'à les concentrer.",
                    caveat = "Les intervalles de J+1, J+7 et J+30 sont indicatifs : ils viennent de la pratique, pas d'une étude.",
                    references = listOf(DUNLOSKY_2013),
                )
            Technique.FULL_ROUTINE ->
                Evidence(
                    technique = technique,
                    level = EvidenceLevel.UNTESTED,
                    scope = "combinaison jamais testée telle quelle",
                    summary =
                        "Chaque technique a été étudiée seule : personne n'a mesuré l'enchaînement pré-questions, survol ou lecture, rappel et révisions proposé ici. " +
                            "Les effets pourraient même s'opposer : les pré-questions concentrent l'attention sur certaines informations (effet nul sur le reste du texte, " +
                            "St. Hilaire et al., 2024), alors que le survol cherche à couvrir l'ensemble du texte (Duggan et Payne, 2009).",
                    caveat = "Cette combinaison n'a pas été testée telle quelle par la recherche.",
                    references = listOf(ST_HILAIRE_2024, DUGGAN_2009, DUNLOSKY_2013),
                )
            Technique.LISTENING ->
                Evidence(
                    technique = technique,
                    level = EvidenceLevel.HIGH,
                    scope = "compréhension globalement équivalente",
                    summary =
                        "Dans la méta-analyse de Clinton-Lisell (2022), qui regroupe 46 études et ${FrenchText.count(4687)} participants, lire ou écouter donne une compréhension globalement " +
                            "équivalente : la différence n'est pas fiable (g = 0,07). La lecture garde un avantage quand le lecteur avance à son propre rythme (g = 0,13) " +
                            "et pour la compréhension inférentielle (g = 0,36). Lire en écoutant n'apporte qu'un bénéfice minime (g = 0,18), qui disparaît quand le lecteur " +
                            "choisit son rythme (Clinton-Lisell, 2023).",
                    caveat = "La lecture garde un léger avantage à son propre rythme et pour les inférences. Au-delà de 1,5x, la compréhension baisse, comme pour la lecture rapide (Rayner et al., 2016).",
                    references = listOf(CLINTON_LISELL_2022, CLINTON_LISELL_2023, RAYNER_2016),
                )
        }

    /** The "Limites des études" box (weakness 7 of the design), plus the figures that come from practice (weakness 5). */
    val studyLimits: List<String> by lazy { rawStudyLimits.map(FrenchText::typography) }

    private val rawStudyLimits: List<String> =
        listOf(
            "La plupart des études portent sur des étudiants, non sur l'ensemble des lecteurs.",
            "Les textes sont courts et le plus souvent de la vulgarisation : par exemple deux textes d'environ ${FrenchText.count(3000)} mots, lus par une trentaine d'étudiants, chez Duggan et Payne (2009).",
            "Les études sont menées en anglais : aucune ne porte sur des lecteurs francophones.",
            "Elles se déroulent en laboratoire, sur écran, avec un temps imposé : aucune ne porte sur la lecture sur téléphone.",
            "Aucune n'a testé des livres entiers ni des articles scientifiques complets.",
            "Chaque technique a été étudiée seule : leur combinaison n'a jamais été testée telle quelle.",
            "Les durées et les nombres de questions proposés (par exemple 3 à 5 questions) sont indicatifs : ils viennent de la pratique, pas d'une étude.",
            "L'efficacité de cette application n'a pas été mesurée : elle combine des techniques validées séparément.",
        )
}
