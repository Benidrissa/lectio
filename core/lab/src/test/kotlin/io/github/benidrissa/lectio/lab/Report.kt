package io.github.benidrissa.lectio.lab

import io.github.benidrissa.lectio.model.isClipFormula
import io.github.benidrissa.lectio.model.SpanKind
import io.github.benidrissa.lectio.coach.LectioCoach
import io.github.benidrissa.lectio.model.Block
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.GenerationProgress
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.Question
import io.github.benidrissa.lectio.model.SkimLevel
import io.github.benidrissa.lectio.model.Suggestion
import io.github.benidrissa.lectio.model.suggestedPart

/** Words above which a document is "long": a part is proposed instead of the whole. */
internal const val PART_WORDS = 9000

/** The figures of one document that go into summary.tsv, and the text of its report. */
internal class DocumentReport(val text: String, val partWords: Int?, val questionCount: Int, val problems: Int)

private fun one(text: String, max: Int = 160): String {
    val flat = text.replace('\n', '⏎').replace('\t', '→')
    return if (flat.length <= max) flat else flat.take(max) + "…"
}

private fun StringBuilder.heading(title: String) {
    append('\n').append("== ").append(title).append(" ==").append('\n')
}

private fun StringBuilder.block(b: Block) {
    append(String.format("#%-6d p%-5s %-9s L%d s%-4d %s", b.index, b.page?.toString() ?: "-", b.kind.name, b.level, b.section, one(b.text))).append('\n')
}

private fun StringBuilder.suggestion(label: String, s: Suggestion) {
    append("- ").append(label).append(" -> ").append(s.title).append("  [rule ").append(s.ruleId).append(", ").append(s.estimatedMinutes).append(" min")
    if (s.planTheRest) append(", planTheRest")
    if (s.personalized) append(", personalised")
    append("]\n")
    append("    plan: ").append(s.plan).append('\n')
    append("    ").append(s.explanation).append('\n')
    s.notes.forEach { append("    note: ").append(it).append('\n') }
}

private fun StringBuilder.questionList(content: DocumentContent, progress: GenerationProgress?, questions: List<Question>): Int {
    append("generation: ").append(progress).append('\n')
    var problems = 0
    for (q in questions) {
        val problem = passageProblem(content, q)
        if (problem != null) problems++
        val sectionTitle = content.sections.getOrNull(q.section)?.title.orEmpty()
        append("- [").append(q.kind.name).append(" / ").append(q.origin.name).append("] section ").append(q.section).append(" « ").append(one(sectionTitle, 60)).append(" »\n")
        append("    Q: ").append(one(q.text, 400)).append('\n')
        append("    A: ").append(one(q.answer, 300)).append('\n')
        append("    quote (block ").append(q.passage.block).append(", ").append(q.passage.start).append("..").append(q.passage.end).append("): ").append(one(q.quote, 300)).append('\n')
        if (problem != null) append("    !! PASSAGE PROBLEM: ").append(problem).append('\n')
    }
    if (questions.isEmpty()) append("(no question)\n")
    return problems
}

/** Everything the lab says about one imported document. [timings] are milliseconds by step, [questionsWhole] is null when skipped. */
internal fun buildReport(
    fileName: String,
    sizeBytes: Long,
    seconds: Double,
    peakHeapMb: Long,
    stages: Map<String, Int>,
    info: DocumentInfo,
    content: DocumentContent,
    coach: LectioCoach,
    questionsWhole: Pair<GenerationProgress?, List<Question>>?,
    skippedWholeQuestionsReason: String?,
    partQuestions: (DocumentPart) -> Triple<Suggestion, GenerationProgress?, List<Question>>,
): DocumentReport {
    val out = StringBuilder()
    val timings = LinkedHashMap<String, Long>()
    var problems = 0

    out.append("Document: ").append(fileName).append('\n')
    out.append("Size: ").append(String.format("%.1f MB", sizeBytes / 1048576.0)).append('\n')
    out.append("Title: ").append(info.title).append('\n')
    out.append("Author: ").append(info.author).append('\n')
    out.append("Language: ").append(info.language).append('\n')
    out.append("Format: ").append(info.format).append("   pages: ").append(info.pageCount).append('\n')
    out.append("Detected type: ").append(info.detectedType).append("   (in use: ").append(info.docType).append(")\n")
    out.append("Import: ").append(String.format("%.1f s", seconds)).append("   peak heap sampled: ").append(peakHeapMb).append(" MB   progress events: ").append(stages).append('\n')
    out.append("Content: ").append(content.blocks.size).append(" blocks, ").append(content.sections.size).append(" sections, ").append(info.stats.wordCount).append(" words\n")
    out.append("Stats: ").append(info.stats).append('\n')
    out.append("Warnings: ").append(info.warnings).append('\n')
    out.append("Cover: ").append(info.coverPath != null).append("   original kept: ").append(info.originalPath != null).append('\n')

    val kinds = content.blocks.groupingBy { it.kind }.eachCount()
    out.append("Block kinds: ").append(kinds).append('\n')
    // Formulas that the file draws as shapes, shown as pieces of its pages: inside the text, and on lines of their own.
    val clipSpans = content.blocks.sumOf { b -> b.spans.count { it.kind == SpanKind.CLIP } }
    val clipFormulas = content.blocks.count { it.isClipFormula }
    out.append("Page clips: ").append(clipSpans - clipFormulas).append(" in the text, ").append(clipFormulas).append(" on a line of their own, in ")
        .append(content.blocks.count { b -> b.spans.any { it.kind == SpanKind.CLIP } }).append(" blocks\n")

    out.heading("Sections (index, level, role, words, title)")
    val cap = 700
    content.sections.take(cap).forEach { s ->
        out.append(String.format("%-5d L%d %-15s %7d  %s", s.index, s.level, s.role.name, s.wordCount, one(s.title, 110))).append('\n')
    }
    if (content.sections.size > cap) out.append("… ").append(content.sections.size - cap).append(" more sections\n")
    val roles = content.sections.groupingBy { it.role }.eachCount()
    out.append("Roles: ").append(roles).append('\n')

    out.heading("First 60 blocks")
    content.blocks.take(60).forEach { out.block(it) }
    if (content.blocks.size > 200) {
        val mid = content.blocks.size / 2
        out.heading("40 blocks from the middle (from block $mid)")
        content.blocks.drop(mid).take(40).forEach { out.block(it) }
        val quarter = content.blocks.size * 3 / 4
        out.heading("25 blocks at three quarters (from block $quarter)")
        content.blocks.drop(quarter).take(25).forEach { out.block(it) }
    }

    out.heading("Suggestions (whole document)")
    for ((goal, minutes) in listOf(Goal.TRIAGE to 5, Goal.UNDERSTAND to 15, Goal.RETAIN to 60)) {
        val s = timed(timings, "suggest") { coach.suggest(info, goal, minutes, emptyList(), 230) }
        out.suggestion("$goal, $minutes min", s)
    }

    out.heading("Skeleton")
    val skeleton = timed(timings, "skeleton") { coach.skeleton(content) }
    val levels = skeleton.levels.groupingBy { it }.eachCount()
    out.append("levels: ").append(SkimLevel.values().joinToString { "${it.name}=${levels[it] ?: 0}" }).append("  (of ").append(skeleton.levels.size).append(" blocks)\n")

    out.heading("Speech (first 40 items)")
    val speech = timed(timings, "speech") { coach.speech(content, info.language, false, emptyList(), 0) }
    out.append("items in total: ").append(speech.size).append('\n')
    speech.take(40).forEach { out.append("[").append(it.block).append('.').append(it.sentence).append(' ').append(it.kind.name).append("] ").append(one(it.text, 220)).append('\n') }
    val skim = timed(timings, "speech-skim") { coach.speech(content, info.language, true, emptyList(), 0) }
    out.append("skim-only items in total: ").append(skim.size).append('\n')

    out.heading("Questions (rules engine, no model) for the whole document")
    if (questionsWhole != null) {
        problems += out.questionList(content, questionsWhole.first, questionsWhole.second)
    } else {
        out.append("skipped: ").append(skippedWholeQuestionsReason).append('\n')
    }

    var partWords: Int? = null
    val whole = DocumentContentsView(content)
    val startPart = timed(timings, "suggestedPart") { content.suggestedPart(0, PART_WORDS) }
    val midBlock = content.blocks.size / 2
    val midPart = content.suggestedPart(midBlock, PART_WORDS)
    out.heading("Part proposed (suggestedPart, max $PART_WORDS words)")
    if (startPart == null && midPart == null) {
        out.append("none: the document is short enough or has no headings to divide it (words ${info.stats.wordCount}, sections ${content.sections.size})\n")
    }
    for ((label, part) in listOf("at block 0" to startPart, "at block $midBlock" to midPart)) {
        if (part == null) continue
        if (label.startsWith("at block 0")) partWords = part.wordCount
        out.append("\n-- ").append(label).append(": section ").append(part.section).append(" L").append(part.level).append(" « ").append(one(part.title, 100)).append(" », blocks ")
            .append(part.firstBlock).append("..").append(part.lastBlock).append(", ").append(part.wordCount).append(" words\n")
        whole.sectionsOf(part).forEach { out.append("     contains: L").append(it.level).append(' ').append(it.role.name).append(' ').append(it.wordCount).append("w  ").append(one(it.title, 80)).append('\n') }
        out.append("   first blocks of the part:\n")
        content.blocks.subList(part.firstBlock, minOf(part.lastBlock + 1, part.firstBlock + 12)).forEach { out.append("   "); out.block(it) }
        val (suggestion, progress, questions) = partQuestions(part)
        out.suggestion("part, RETAIN 30 min", suggestion)
        out.append("   questions for the part (8):\n")
        problems += out.questionList(content, progress, questions)
    }

    out.append("\nTimings (ms): ").append(timings).append('\n')
    out.append("Passage problems in questions: ").append(problems).append('\n')
    return DocumentReport(out.toString(), partWords, (questionsWhole?.second?.size ?: 0), problems)
}

/** Small helper so that the report can list the sections inside a part. */
private class DocumentContentsView(private val content: DocumentContent) {
    fun sectionsOf(part: DocumentPart) = content.sections.filter { it.firstBlock >= part.firstBlock && it.lastBlock <= part.lastBlock }.take(40)
}

private inline fun <T> timed(into: MutableMap<String, Long>, name: String, block: () -> T): T {
    val start = System.nanoTime()
    try {
        return block()
    } finally {
        into.merge(name, (System.nanoTime() - start) / 1_000_000, Long::plus)
    }
}

