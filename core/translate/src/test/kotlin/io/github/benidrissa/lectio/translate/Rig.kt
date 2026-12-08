package io.github.benidrissa.lectio.translate

import io.github.benidrissa.lectio.model.AiStatus
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.TranslationDirection
import io.github.benidrissa.lectio.model.TranslationSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.io.File

/** Short waits, so that a test steps through minutes in no time. */
internal val fastTuning = Tuning(networkBackoffMs = listOf(10, 20, 40), rateBackoffMs = listOf(50, 100), busyBackoffMs = listOf(10), cooldownMs = 500, maxCooldowns = 2)

/** A translator over a fake library, a scripted model and a temporary directory, on the test scheduler. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class Rig(
    val translator: LectioTranslator,
    val dir: File,
    val llm: ScriptedLlm,
    val settings: FakeSettings,
    val documents: FakeDocuments,
) {
    fun open(direction: TranslationDirection = TranslationDirection.FR_TO_EN, id: String = "doc"): TranslationSession = translator.open(id, direction)

    /** Where the translations of a document are kept. */
    fun root(id: String = "doc") = File(dir, id)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.rig(
    content: DocumentContent,
    llm: ScriptedLlm = ScriptedLlm(),
    tuning: Tuning = fastTuning,
    settings: FakeSettings = FakeSettings(),
    dir: File = tempDir("engine"),
    documents: FakeDocuments = FakeDocuments(content),
    status: AiStatus? = null,
    // A scope of its own on the test's scheduler: advanceUntilIdle() does not run what lives in backgroundScope.
    scope: CoroutineScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
): Rig {
    var n = 0
    val translator =
        LectioTranslator(documents, llm, { status }, settings, { File(dir, it) }, scope, { testScheduler.currentTime }, tuning, { "id${n++}" }, StandardTestDispatcher(testScheduler))
    return Rig(translator, dir, llm, settings, documents)
}
