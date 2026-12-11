package io.github.benidrissa.lectio.importer

import java.io.File

/**
 * Every limit and every address the importer uses. The defaults are the real ones; tests point the addresses at a local server and
 * shrink the limits.
 */
internal data class ImporterConfig(
    /** Largest file taken in, from the phone or from the network. What really limits an import is the free space. */
    val maxFileBytes: Long = 2L * 1024 * 1024 * 1024,
    /** Largest text or web page read into memory. */
    val maxTextBytes: Long = 20L * 1024 * 1024,
    val maxPdfPages: Int = 3000,
    val maxOcrPages: Int = 300,
    /** A page with pictures and fewer characters than this is a scan. */
    val ocrMinCharsPerPage: Int = 20,
    /** Below this mean confidence (0..100) the OCR result comes with a quality warning. */
    val ocrLowConfidence: Float = 70f,
    val maxImages: Int = 40,
    val maxImageBytes: Long = 5L * 1024 * 1024,
    /** Free space that must remain besides the file itself (or a tenth of the file, when that is more). */
    val minFreeBytes: Long = 64L * 1024 * 1024,
    /** A landing page counts as the full article from this many words of running text. */
    val fullTextMinWords: Int = 800,
    /** Requests typed as http:// go out as https://. Switched off in tests only. */
    val upgradeHttp: Boolean = true,
    val doiBase: String = "https://doi.org/",
    val arxivBase: String = "https://arxiv.org/",
    val openAlexBase: String = "https://api.openalex.org/",
    val semanticScholarBase: String = "https://api.semanticscholar.org/graph/v1/",
    val europePmcBase: String = "https://www.ebi.ac.uk/europepmc/webservices/rest/",
    val crossrefBase: String = "https://api.crossref.org/",
    /** Open Library, the catalogue asked for covers: its search, and the host that serves the pictures. */
    val openLibraryBase: String = "https://openlibrary.org/",
    val openLibraryCoversBase: String = "https://covers.openlibrary.org/",
    val freeSpace: (File) -> Long = { it.usableSpace },
)
