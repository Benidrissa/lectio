package io.github.benidrissa.lectio.app

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.app.incoming.IncomingIntents
import io.github.benidrissa.lectio.feature.library.ImportRequest
import io.github.benidrissa.lectio.model.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class IncomingIntentsTest {
    private fun view(uri: String, type: String?) = Intent(Intent.ACTION_VIEW).apply { if (type == null) data = Uri.parse(uri) else setDataAndType(Uri.parse(uri), type) }

    private fun sendStream(uri: String, type: String) =
        Intent(Intent.ACTION_SEND).apply {
            this.type = type
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
        }

    private fun sendText(text: String, subject: String? = null) =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject)
        }

    @Test
    fun `opening a pdf from a file manager imports it from its uri`() {
        val request = IncomingIntents.importRequest(view("content://com.example.files/doc/42", "application/pdf"))
        assertEquals(ImportRequest.FromUri("content://com.example.files/doc/42", SourceKind.FILE), request)
    }

    @Test
    fun `opening an epub or a file with a vague type works too`() {
        assertEquals(
            ImportRequest.FromUri("file:///sdcard/Download/livre.epub", SourceKind.FILE),
            IncomingIntents.importRequest(view("file:///sdcard/Download/livre.epub", "application/epub+zip")),
        )
        assertEquals(
            ImportRequest.FromUri("content://downloads/7", SourceKind.FILE),
            IncomingIntents.importRequest(view("content://downloads/7", "application/octet-stream")),
        )
    }

    @Test
    fun `opening something that is not a document, or a web link, gives nothing`() {
        assertNull(IncomingIntents.importRequest(view("content://media/images/3", "image/png")))
        assertNull(IncomingIntents.importRequest(view("https://example.org/article", "text/html")))
        assertNull(IncomingIntents.importRequest(Intent(Intent.ACTION_MAIN)))
        assertNull(IncomingIntents.importRequest(null))
    }

    @Test
    fun `a file shared from another app is imported as shared`() {
        val request = IncomingIntents.importRequest(sendStream("content://mail/attachment/9", "application/pdf"))
        assertEquals(ImportRequest.FromUri("content://mail/attachment/9", SourceKind.SHARED), request)
        assertNull(IncomingIntents.importRequest(sendStream("content://gallery/1", "image/jpeg")))
    }

    @Test
    fun `a shared link becomes a url import, with or without a few words around it`() {
        assertEquals(
            ImportRequest.FromUrl("https://example.org/article?id=3"),
            IncomingIntents.importRequest(sendText("https://example.org/article?id=3", "Titre")),
        )
        assertEquals(
            ImportRequest.FromUrl("https://example.org/long-read"),
            IncomingIntents.importRequest(sendText("Un article à lire : https://example.org/long-read.")),
        )
    }

    @Test
    fun `a shared doi becomes a url import`() {
        assertEquals(ImportRequest.FromUrl("10.1037/a0016995"), IncomingIntents.importRequest(sendText("doi:10.1037/a0016995")))
        assertEquals(ImportRequest.FromUrl("10.3758/s13423-023-02353-8"), IncomingIntents.importRequest(sendText(" 10.3758/s13423-023-02353-8 ")))
        // A doi.org link is one link, not a link and a doi.
        assertEquals(ImportRequest.FromUrl("https://doi.org/10.1037/a0016995"), IncomingIntents.importRequest(sendText("https://doi.org/10.1037/a0016995")))
    }

    @Test
    fun `shared text without a link is imported as text, titled by the subject`() {
        val text = "La lecture active demande de se poser des questions avant de lire.\n\nPuis de se rappeler ce que l'on a retenu."
        assertEquals(ImportRequest.FromText("Notes de cours", text), IncomingIntents.importRequest(sendText(text, "Notes de cours")))
        assertEquals(ImportRequest.FromText(null, text), IncomingIntents.importRequest(sendText(text)))
    }

    @Test
    fun `a long text that happens to contain a link stays a text`() {
        val text = "Voici mon résumé du chapitre, avec mes remarques. ".repeat(6) + "Source : https://example.org/chapitre"
        assertEquals(ImportRequest.FromText(null, text.trim()), IncomingIntents.importRequest(sendText(text)))
    }

    @Test
    fun `empty shares give nothing`() {
        assertNull(IncomingIntents.importRequest(sendText("   ")))
        assertNull(IncomingIntents.importRequest(Intent(Intent.ACTION_SEND).apply { type = "text/plain" }))
    }

    @Test
    fun `the reminder asks for a tab`() {
        assertEquals("reviews", IncomingIntents.tab(Intent().putExtra(IncomingIntents.EXTRA_TAB, "reviews")))
        assertNull(IncomingIntents.tab(Intent()))
        assertNull(IncomingIntents.tab(null))
    }
}
