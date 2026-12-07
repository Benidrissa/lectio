package io.github.benidrissa.lectio.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File

/** The graph of the app under test: the real one, over the real storage of the emulator. */
internal val realGraph: LectioGraph
    get() = (ApplicationProvider.getApplicationContext<Context>() as LectioApplication).graph

/** Runs an import to its end through [ImportService.importUri] and returns the last progress (Done or Failed). */
internal fun ImportService.importFile(file: File, timeoutMs: Long = 5 * 60_000L): ImportProgress =
    runBlocking {
        withTimeout(timeoutMs) {
            importUri(android.net.Uri.fromFile(file).toString(), SourceKind.FILE).first { it is ImportProgress.Done || it is ImportProgress.Failed }
        }
    }
