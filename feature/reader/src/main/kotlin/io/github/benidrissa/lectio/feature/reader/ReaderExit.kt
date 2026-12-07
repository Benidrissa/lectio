package io.github.benidrissa.lectio.feature.reader

/** Why the reader was left through one of its own actions. */
enum class ReaderExit {
    /** "J'ai terminé" : go on to the next step of the session (recall or wrap-up). */
    DONE,

    /** The "Rappel" button of the toolbar. */
    RECALL,

    /** The "Questions" button of the toolbar. */
    QUESTIONS,
}
