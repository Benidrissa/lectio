package io.github.benidrissa.lectio.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TessdataTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun assetSize(name: String): Long = context.assets.open("tessdata/$name").use { input -> input.readBytes().size.toLong() }

    @Test
    fun theBundledLanguageDataIsCopiedWhereTesseractLooksForIt() {
        val root = TessdataInstaller.install(context)
        assertEquals(File(context.filesDir, "tesseract"), root)
        for (language in listOf("fra", "eng")) {
            val installed = File(root, "tessdata/$language.traineddata")
            assertTrue("$language is installed", installed.isFile)
            assertEquals(assetSize("$language.traineddata"), installed.length())
            // tessdata_fast: a few megabytes in all, not the 30 MB of the best models.
            assertTrue(installed.length() in 500_000L..8_000_000L)
        }
        assertTrue(File(root, "tessdata").list().orEmpty().none { it.endsWith(".part") })
    }

    @Test
    fun aSecondCallLeavesTheFilesAloneAndABrokenCopyIsReplaced() {
        val root = TessdataInstaller.install(context)
        val french = File(root, "tessdata/fra.traineddata")
        french.setLastModified(1_000_000_000_000L)
        val stamp = french.lastModified()
        TessdataInstaller.install(context)
        assertEquals("not copied again", stamp, french.lastModified())

        french.writeBytes(ByteArray(10))
        TessdataInstaller.install(context)
        assertEquals(assetSize("fra.traineddata"), french.length())
    }

    @Test
    fun theAssetsAreTheFastModelsWithTheirLicence() {
        val licence = context.assets.open("tessdata/LICENSE-tessdata_fast.txt").use { String(it.readBytes()) }
        assertTrue(licence.contains("Apache License"))
        assertEquals(4_113_088L, assetSize("eng.traineddata"))
        assertEquals(1_130_365L, assetSize("fra.traineddata"))
    }
}
