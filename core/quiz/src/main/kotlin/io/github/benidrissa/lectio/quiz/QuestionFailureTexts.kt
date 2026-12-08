package io.github.benidrissa.lectio.quiz

/**
 * The two reasons that [LectioQuestionService] reports (in `GenerationProgress.Failed`) for a document that can never give
 * questions. They are shown to the person and, in the same words, matched on by the « Créer des défis » feeder of
 * feature/feed (`FluxFeederReasons`): rewording one here without the other makes the feeder treat the document as a passing
 * failure. A test in the app module pins that the two sides are equal.
 */
object QuestionFailureTexts {
    const val MISSING_DOCUMENT: String = "Ce document est introuvable dans la bibliothèque."
    const val NO_TEXT: String = "Ce document ne contient pas assez de texte courant pour préparer des questions."
}
