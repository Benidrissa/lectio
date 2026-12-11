package io.github.benidrissa.lectio.app

import io.github.benidrissa.lectio.model.CoverService
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.SettingsRepository
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * The importer, followed by the search for the cover of what it has just brought in, where the person turned on « chercher les
 * couvertures à l'import ». The import itself does not wait: the document is in the library at once with the cover the import
 * made, and the one of the catalogue takes its place a moment later if there is one. The setting is read at that moment, so that
 * turning it off stops the very next search. [covers] and [settings] are asked for only then: nothing is built for an import that
 * needs neither.
 */
internal class CoversAfterImport(
    private val importer: ImportService,
    private val covers: () -> CoverService,
    private val settings: () -> SettingsRepository,
    private val scope: CoroutineScope,
) : ImportService {
    override fun importUri(uri: String, source: SourceKind): Flow<ImportProgress> = importer.importUri(uri, source).onEach(::after)

    override fun importUrl(url: String): Flow<ImportProgress> = importer.importUrl(url).onEach(::after)

    override fun importText(title: String?, text: String): Flow<ImportProgress> = importer.importText(title, text).onEach(::after)

    private fun after(progress: ImportProgress) {
        if (progress !is ImportProgress.Done) return
        scope.launch {
            try {
                if (settings().current().coverLookup) covers().fetchByIsbn(progress.document.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A cover that could not be looked up is no failure of the import: the document keeps the cover it has.
            }
        }
    }
}
