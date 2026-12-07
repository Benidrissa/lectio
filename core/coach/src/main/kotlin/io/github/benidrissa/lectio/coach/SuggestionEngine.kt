package io.github.benidrissa.lectio.coach

import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.model.Suggestion
import io.github.benidrissa.lectio.model.readingMinutes

/** What the rules decided before the words are written: which rule, which plan, and a title when the plan's own name would not do. */
internal data class Choice(val ruleId: String, val plan: ReadingPlan, val title: String? = null)

/**
 * Everything a rule looks at: the document, the goal, and the time compared with what the document needs. With a [part] (a chapter of
 * a long book), the reasoning is about that part: its word count stands for the document's. Which parts the chapter holds (summary,
 * conclusion, figures) is not known here, so none is claimed.
 */
internal class Situation(val document: DocumentInfo, val part: DocumentPart?, val goal: Goal, minutes: Int, wordsPerMinute: Int) {
    val minutes: Int = minutes.coerceAtLeast(1)
    val wordsPerMinute: Int = wordsPerMinute
    val stats =
        if (part == null) {
            document.stats
        } else {
            document.stats.copy(wordCount = part.wordCount.coerceAtLeast(0), hasAbstract = false, hasConclusion = false, figureCount = 0)
        }
    val type: DocType = document.docType
    val bucket: TimeBucket = TimeBucket.of(this.minutes)
    val words: Int = stats.wordCount

    /** Minutes needed to read the whole text. */
    val fullMinutes: Double = Estimator.fullMinutes(words, wordsPerMinute)

    /** The whole text can be read in the time available. */
    val fitsInTime: Boolean = fullMinutes <= this.minutes

    /** "Long document" of the table: reading it in full takes several times longer than the time available. */
    val longForTime: Boolean = words > 0 && fullMinutes >= LONG_FACTOR * this.minutes

    fun raw(plan: ReadingPlan): Double = Estimator.rawMinutes(stats, plan, wordsPerMinute)

    /** The plan fits the time, with a little tolerance since every duration is indicative. */
    fun fits(plan: ReadingPlan): Boolean = raw(plan) <= minutes * FIT_TOLERANCE

    companion object {
        const val LONG_FACTOR = 3.0
        const val FIT_TOLERANCE = 1.1
    }
}

/** The rules table of design 2.4, completed so that every type, goal and time has an explainable answer. */
internal object SuggestionEngine {
    /** A plan that takes more than this many times the time available is too long for one sitting. */
    private const val PLAN_TOLERANCE = 1.25

    private fun plan(
        prequestions: Boolean = false,
        reading: ReadingMode = ReadingMode.FULL,
        recall: Boolean = false,
        spacedReviews: Boolean = false,
        focus: PlanFocus = PlanFocus.WHOLE_DOCUMENT,
    ) = ReadingPlan(prequestions = prequestions, reading = reading, recall = recall, spacedReviews = spacedReviews, focus = focus)

    private val skim = plan(reading = ReadingMode.SKIM)
    private val skimThenTargeted = plan(reading = ReadingMode.SKIM_THEN_TARGETED)
    private val questionsSkimTargeted = plan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED)
    private val questionsFull = plan(prequestions = true)
    private val questionsReadRecallReviews = plan(prequestions = true, recall = true, spacedReviews = true)
    private val fullRoutine = plan(prequestions = true, reading = ReadingMode.SKIM_THEN_TARGETED, recall = true, spacedReviews = true)
    private val questionsSkimRecallReviews = plan(prequestions = true, reading = ReadingMode.SKIM, recall = true, spacedReviews = true)
    private val questionsSkimRecallReviewsKey = questionsSkimRecallReviews.copy(focus = PlanFocus.KEY_SECTIONS)
    private val reportShort = plan(prequestions = true, reading = ReadingMode.SKIM, focus = PlanFocus.KEY_SECTIONS)

    fun suggest(document: DocumentInfo, part: DocumentPart?, goal: Goal, minutes: Int, history: List<SessionRecord>, wordsPerMinute: Int): Suggestion {
        val situation = Situation(document, part, goal, minutes, wordsPerMinute)
        val base = choose(situation)
        val tuned = Personalization.tune(situation, base, history)
        return if (tuned == null) {
            build(situation, base, null)
        } else {
            build(situation, Choice("personal-${base.ruleId}", tuned.plan), tuned)
        }
    }

    /** The plan the rules give, before any personal tuning. */
    fun choose(s: Situation): Choice {
        // Rule 7: a narrative never gets a technique, whatever the goal or the time.
        if (s.type == DocType.NARRATIVE) return Choice("narrative", plan(), "Lecture normale")
        // Rule 6: a document much longer than the time available.
        if (s.bucket == TimeBucket.VERY_SHORT && s.longForTime) return Choice("long-very-short", skim, "Survol et suite à planifier")
        return when (s.goal) {
            Goal.TRIAGE -> Choice(if (s.bucket <= TimeBucket.SHORT) "triage-short" else "triage-ample", skim)
            Goal.UNDERSTAND -> understand(s)
            Goal.RETAIN -> retain(s)
        }
    }

    private fun understand(s: Situation): Choice =
        when (s.bucket) {
            TimeBucket.VERY_SHORT ->
                Choice("understand-very-short", if (s.type == DocType.REPORT) skim.copy(focus = PlanFocus.KEY_SECTIONS) else skim)
            TimeBucket.SHORT ->
                if (s.type == DocType.REPORT) Choice("report-understand-short", reportShort) else Choice("understand-short", skimThenTargeted)
            TimeBucket.MEDIUM ->
                Choice(if (s.type == DocType.SCIENTIFIC_ARTICLE) "article-understand-medium" else "understand-medium", questionsSkimTargeted)
            TimeBucket.LONG -> firstFitting(s, "understand-long", listOf(questionsFull, questionsSkimTargeted))
        }

    private fun retain(s: Situation): Choice =
        when (s.bucket) {
            // Reviews are made from pre-questions, which five minutes cannot hold: skim, then recall.
            TimeBucket.VERY_SHORT -> Choice("retain-very-short", plan(reading = ReadingMode.SKIM, recall = true))
            TimeBucket.SHORT -> firstFitting(s, "retain-short", retainChain)
            TimeBucket.MEDIUM -> firstFitting(s, "retain-medium", retainChain)
            TimeBucket.LONG ->
                when (s.type) {
                    DocType.SCIENTIFIC_ARTICLE -> Choice("article-retain-long", questionsReadRecallReviews)
                    DocType.TEXTBOOK -> Choice("textbook-retain-long", fullRoutine)
                    else -> firstFitting(s, "retain-long", listOf(questionsReadRecallReviews) + retainChain)
                }
        }

    /** From the fullest plan to the lightest: the first that fits the time wins. */
    private val retainChain = listOf(fullRoutine, questionsSkimRecallReviews, questionsSkimRecallReviewsKey)

    private fun firstFitting(s: Situation, ruleId: String, candidates: List<ReadingPlan>): Choice =
        Choice(ruleId, candidates.firstOrNull { s.fits(it) } ?: candidates.last())

    /** The suggestion with its words. [tuned] is set when the person's earlier sessions changed the rules' answer. */
    private fun build(s: Situation, choice: Choice, tuned: Tuned?): Suggestion {
        val plan = choice.plan
        val raw = s.raw(plan)
        val planTheRest = s.longForTime || raw > s.minutes * PLAN_TOLERANCE
        val pureSkim = plan.reading == ReadingMode.SKIM && !plan.prequestions && !plan.recall
        val estimate = Estimator.minutes(s.stats, plan, s.wordsPerMinute)
        // A skim is paced by the time budget, and a plan that does not fit is cut at the time available: the rest is planned.
        val estimated = if (planTheRest || pureSkim) minOf(estimate, s.minutes) else estimate
        val part = s.part
        return Suggestion(
            plan = if (part == null) plan else plan.copy(firstBlock = part.firstBlock, lastBlock = part.lastBlock),
            ruleId = choice.ruleId,
            title = choice.title ?: Explanations.title(plan),
            explanation = FrenchText.typography(Explanations.explanation(s, choice, tuned)),
            notes = Explanations.notes(s, plan, planTheRest, tuned != null).map(FrenchText::typography),
            estimatedMinutes = estimated,
            planTheRest = planTheRest,
            personalized = tuned != null,
        )
    }
}

/** The words of the suggestions. Every sentence is French, plain text, with the real figures of the document. */
internal object Explanations {
    /** Short name of a plan: "Survol", "Pré-questions, survol et lecture ciblée", "Routine complète"... */
    fun title(plan: ReadingPlan): String {
        if (plan.isPlainReading) return "Lecture complète"
        if (plan.prequestions && plan.reading == ReadingMode.SKIM_THEN_TARGETED && plan.recall && plan.spacedReviews) return "Routine complète"
        val parts = ArrayList<String>()
        if (plan.prequestions) parts.add("pré-questions")
        when (plan.reading) {
            ReadingMode.SKIM -> parts.add("survol")
            ReadingMode.SKIM_THEN_TARGETED -> {
                parts.add("survol")
                parts.add("lecture ciblée")
            }
            ReadingMode.FULL -> parts.add("lecture")
        }
        if (plan.recall) parts.add("rappel")
        if (plan.spacedReviews) parts.add("révisions")
        val name = FrenchText.capitalize(FrenchText.joinAnd(parts))
        return if (plan.focus == PlanFocus.KEY_SECTIONS) "$name sur les parties clés" else name
    }

    /**
     * Four moves, in this order: the situation with the real figures, what is proposed, what the studies show and do not show, and why
     * it fits the goal and the time. Plain text, no Markdown.
     */
    fun explanation(s: Situation, choice: Choice, tuned: Tuned?): String {
        val plan = choice.plan
        val sentences = ArrayList<String>()
        sentences.add(situation(s))
        if (choice.ruleId == "narrative") {
            sentences.addAll(narrative(s))
            return sentences.joinToString(" ")
        }
        if (tuned != null) sentences.add(personal(tuned))
        sentences.add(proposal(s, plan))
        sentences.addAll(studies(plan))
        sentences.add(why(s, choice, tuned))
        return sentences.joinToString(" ")
    }

    /** Below this many words a part (a bare title page, a one-line section) is hardly worth a session of its own. */
    private const val TINY_PART_WORDS = 120

    private val chapterWord = Regex("""(?i)^\s*(chapitre|chapter|unit[ée]|unit|le[cç]on|lesson|module)\b""")
    private val partWord = Regex("""(?i)^\s*(partie|part)\b""")
    private val topNumber = Regex("""^\s*\d{1,3}[.)]?\s+\p{L}""")
    private val subNumber = Regex("""^\s*\d{1,3}\.\d""")

    /** "Le chapitre « 3. Cell Structure »", "La section « 3.1 Studying Cells »", "Cette partie": how a part is named. */
    fun partSubject(part: DocumentPart): String {
        val title = part.title.trim()
        if (title.isEmpty()) return "Cette partie"
        val noun =
            when {
                chapterWord.containsMatchIn(title) -> "Le chapitre"
                partWord.containsMatchIn(title) -> "La partie"
                topNumber.containsMatchIn(title) && !subNumber.containsMatchIn(title) -> "Le chapitre"
                part.level <= 1 -> "Le chapitre"
                else -> "La section"
            }
        return "$noun « $title »"
    }

    private fun subject(s: Situation): String = s.part?.let(::partSubject) ?: FrenchText.subject(s.type)

    private fun situation(s: Situation): String {
        val subject = subject(s)
        if (s.words <= 0) return "$subject ne contient aucun texte courant que je puisse mesurer, et vous avez ${FrenchText.duration(s.minutes)}."
        return "$subject fait ${FrenchText.words(s.words)} et vous avez ${FrenchText.duration(s.minutes)}."
    }

    /** The minutes needed to read everything, as words: "39 minutes". */
    private fun fullTime(s: Situation): String = FrenchText.duration(readingMinutes(s.words, s.wordsPerMinute))

    private fun narrative(s: Situation): List<String> =
        listOf(
            "Je vous propose une lecture normale, ou une écoute si vous préférez : je ne suggère aucune technique pour un récit.",
            "Les études sur le survol, les pré-questions et le rappel portent sur des textes informatifs, pas sur des romans ni des nouvelles ; elles ne disent rien de leur effet sur un récit.",
            "Écouter donne par ailleurs une compréhension globalement équivalente à lire (Clinton-Lisell, 2022).",
        ) + if (s.words > 0) listOf("Le lire en entier prendrait environ ${fullTime(s)}.") else emptyList()

    private fun personal(t: Tuned): String =
        "D'après vos sessions précédentes, « ${t.baseTitle} », que je propose d'habitude pour ce type de document, cet objectif et ce temps, " +
            "ne vous a pas semblé utile (${FrenchText.sessions(t.baseNotUseful)} sur ${t.baseRated}), alors que « ${t.title} » vous a semblé utile " +
            "(${FrenchText.sessions(t.useful)} sur ${t.rated}). Je vous propose donc cette seconde méthode."

    /** The parts of the document that a skim goes through, naming only those the document really has. */
    fun skimParts(s: Situation): List<String> {
        val st = s.stats
        val parts = ArrayList<String>()
        if (s.part != null && s.part.lastBlock > s.part.firstBlock) parts.add("titres")
        if (st.hasAbstract) parts.add(if (s.type == DocType.REPORT) "synthèse" else "résumé")
        if (st.figureCount > 0) parts.add("figures")
        if (st.hasConclusion) parts.add(if (s.type == DocType.REPORT) "conclusions ou recommandations" else "conclusion")
        parts.add(if (st.paragraphCount > 0) "première phrase de chaque paragraphe" else "première phrase de chaque passage")
        return parts
    }

    /** The summing-up parts that exist, as a phrase ("la synthèse et les conclusions ou recommandations"), or null when there are none. */
    private fun keyParts(s: Situation): String? {
        val parts = ArrayList<String>()
        if (s.stats.hasAbstract) parts.add(if (s.type == DocType.REPORT) "la synthèse" else "le résumé")
        if (s.stats.hasConclusion) parts.add(if (s.type == DocType.REPORT) "les conclusions ou recommandations" else "la conclusion")
        return if (parts.isEmpty()) null else FrenchText.joinAnd(parts)
    }

    private fun skimPhrase(s: Situation, plan: ReadingPlan, alone: Boolean): String {
        if (plan.focus == PlanFocus.KEY_SECTIONS) {
            if (s.part != null) return "un survol des passages qui font le point dans cette partie"
            val key = keyParts(s)
            return when {
                key == null -> "un survol de ses parties principales, car je n'y repère aucune partie qui fasse le point"
                alone -> "un survol des parties clés : $key"
                else -> "un survol des parties clés ($key)"
            }
        }
        val parts = FrenchText.joinAnd(skimParts(s))
        return if (alone) "un survol : $parts" else "un survol ($parts)"
    }

    private fun proposal(s: Situation, plan: ReadingPlan): String {
        if (plan.isPlainReading) return "Je vous propose la lecture du texte en entier, sans autre technique."
        if (plan.reading == ReadingMode.SKIM && !plan.prequestions && !plan.recall && !plan.spacedReviews) {
            return "Je vous propose ${skimPhrase(s, plan, alone = true)}."
        }
        val steps = ArrayList<String>()
        if (plan.prequestions) steps.add("quelques pré-questions, auxquelles vous essayez de répondre avant de lire")
        when (plan.reading) {
            ReadingMode.SKIM -> steps.add(skimPhrase(s, plan, alone = false))
            ReadingMode.SKIM_THEN_TARGETED -> {
                steps.add(skimPhrase(s, plan, alone = false))
                steps.add("la lecture attentive des passages qui comptent pour vous")
            }
            ReadingMode.FULL -> steps.add("la lecture du texte en entier")
        }
        if (plan.recall) steps.add("un rappel : vous écrivez ou dictez de mémoire ce que vous avez retenu")
        if (plan.spacedReviews) steps.add("des révisions espacées, à 1, 7 et 30 jours environ")
        return if (steps.size == 1) "Je vous propose ${steps[0]}." else "Je vous propose, dans l'ordre : ${steps.joinToString(", puis ")}."
    }

    /**
     * What the studies show and do not show about each technique of the plan, in as few sentences as the plan allows: one "Les études
     * montrent que..." however many techniques there are, so that a long routine does not read as a list of the same opening.
     */
    private fun studies(plan: ReadingPlan): List<String> {
        val pureSkim = plan.reading == ReadingMode.SKIM && !plan.prequestions && !plan.recall && !plan.spacedReviews
        if (pureSkim) return listOf("Les études montrent que cela aide à retenir les idées principales, mais pas les détails.")
        val claims = ArrayList<String>()
        if (plan.reading != ReadingMode.FULL) claims.add("le survol aide à retenir les idées principales, mais pas les détails")
        if (plan.prequestions) {
            claims.add("essayer de répondre à des questions avant de lire, même au hasard, aide à retenir ce sur quoi elles portent, mais très peu le reste du texte")
        }
        when {
            plan.recall && plan.spacedReviews ->
                claims.add("se rappeler de mémoire ce que l'on vient de lire, puis espacer les révisions, comptent parmi les techniques les plus utiles")
            plan.recall -> claims.add("se rappeler de mémoire ce que l'on vient de lire compte parmi les techniques les plus utiles")
            plan.spacedReviews -> claims.add("espacer les révisions compte parmi les techniques les plus utiles")
        }
        val out = ArrayList<String>()
        if (claims.isNotEmpty()) {
            val clauses = claims.mapIndexed { i, claim -> if (i > 0 && i == claims.lastIndex) "et que $claim" else "que $claim" }
            out.add("Les études montrent ${clauses.joinToString(" ; ")}.")
        }
        if (plan.spacedReviews) {
            out.add("En revanche, inventer soi-même ses questions de révision est beaucoup moins bien établi : les cartes de révision viennent de questions vérifiées.")
        }
        if (plan.isPlainReading) out.add("Aucune étude ne montre qu'une technique ferait mieux ou moins bien que la lecture complète dans votre cas : c'est à vous de juger.")
        return out
    }

    /** Why the plan fits the goal and the time, with what a full reading would cost. */
    private fun why(s: Situation, choice: Choice, tuned: Tuned?): String {
        val plan = choice.plan
        if (s.words <= 0) {
            return if (s.part != null) {
                "Je n'ai repéré aucun texte courant dans cette partie (un titre de chapitre, par exemple) : choisissez-en une autre."
            } else {
                "Je n'ai repéré aucun texte courant dans ce document : vérifiez qu'il a été importé en entier."
            }
        }
        val time = FrenchText.duration(s.minutes)
        val full = fullTime(s)
        if (tuned != null) return "C'est la méthode qui vous a le mieux servi jusqu'ici dans cette situation ; lire le texte en entier prendrait environ $full."
        if (choice.ruleId == "long-very-short") {
            return "C'est bien plus long que le temps dont vous disposez : le lire en entier prendrait environ $full. " +
                "Le survol en donne une vue d'ensemble, et je vous propose de planifier la lecture du reste."
        }
        return when (s.goal) {
            Goal.TRIAGE ->
                when {
                    s.bucket >= TimeBucket.MEDIUM ->
                        "Pour trier, un aperçu de l'ensemble suffit, même si vous avez du temps (le lire en entier prendrait environ $full) : " +
                            "vous pourrez choisir ensuite une méthode plus approfondie si le texte vous concerne."
                    s.fitsInTime ->
                        "Pour savoir si ce texte vous concerne, un aperçu de l'ensemble suffit, alors que le lire en entier prendrait environ $full : vous gardez du temps pour la suite."
                    else ->
                        "Pour savoir si ce texte vous concerne, un aperçu de l'ensemble suffit : inutile d'essayer de tout lire en $time, alors qu'il en faudrait environ $full."
                }
            Goal.UNDERSTAND ->
                when {
                    plan.focus == PlanFocus.KEY_SECTIONS ->
                        "Pour saisir l'essentiel en $time, il est raisonnable de vous en tenir aux parties qui font le point (le lire en entier demanderait environ $full) ; " +
                            "les pré-questions vous aident à repérer ce que vous cherchez."
                    plan.reading == ReadingMode.FULL ->
                        "Vous avez le temps de le lire en entier (environ $full) : les pré-questions orientent votre attention vers ce que vous voulez comprendre."
                    !s.fitsInTime ->
                        "Le temps ne suffit pas pour tout lire (environ $full en entier) : le survol couvre l'ensemble, " +
                            "et la lecture ciblée se concentre sur les passages qui comptent pour ce que vous voulez comprendre."
                    else ->
                        "Vous pourriez le lire en entier en environ $full, mais pour comprendre un point précis, situer d'abord ce point dans l'ensemble " +
                            "puis lire de près les passages qui comptent évite de consacrer votre temps au reste."
                }
            Goal.RETAIN -> {
                val principle = "Pour retenir durablement, le plus important est de vous tester sur ce que vous avez lu, puis d'espacer vos révisions."
                when {
                    plan.reading == ReadingMode.SKIM && !plan.prequestions ->
                        "Avec $time, il n'y a pas la place pour une routine complète (le lire en entier prendrait environ $full) : " +
                            "le survol couvre l'ensemble, et le rappel vous aide à vérifier ce que vous en avez retenu. " +
                            "Je ne programme pas de révisions espacées, qui demandent des pré-questions : prévoyez plus de temps si vous voulez retenir durablement."
                    plan.reading == ReadingMode.FULL ->
                        if (s.fitsInTime) {
                            "$principle Vous avez le temps de le lire en entier (environ $full)."
                        } else {
                            "$principle Il faudrait environ $full pour le lire en entier : prévoyez plusieurs séances, je vous propose de planifier la suite."
                        }
                    plan.focus == PlanFocus.KEY_SECTIONS ->
                        "$principle Le lire en entier prendrait environ $full, plus que votre temps : je vous propose de vous concentrer sur les parties qui font le point."
                    s.fits(plan) ->
                        "$principle Le lire en entier prendrait environ $full ; en $time, vous avez le temps de le parcourir puis de lire de près ce qui compte."
                    else ->
                        "$principle Le temps ne suffit pas pour tout lire en détail (environ $full en entier) : le survol et la lecture ciblée couvrent l'essentiel."
                }
            }
        }
    }

    /** The part in the middle of a sentence: "le chapitre « 3. Cell Structure »", "cette partie". */
    private fun partName(part: DocumentPart): String = partSubject(part).replaceFirstChar { it.lowercase() }

    fun notes(s: Situation, plan: ReadingPlan, planTheRest: Boolean, personalized: Boolean): List<String> {
        val notes = ArrayList<String>()
        val techniques = listOf(plan.prequestions, plan.reading != ReadingMode.FULL, plan.recall, plan.spacedReviews).count { it }
        if (techniques >= 2) notes.add("Cette combinaison n'a pas été testée telle quelle par la recherche : chaque technique a été étudiée séparément.")
        if (plan.prequestions) notes.add("Les pré-questions aident surtout à retenir ce sur quoi elles portent.")
        if (plan.reading != ReadingMode.FULL) notes.add("Ce mode retient l'essentiel, pas les détails.")
        if (plan.spacedReviews) notes.add("Les intervalles de révision (1, 7 et 30 jours) sont indicatifs : ils viennent de la pratique, pas d'une étude.")
        if (planTheRest && s.words > 0) {
            notes.add(
                "Ce texte demande plus de temps que vous n'en avez : cette séance en couvre une partie, et vous pourrez planifier la suite. " +
                    "Lu en entier, il prendrait environ ${fullTime(s)}.",
            )
            if (s.part == null && s.longForTime && s.document.stats.headingCount >= 2) {
                notes.add("Ce document est bien plus long que votre temps : vous pouvez aussi choisir un chapitre ou une section, et travailler sur cette partie seulement.")
            }
        }
        if (s.part != null) {
            notes.add("Cette séance porte sur ${partName(s.part)} seulement : le reste du document n'est pas concerné.")
            if (s.words in 1 until TINY_PART_WORDS) {
                notes.add("Cette partie est très courte (${FrenchText.words(s.words)}) : elle ne contient guère de quoi travailler, vous voudrez peut-être en choisir une autre.")
            }
        }
        for (warning in s.document.warnings) {
            when (warning) {
                ImportWarning.OCR_USED, ImportWarning.OCR_LOW_QUALITY ->
                    notes.add("Le texte de ce document vient d'une reconnaissance de caractères : il peut contenir des erreurs, et les passages proposés aussi.")
                ImportWarning.COMPLEX_LAYOUT -> notes.add("La mise en page de ce document est complexe : l'extraction du texte peut être imparfaite.")
                ImportWarning.TRUNCATED -> notes.add("Une partie seulement du document a pu être lue : ce que je propose porte sur cette partie.")
                ImportWarning.ABSTRACT_ONLY ->
                    notes.add(
                        if (s.stats.hasAbstract) {
                            "Seul le résumé de ce document a pu être importé : ce que je propose porte sur ce résumé, non sur l'ouvrage entier."
                        } else {
                            "Seul le début de ce document a pu être importé : ce que je propose porte sur ce texte, non sur l'ouvrage entier."
                        },
                    )
            }
        }
        if (personalized) notes.add("Cette adaptation vient de vos propres évaluations, qui restent sur votre téléphone. Vous pouvez toujours choisir une autre méthode.")
        if (s.type == DocType.NARRATIVE) notes.add("Les études sur ces techniques portent sur des textes informatifs : elles ne disent rien des récits.")
        notes.add("Les durées annoncées sont indicatives : elles viennent de la pratique, pas d'une étude.")
        return notes.distinct()
    }
}
