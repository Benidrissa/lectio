package io.github.benidrissa.lectio.feature.document

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.testing.FakeGraph
import io.github.benidrissa.lectio.testing.Samples
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The way into the Socratic tutor from the document sheet: there when the app wires it, one touch, and readable in both themes. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class DocumentSocraticEntryTest {
    @get:Rule val compose = createComposeRule()

    private var opened = 0

    private fun show(mode: ThemeMode, withEntry: Boolean) {
        compose.setContent {
            CompositionLocalProvider(LocalGraph provides FakeGraph()) {
                LectioTheme(mode) {
                    DocumentScreen(
                        documentId = Samples.ARTICLE_ID,
                        onStart = {},
                        onOpenSources = {},
                        onBack = {},
                        onOpenSocratic = if (withEntry) ({ opened++ }) else null,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `the sheet offers the Socratic tutor, one touch away`() {
        show(ThemeMode.LIGHT, withEntry = true)
        compose.onNodeWithTag(SocraticEntryTag).performScrollTo().assertExists()
        save("document_socratic_light")
        compose.onNodeWithTag(SocraticEntryTag).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `the entry reads in the dark theme too`() {
        show(ThemeMode.DARK, withEntry = true)
        compose.onNodeWithTag(SocraticEntryTag).performScrollTo().assertExists()
        save("document_socratic_dark")
    }

    @Test
    fun `a sheet shown without the tutor has no entry`() {
        show(ThemeMode.LIGHT, withEntry = false)
        compose.onNodeWithTag(SocraticEntryTag).assertDoesNotExist()
    }
}
