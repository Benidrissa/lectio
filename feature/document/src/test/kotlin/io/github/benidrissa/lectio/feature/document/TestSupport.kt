package io.github.benidrissa.lectio.feature.document

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.SessionRecord
import io.github.benidrissa.lectio.testing.FakeGraph
import java.io.File

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** What the person used last, as the sheet reads it when it opens. */
internal suspend fun FakeGraph.useLast(goal: Goal, minutes: Int) {
    settings.update { it.copy(lastGoal = goal, lastMinutes = minutes) }
}

/** A session of [documentId] that was left unfinished. */
internal suspend fun FakeGraph.leaveUnfinishedSession(documentId: String, plan: ReadingPlan = ReadingPlan(prequestions = true)): SessionRecord =
    sessions.start(documentId, DocType.SCIENTIFIC_ARTICLE, Goal.UNDERSTAND, 15, plan, "understand-prequestions")

/**
 * A long textbook: [chapters] chapters (level 1) of [sections] sections (level 2) with [wordsPerSection] words each, plus a few
 * words under each chapter heading. Returns the content and a document that describes it.
 */
internal fun textbook(chapters: Int = 10, sections: Int = 3, wordsPerSection: Int = 1_500, id: String = "doc-manuel"): Pair<io.github.benidrissa.lectio.model.DocumentInfo, io.github.benidrissa.lectio.model.DocumentContent> {
    val blocks = ArrayList<io.github.benidrissa.lectio.model.Block>()
    val list = ArrayList<io.github.benidrissa.lectio.model.Section>()
    fun add(title: String, level: Int, words: Int) {
        val first = blocks.size
        val index = list.size
        blocks += io.github.benidrissa.lectio.model.Block(first, io.github.benidrissa.lectio.model.BlockKind.HEADING, title, level = level, section = index)
        blocks += io.github.benidrissa.lectio.model.Block(first + 1, io.github.benidrissa.lectio.model.BlockKind.PARAGRAPH, "mot ".repeat(words).trim(), section = index)
        list += io.github.benidrissa.lectio.model.Section(index, title, level, io.github.benidrissa.lectio.model.SectionRole.BODY, first, first + 1, words)
    }
    for (c in 1..chapters) {
        add("Chapitre $c", 1, 50)
        for (s in 1..sections) add("Section $c.$s", 2, wordsPerSection)
    }
    val content = io.github.benidrissa.lectio.model.DocumentContent(blocks, list)
    val words = list.sumOf { it.wordCount }
    val info =
        io.github.benidrissa.lectio.testing.Samples.article().copy(
            id = id,
            title = "Introduction à la physiologie",
            docType = DocType.TEXTBOOK,
            detectedType = DocType.TEXTBOOK,
            stats = io.github.benidrissa.lectio.model.DocStats(wordCount = words, sectionCount = list.size, headingCount = list.size),
            lastBlock = 0,
        )
    return info to content
}

internal fun FakeGraph.withTextbook(chapters: Int = 10, sections: Int = 3, wordsPerSection: Int = 1_500, lastBlock: Int = 0): io.github.benidrissa.lectio.model.DocumentInfo {
    val (info, content) = textbook(chapters, sections, wordsPerSection)
    val placed = info.copy(lastBlock = lastBlock)
    documents.all.value = documents.all.value + placed
    documents.contents[placed.id] = content
    return placed
}
