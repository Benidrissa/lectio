package io.github.benidrissa.lectio.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ImportError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LinkParserTest {
    private val messages = Messages(ApplicationProvider.getApplicationContext<Context>())

    private fun parse(text: String, upgrade: Boolean = true): LinkInput = LinkParser.parse(text, upgrade, messages)

    private fun failure(text: String): ImportFailure = assertThrows(ImportFailure::class.java) { parse(text) }

    @Test
    fun aBareDoiIsRecognised() {
        assertEquals(LinkInput.Doi("10.1371/journal.pone.0000308"), parse("10.1371/journal.pone.0000308"))
        assertEquals(LinkInput.Doi("10.1371/journal.pone.0000308"), parse("  10.1371/journal.pone.0000308\n"))
    }

    @Test
    fun theUsualDoiWritingsAllGiveTheSameDoi() {
        val expected = LinkInput.Doi("10.1000/xyz123")
        assertEquals(expected, parse("doi:10.1000/xyz123"))
        assertEquals(expected, parse("DOI: 10.1000/xyz123"))
        assertEquals(expected, parse("https://doi.org/10.1000/xyz123"))
        assertEquals(expected, parse("http://dx.doi.org/10.1000/xyz123"))
        assertEquals(expected, parse("doi.org/10.1000/xyz123"))
        assertEquals(expected, parse("https://www.doi.org/10.1000/xyz123"))
    }

    @Test
    fun aDoiKeepsItsParenthesesButLosesTheFullStopOfASentence() {
        assertEquals(LinkInput.Doi("10.1016/0022-2836(81)90087-5"), parse("10.1016/0022-2836(81)90087-5"))
        assertEquals(LinkInput.Doi("10.1016/0022-2836(81)90087-5"), parse("https://doi.org/10.1016/0022-2836(81)90087-5"))
        assertEquals(LinkInput.Doi("10.1000/xyz123"), parse("10.1000/xyz123."))
    }

    @Test
    fun aPercentEncodedDoiInALinkIsDecoded() {
        assertEquals(LinkInput.Doi("10.1002/abc.123"), parse("https://doi.org/10.1002%2Fabc.123"))
    }

    @Test
    fun aWebAddressGetsHttpsWhenTheSchemeIsMissing() {
        assertEquals(LinkInput.Web("https://example.org/paper.pdf"), parse("example.org/paper.pdf"))
        assertEquals(LinkInput.Web("https://example.org/a"), parse("  https://example.org/a  "))
        assertEquals(LinkInput.Web("https://example.org/x"), parse("//example.org/x"))
    }

    @Test
    fun anHttpLinkIsTriedAsHttps() {
        assertEquals(LinkInput.Web("https://example.org/a"), parse("http://example.org/a"))
        assertEquals(LinkInput.Web("http://example.org/a"), parse("http://example.org/a", upgrade = false))
    }

    @Test
    fun theAbstractPageOfAnArxivPaperBecomesItsPdf() {
        assertEquals(LinkInput.Web("https://arxiv.org/pdf/1706.03762"), parse("https://arxiv.org/abs/1706.03762"))
        assertEquals(LinkInput.Web("https://arxiv.org/pdf/1706.03762v5"), parse("arxiv.org/abs/1706.03762v5"))
    }

    @Test
    fun somethingThatIsNotALinkIsNotFound() {
        assertEquals(ImportError.NOT_FOUND, failure("").error)
        assertEquals(ImportError.NOT_FOUND, failure("bonjour").error)
        assertEquals(ImportError.NOT_FOUND, failure("deux mots").error)
    }

    @Test
    fun otherSchemesAreNotSupported() {
        assertEquals(ImportError.UNSUPPORTED_FORMAT, failure("ftp://example.org/x.pdf").error)
        assertEquals(ImportError.UNSUPPORTED_FORMAT, failure("file:///sdcard/x.pdf").error)
    }

    @Test
    fun aSharedTextThatIsOnlyALinkIsRecognised() {
        assertEquals("https://example.org/a", LinkParser.singleLink("https://example.org/a"))
        assertEquals("https://example.org/a", LinkParser.singleLink("  https://example.org/a\n"))
        assertEquals("10.1000/xyz", LinkParser.singleLink("10.1000/xyz"))
        assertEquals("doi:10.1000/xyz", LinkParser.singleLink("doi:10.1000/xyz"))
        assertNull(LinkParser.singleLink("Lisez ceci : https://example.org/a"))
        assertNull(LinkParser.singleLink("Bonjour tout le monde"))
        assertNull(LinkParser.singleLink("https://example.org/a\nhttps://example.org/b"))
        assertNull(LinkParser.singleLink("example.org"))
    }

    @Test
    fun theArxivIdentifierIsReadFromItsDoi() {
        assertEquals("1706.03762", LinkParser.arxivId("10.48550/arXiv.1706.03762"))
        assertEquals("1706.03762v2", LinkParser.arxivId("10.48550/ARXIV.1706.03762v2"))
        assertNull(LinkParser.arxivId("10.1000/xyz"))
    }

    @Test
    fun googleDriveAuthoritiesAreRecognised() {
        assertTrue(DriveAuthority.matches("com.google.android.apps.docs.storage"))
        assertTrue(DriveAuthority.matches("com.google.android.apps.docs.storage.legacy"))
        assertTrue(DriveAuthority.matches("com.google.android.apps.docs.files"))
        assertTrue(DriveAuthority.matches("COM.GOOGLE.ANDROID.APPS.DOCS.STORAGE"))
        assertTrue(DriveAuthority.matches("10@com.google.android.apps.docs.storage"))
        assertFalse(DriveAuthority.matches("com.android.providers.downloads.documents"))
        assertFalse(DriveAuthority.matches("com.google.android.apps.docsx"))
        assertFalse(DriveAuthority.matches("com.example.com.google.android.apps.docs.storage"))
        assertFalse(DriveAuthority.matches(null))
    }
}
