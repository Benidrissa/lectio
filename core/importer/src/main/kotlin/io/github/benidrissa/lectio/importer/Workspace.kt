package io.github.benidrissa.lectio.importer

import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportStage
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * The private temporary directory of one import, under `cacheDir/import/`. It is removed whatever happens: done, failed or cancelled.
 * Directories left by a process that was killed in the middle of an import are swept when the next import starts.
 */
internal class Workspace private constructor(val root: File) {
    /** Pictures named by the blocks, and the cover. Handed to the library, which moves it. */
    val images = File(root, "images")

    /** PdfBox's scratch files, so that a big PDF does not live on the heap. */
    val scratch = File(root, "scratch")

    /** Where the bytes of the document land first. */
    val source = File(root, "source.bin")

    private var counter = 0

    @Synchronized
    fun temp(prefix: String): File = File(root, "$prefix-${counter++}.tmp")

    fun delete() {
        active.remove(root.name)
        root.deleteRecursively()
    }

    companion object {
        /**
         * A directory that no import of this process owns belongs to a process that was killed in the middle of an import (the person
         * swiped the app away during a long book): it can hold hundreds of megabytes, so it goes as soon as it is clearly not in use.
         */
        private const val STALE_AFTER_MS = 30L * 60 * 1000

        private val active: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        fun create(cacheDir: File): Workspace {
            val base = File(cacheDir, "import")
            if (!base.isDirectory && !base.mkdirs() && !base.isDirectory) throw ImportFailure(ImportError.STORAGE_FULL)
            val limit = System.currentTimeMillis() - STALE_AFTER_MS
            base.listFiles()?.forEach { old -> if (old.name !in active && old.lastModified() < limit) old.deleteRecursively() }
            val dir = File(base, UUID.randomUUID().toString())
            if (!dir.mkdirs() && !dir.isDirectory) throw ImportFailure(ImportError.STORAGE_FULL)
            active.add(dir.name)
            return Workspace(dir)
        }
    }
}

/**
 * Turns the work of the pipeline into `Working` events. Only a change of stage or a step of one percent is passed on, so that the
 * collector is not flooded when a PDF has a thousand pages.
 */
internal class Progress(private val sink: (ImportProgress.Working) -> Unit) {
    private var stage: ImportStage? = null
    private var last: Float? = null

    @Synchronized
    fun report(stage: ImportStage, fraction: Float? = null) {
        val value = fraction?.takeIf { !it.isNaN() }?.coerceIn(0f, 1f)
        val stageChanged = stage != this.stage
        val previous = last
        val stepped = value != null && (previous == null || abs(value - previous) >= 0.01f)
        if (!stageChanged && !stepped) return
        this.stage = stage
        last = value
        sink(ImportProgress.Working(stage, value))
    }
}
