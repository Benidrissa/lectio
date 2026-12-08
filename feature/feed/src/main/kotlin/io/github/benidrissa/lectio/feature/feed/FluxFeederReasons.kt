package io.github.benidrissa.lectio.feature.feed

/**
 * The two failure reasons that the question service reports for a document that can never give questions, copied here
 * because this module does not depend on core/quiz. [FluxFeeder] matches the reason of a failed generation on these exact
 * texts to set the document aside for good. They must stay equal to `QuestionFailureTexts` of core/quiz (the texts of
 * `LectioQuestionService`); a test in the app module pins that.
 */
object FluxFeederReasons {
    const val NO_TEXT: String = "Ce document ne contient pas assez de texte courant pour préparer des questions."
    const val MISSING_DOCUMENT: String = "Ce document est introuvable dans la bibliothèque."
}
