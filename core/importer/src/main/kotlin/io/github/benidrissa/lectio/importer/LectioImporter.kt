package io.github.benidrissa.lectio.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.benidrissa.lectio.model.DocumentAnalyzer
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.model.DocumentParsers
import io.github.benidrissa.lectio.model.DocumentRepository
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportProgress
import io.github.benidrissa.lectio.model.ImportService
import io.github.benidrissa.lectio.model.ImportStage
import io.github.benidrissa.lectio.model.SourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Brings documents into the library from the phone's files (including Google Drive through the system picker), from a web link or a
 * DOI, and from text shared by another app. Each flow does the whole import when it is collected, on the IO dispatcher, reports its
 * progress, ends with exactly one [ImportProgress.Done] or [ImportProgress.Failed], and removes every temporary file whatever happens,
 * including when the collector gives up half way.
 */
class LectioImporter internal constructor(
    private val context: Context,
    parsers: DocumentParsers,
    analyzer: DocumentAnalyzer,
    documents: DocumentRepository,
    http: OkHttpClient,
    private val config: ImporterConfig,
    ocrFactory: OcrEngineFactory,
    rasterFactory: PdfRasterizerFactory,
) : ImportService {
    constructor(
        context: Context,
        parsers: DocumentParsers,
        analyzer: DocumentAnalyzer,
        documents: DocumentRepository,
        http: OkHttpClient = defaultHttpClient(),
    ) : this(
        context.applicationContext,
        parsers,
        analyzer,
        documents,
        http,
        ImporterConfig(),
        TesseractOcrFactory(context.applicationContext),
        AndroidPdfRasterizerFactory(),
    )

    private val messages = Messages(context)
    private val guard = SpaceGuard(config)
    private val fetcher = HttpFetcher(http, lectioUserAgent(context), config, guard, messages)
    private val resolver = DoiResolver(fetcher, parsers, config, messages)
    private val pipeline =
        ImportPipeline(
            parsers,
            analyzer,
            documents,
            config,
            messages,
            PdfTextExtractor(context, messages),
            WebImages(fetcher, config),
            rasterFactory,
            ocrFactory,
        )

    override fun importUri(uri: String, source: SourceKind): Flow<ImportProgress> = job { workspace, progress -> fromUri(workspace, progress, uri, source) }

    override fun importUrl(url: String): Flow<ImportProgress> = job { workspace, progress -> fromLink(workspace, progress, url) }

    override fun importText(title: String?, text: String): Flow<ImportProgress> =
        job { workspace, progress -> fromSharedText(workspace, progress, title, text) }

    /**
     * The shell of every import: a private workspace, a progress sink that never blocks, one terminal event, and a `finally` that removes
     * the workspace whether the import ended, failed or was cancelled.
     */
    private fun job(block: suspend (Workspace, Progress) -> DocumentInfo): Flow<ImportProgress> =
        channelFlow<ImportProgress> {
            var workspace: Workspace? = null
            try {
                val created = Workspace.create(context.cacheDir)
                workspace = created
                val info = block(created, Progress { trySend(it) })
                send(ImportProgress.Done(info))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A call or a read stopped by the cancellation shows up as an IOException: it is not a failure to report.
                currentCoroutineContext().ensureActive()
                send(e.toFailed(messages))
            } finally {
                workspace?.delete()
            }
        }.flowOn(Dispatchers.IO)

    // --- Files and share intents ---------------------------------------------------------------------------------------------------

    private class UriMeta(val name: String?, val size: Long, val mime: String?)

    private suspend fun fromUri(workspace: Workspace, progress: Progress, raw: String, source: SourceKind): DocumentInfo {
        val text = raw.trim()
        if (text.isEmpty()) throw ImportFailure(ImportError.NOT_FOUND)
        val uri = if (text.startsWith("/")) Uri.fromFile(File(text)) else Uri.parse(text)
        when (uri.scheme?.lowercase()) {
            "http", "https" -> return fromLink(workspace, progress, text)
            "content", "file" -> Unit
            else -> throw ImportFailure(ImportError.UNSUPPORTED_FORMAT, messages.unsupportedLink())
        }
        if (uri.scheme.equals("file", ignoreCase = true)) refusePrivateFile(uri)

        val meta = readMeta(uri)
        if (meta.size > config.maxFileBytes) throw ImportFailure(ImportError.TOO_LARGE)
        // The design's "simple option" for Google Drive: the system picker, no account inside Lectio. Only the record differs.
        val kind = if (source == SourceKind.FILE && DriveAuthority.matches(uri.host ?: uri.authority)) SourceKind.DRIVE else source

        progress.report(ImportStage.READING, if (meta.size > 0) 0f else null)
        guard.require(workspace.root, meta.size)
        copyFromUri(uri, workspace.source, meta.size, progress, remote = kind == SourceKind.DRIVE)

        val label = meta.name ?: uri.lastPathSegment
        return pipeline.importFile(workspace, workspace.source, Origin(source = kind, sourceLabel = label, fileName = label, mimeType = meta.mime), progress)
    }

    private fun readMeta(uri: Uri): UriMeta {
        var name: String? = null
        var size = -1L
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = File(uri.path.orEmpty())
            if (!file.isFile) throw ImportFailure(ImportError.NOT_FOUND)
            name = file.name
            size = file.length()
        } else {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameColumn >= 0 && !cursor.isNull(nameColumn)) name = cursor.getString(nameColumn)
                        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn)
                    }
                }
            } catch (e: SecurityException) {
                // The permission to read this address was never given, or has been taken back.
                throw ImportFailure(ImportError.NOT_FOUND, cause = e)
            } catch (e: RuntimeException) {
                // A provider that cannot tell its file's name or size is still a provider: the stream decides.
            }
        }
        val mime =
            try {
                context.contentResolver.getType(uri)
            } catch (e: RuntimeException) {
                null
            }
        return UriMeta(name?.trim()?.takeIf { it.isNotEmpty() }, size, mime)
    }

    private suspend fun copyFromUri(uri: Uri, dest: File, size: Long, progress: Progress, remote: Boolean) {
        val job = currentCoroutineContext()[Job]
        val opened =
            try {
                context.contentResolver.openInputStream(uri)
            } catch (e: FileNotFoundException) {
                throw ImportFailure(ImportError.NOT_FOUND, cause = e)
            } catch (e: SecurityException) {
                throw ImportFailure(ImportError.NOT_FOUND, cause = e)
            } catch (e: IOException) {
                // A document that cannot even be opened is a document that is not there (or no longer ours to read).
                if (isNoSpace(e)) throw ImportFailure(ImportError.STORAGE_FULL, cause = e)
                throw ImportFailure(ImportError.NOT_FOUND, cause = e)
            } catch (e: RuntimeException) {
                throw ImportFailure(ImportError.NOT_FOUND, cause = e)
            }
        val input = opened ?: throw ImportFailure(ImportError.NOT_FOUND)
        try {
            input.use {
                copyLimited(it, dest, size, config.maxFileBytes, guard, messages, checkActive = { job?.ensureActive() }) { fraction ->
                    progress.report(ImportStage.READING, fraction)
                }
            }
        } catch (e: FileNotFoundException) {
            throw ImportFailure(ImportError.NOT_FOUND, cause = e)
        } catch (e: SecurityException) {
            // The permission was taken back while the file was being read.
            throw ImportFailure(ImportError.NOT_FOUND, cause = e)
        } catch (e: IOException) {
            // Reading failed half way: a cloud file whose download broke, or a file that vanished.
            when {
                isNoSpace(e) -> throw ImportFailure(ImportError.STORAGE_FULL, cause = e)
                remote -> throw ImportFailure(ImportError.NETWORK, cause = e)
                else -> throw ImportFailure(ImportError.UNKNOWN, messages.unreadable(), e)
            }
        }
    }

    /** `file://` addresses must not be a way to read Lectio's own private data (the library, the settings) through another app's intent. */
    private fun refusePrivateFile(uri: Uri) {
        val path = uri.path ?: throw ImportFailure(ImportError.NOT_FOUND)
        val canonical =
            try {
                File(path).canonicalPath
            } catch (e: IOException) {
                throw ImportFailure(ImportError.NOT_FOUND, cause = e)
            }
        val roots = listOfNotNull(context.dataDir, File(context.applicationInfo.dataDir)).mapNotNull { runCatching { it.canonicalPath }.getOrNull() }
        if (roots.any { canonical == it || canonical.startsWith(it + File.separator) }) {
            throw ImportFailure(ImportError.NOT_FOUND, messages.privateFile())
        }
    }

    // --- Links and DOIs ----------------------------------------------------------------------------------------------------------------

    private suspend fun fromLink(workspace: Workspace, progress: Progress, raw: String): DocumentInfo =
        when (val link = LinkParser.parse(raw, config.upgradeHttp, messages)) {
            is LinkInput.Doi -> fromDoi(workspace, progress, link.doi)
            is LinkInput.Web -> fromWeb(workspace, progress, link.url)
        }

    private suspend fun fromWeb(workspace: Workspace, progress: Progress, url: String): DocumentInfo {
        progress.report(ImportStage.DOWNLOADING, null)
        val fetched = fetcher.download(url, workspace.source) { progress.report(ImportStage.DOWNLOADING, it) }
        // The last part of an address is a poor title when it says nothing ("index.html"): then the site's name will do.
        val host = url.toHttpUrlOrNull()?.host?.removePrefix("www.")
        val name = fetched.fileName?.takeIf { Titles.fromFileName(it)?.lowercase() !in uselessNames }
        val origin =
            Origin(
                source = SourceKind.URL,
                htmlSource = SourceKind.WEB_PAGE,
                sourceLabel = url,
                fileName = name,
                mimeType = fetched.contentType,
                baseUrl = fetched.finalUrl,
                titleFallback = host,
            )
        return pipeline.importFile(workspace, workspace.source, origin, progress)
    }

    private suspend fun fromDoi(workspace: Workspace, progress: Progress, doi: String): DocumentInfo {
        progress.report(ImportStage.DOWNLOADING, null)
        val outcome = resolver.resolve(doi, workspace, progress)
        val origin =
            Origin(
                source = SourceKind.DOI,
                sourceLabel = doi,
                fileName = null,
                mimeType = null,
                titleOverride = outcome.meta.title,
                titleFallback = doi,
                authorHint = outcome.meta.authors,
            )
        return when (val found = outcome.resolved) {
            is Resolved.Binary ->
                pipeline.importFile(workspace, found.file, origin.copy(fileName = found.fileName, mimeType = found.contentType, baseUrl = found.finalUrl), progress)
            is Resolved.Article -> pipeline.importArticle(workspace, found.parsed, origin.copy(baseUrl = found.baseUrl), progress)
            is Resolved.AbstractOnly -> pipeline.importAbstract(workspace, found.text, origin, progress)
        }
    }

    // --- Shared text ---------------------------------------------------------------------------------------------------------------------

    private suspend fun fromSharedText(workspace: Workspace, progress: Progress, title: String?, text: String): DocumentInfo {
        // A browser shares a page as a bare address: that is a link to open, not a text to keep.
        LinkParser.singleLink(text)?.let { return fromLink(workspace, progress, it) }
        if (text.isBlank()) throw ImportFailure(ImportError.EMPTY_DOCUMENT)
        if (text.length.toLong() > config.maxTextBytes) throw ImportFailure(ImportError.TOO_LARGE, messages.textTooLarge())
        val given = title?.trim()?.takeIf { it.isNotEmpty() }
        val origin =
            Origin(
                source = SourceKind.SHARED,
                sourceLabel = null,
                fileName = null,
                mimeType = null,
                titleOverride = given,
                titleFallback = Titles.firstLine(text),
            )
        return pipeline.importSharedText(workspace, text, origin, progress)
    }

    companion object {
        private val uselessNames = setOf("index", "default", "home", "main", "article", "view", "download")

        /**
         * The client used when the app does not give one: redirects followed, timeouts, no cookies. The importer adds its own neutral
         * User-Agent to every request, so nothing here identifies the person.
         */
        @JvmStatic
        fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .cookieJar(CookieJar.NO_COOKIES)
                .build()
    }
}

/**
 * What every request of the importer and of the search for covers says of its sender: the name of the app and its version, and
 * nothing of the person or of the phone.
 */
internal fun lectioUserAgent(context: Context): String {
    val raw =
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            null
        }
    val version = raw?.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '+' }.orEmpty().ifEmpty { "1.0" }
    return "Lectio/$version (Android)"
}
