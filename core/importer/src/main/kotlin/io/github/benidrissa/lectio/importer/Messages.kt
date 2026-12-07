package io.github.benidrissa.lectio.importer

import android.content.Context

/** The few French sentences the importer produces itself: titles of last resort and the short details that go with a failure. */
internal class Messages(private val context: Context) {
    fun untitled(): String = context.getString(R.string.importer_untitled)

    fun abstractHeading(): String = context.getString(R.string.importer_abstract_heading)

    fun httpStatus(code: Int): String = context.getString(R.string.importer_detail_http, code)

    fun accessDenied(): String = context.getString(R.string.importer_detail_access_denied)

    fun invalidLink(): String = context.getString(R.string.importer_detail_invalid_link)

    fun unsupportedLink(): String = context.getString(R.string.importer_detail_unsupported_link)

    fun tlsFailed(): String = context.getString(R.string.importer_detail_tls)

    fun tooManyRedirects(): String = context.getString(R.string.importer_detail_redirects)

    fun ocrUnavailable(): String = context.getString(R.string.importer_detail_ocr_unavailable)

    fun ocrData(): String = context.getString(R.string.importer_detail_ocr_data)

    fun renderFailed(): String = context.getString(R.string.importer_detail_render)

    fun lowMemory(): String = context.getString(R.string.importer_detail_memory)

    fun technical(what: String): String = context.getString(R.string.importer_detail_technical, what)

    fun unreadable(): String = context.getString(R.string.importer_detail_unreadable)

    fun noPages(): String = context.getString(R.string.importer_detail_no_pages)

    fun pdfLocked(): String = context.getString(R.string.importer_detail_pdf_locked)

    fun textTooLarge(): String = context.getString(R.string.importer_detail_text_too_large)

    fun privateFile(): String = context.getString(R.string.importer_detail_private_file)
}
