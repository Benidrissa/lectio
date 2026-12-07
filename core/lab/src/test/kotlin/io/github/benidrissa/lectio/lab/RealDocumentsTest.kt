package io.github.benidrissa.lectio.lab

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentPart
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.PlanFocus
import io.github.benidrissa.lectio.model.ReadingPlan
import io.github.benidrissa.lectio.model.suggestedPart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * Runs the real pipeline over real documents and writes one readable report per document to `build/real-documents/<name>.txt`,
 * plus `summary.tsv`. Runs only when `LECTIO_SAMPLES_DIR` (a folder, searched recursively for .epub .pdf .html .htm) or
 * `LECTIO_SAMPLES_FILES` (a `:`-separated list of files) is set. `LECTIO_DOC_TIMEOUT_SECONDS` (default 900) limits each document.
 * `LECTIO_SUMMARY_NAME` (default `summary.tsv`) names the summary file.
 *
 * The documents are the owner's own and stay where they are: they are only read. Only reports under `build/` are written.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RealDocumentsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun realDocuments() {
        val directory = System.getenv("LECTIO_SAMPLES_DIR")?.trim()?.takeIf { it.isNotEmpty() }
        val list = System.getenv("LECTIO_SAMPLES_FILES")?.trim()?.takeIf { it.isNotEmpty() }
        assumeTrue("set LECTIO_SAMPLES_DIR or LECTIO_SAMPLES_FILES to run the real documents", directory != null || list != null)

        val extensions = setOf("epub", "pdf", "html", "htm")
        val files = LinkedHashSet<File>()
        if (directory != null) {
            File(directory).walkTopDown().filter { it.isFile && it.extension.lowercase() in extensions }.sortedBy { it.path }.forEach { files.add(it) }
        }
        list?.split(':')?.map { it.trim() }?.filter { it.isNotEmpty() }?.forEach { files.add(File(it)) }
        val timeoutSeconds = System.getenv("LECTIO_DOC_TIMEOUT_SECONDS")?.toLongOrNull() ?: 900L
        val summaryName = System.getenv("LECTIO_SUMMARY_NAME")?.takeIf { it.isNotBlank() } ?: "summary.tsv"

        val outDir = File(System.getProperty("user.dir"), "build/real-documents").apply { mkdirs() }
        val summary = StringBuilder("file\tsize_mb\tpages\tseconds\tformat\tlanguage\ttype\twords\tsections\twarnings\tstatus\tblocks\tpeak_heap_mb\tpart_words\tquestions\tpassage_problems\n")
        val work = Files.createTempDirectory("lectio-lab").toFile()
        try {
            val pipeline = LabPipeline(context, File(work, "data").apply { mkdirs() })
            for (file in files) {
                val row = runOne(file, pipeline, outDir, timeoutSeconds)
                summary.append(row).append('\n')
                // Written after every document, so that a long run that dies still leaves its table.
                File(outDir, summaryName).writeText(summary.toString())
                println("LAB $row")
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private val privateFiles: List<String> =
        (System.getenv("LECTIO_PRIVATE_FILES") ?: "").split(':').map { it.trim() }.filter { it.isNotEmpty() }

    private fun runOne(file: File, pipeline: LabPipeline, outDir: File, timeoutSeconds: Long): String {
        val sizeMb = String.format("%.1f", file.length() / 1048576.0)
        val name = file.name
        // Files named in LECTIO_PRIVATE_FILES (separated by ':') are personal documents, not courses: only their size is recorded,
        // they are never opened.
        if (privateFiles.any { it.equals(name, ignoreCase = true) }) {
            return listOf(name, sizeMb, "", "", "", "", "", "", "", "", "personal document: not opened", "", "", "", "", "").joinToString("\t")
        }
        if (!file.isFile) return listOf(name, sizeMb, "", "", "", "", "", "", "", "", "FILE NOT FOUND", "", "", "", "", "").joinToString("\t")

        val peak = PeakHeap().also { it.start() }
        val started = System.nanoTime()
        try {
            val outcome = runBlocking { withTimeout(timeoutSeconds * 1000) { pipeline.import(file) } }
            val seconds = (System.nanoTime() - started) / 1e9
            val info = outcome.info
            if (info == null) {
                val error = outcome.error
                // A scan cannot be read here (Tesseract is native code): it is a recognised scan, not a failure of another kind.
                val status = if (error == ImportError.OCR_FAILED) "SCAN (OCR unavailable on this JVM): $error ${outcome.detail.orEmpty()}" else "FAILED: $error ${outcome.detail.orEmpty()}"
                File(outDir, reportName(file)).writeText("Document: $name\nSize: $sizeMb MB\nSeconds: ${String.format("%.1f", seconds)}\nResult: $status\nProgress events: ${outcome.stages}\n")
                return listOf(name, sizeMb, "", String.format("%.1f", seconds), "", "", "", "", "", "", status.replace('\t', ' ').replace('\n', ' '), "", peak.stopMb(), "", "", "").joinToString("\t")
            }
            val peakMb = peak.stopMb()
            val content = runBlocking { pipeline.data.documents.content(info.id) }
            val words = info.stats.wordCount
            val coach = pipeline.coach

            val whole =
                if (words <= WHOLE_QUESTIONS_MAX_WORDS) runBlocking { pipeline.questionsFor(info.id, ReadingPlan(), 12) } else null
            val reason = "the document has $words words (more than $WHOLE_QUESTIONS_MAX_WORDS): the questions are written per part, below"

            val report =
                buildReport(
                    fileName = name,
                    sizeBytes = file.length(),
                    seconds = seconds,
                    peakHeapMb = peakMb.toLong(),
                    stages = outcome.stages,
                    info = info,
                    content = content,
                    coach = coach,
                    questionsWhole = whole,
                    skippedWholeQuestionsReason = reason,
                    partQuestions = { part: DocumentPart ->
                        val suggestion = coach.suggest(info, part, Goal.RETAIN, 30, emptyList(), 230)
                        val plan = ReadingPlan(firstBlock = part.firstBlock, lastBlock = part.lastBlock, focus = PlanFocus.WHOLE_DOCUMENT)
                        val (progress, questions) = runBlocking { pipeline.questionsFor(info.id, plan, 8) }
                        Triple(suggestion, progress, questions)
                    },
                )
            File(outDir, reportName(file)).writeText(report.text)
            // Every block, one line each, for looking at a place the report does not show (set LECTIO_DUMP_BLOCKS=0 to skip).
            if (System.getenv("LECTIO_DUMP_BLOCKS") != "0") {
                File(outDir, reportName(file).removeSuffix(".txt") + ".blocks.txt").bufferedWriter().use { w ->
                    for (b in content.blocks.take(60_000)) {
                        w.write(String.format("#%d p%s %s L%d s%d %s", b.index, b.page?.toString() ?: "-", b.kind.name, b.level, b.section, b.text.replace('\n', '⏎').take(220)))
                        w.newLine()
                    }
                }
            }
            val status = if (report.problems > 0) "OK (${report.problems} passage problems)" else "OK"
            runBlocking { pipeline.data.documents.delete(info.id) }
            val format = if (info.format == DocFormat.PDF_SCANNED) "PDF_SCANNED" else info.format.name
            return listOf(
                name, sizeMb, info.pageCount?.toString().orEmpty(), String.format("%.1f", seconds), format, info.language, info.detectedType.name,
                words.toString(), content.sections.size.toString(), info.warnings.joinToString(",") { it.name }, status, content.blocks.size.toString(), peakMb,
                report.partWords?.toString().orEmpty(), report.questionCount.toString(), report.problems.toString(),
            ).joinToString("\t")
        } catch (e: Throwable) {
            val seconds = (System.nanoTime() - started) / 1e9
            val timedOut = e is kotlinx.coroutines.TimeoutCancellationException
            val status = if (timedOut) "TIMEOUT after ${timeoutSeconds}s" else "CRASH: ${e.javaClass.simpleName}: ${e.message?.take(200)}".replace('\t', ' ').replace('\n', ' ')
            File(outDir, reportName(file)).writeText("Document: $name\nSize: $sizeMb MB\nSeconds: ${String.format("%.1f", seconds)}\nResult: $status\n${e.stackTraceToString().take(4000)}\n")
            return listOf(name, sizeMb, "", String.format("%.1f", seconds), "", "", "", "", "", "", status, "", peak.stopMb(), "", "", "").joinToString("\t")
        } finally {
            peak.stopMb()
        }
    }

    private fun reportName(file: File): String = file.name.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(100) + ".txt"

    private companion object {
        /** The rules engine over a whole 700 000-word book is not what a session does: such books get questions per part. */
        const val WHOLE_QUESTIONS_MAX_WORDS = 40_000
    }
}

/** Samples the used heap while a document is imported. The figure includes garbage not yet collected: an upper bound. */
internal class PeakHeap {
    @Volatile private var running = false
    @Volatile private var peak = 0L
    private var thread: Thread? = null

    fun start() {
        running = true
        peak = 0L
        thread =
            Thread {
                val runtime = Runtime.getRuntime()
                while (running) {
                    peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory())
                    try {
                        Thread.sleep(100)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
            }.also {
                it.isDaemon = true
                it.start()
            }
    }

    fun stopMb(): String {
        running = false
        thread?.interrupt()
        thread = null
        return (peak / 1048576).toString()
    }
}
