package io.github.benidrissa.lectio.feature.reader

import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasText
import io.github.benidrissa.lectio.model.LectioGraph
import io.github.benidrissa.lectio.model.ThemeMode
import io.github.benidrissa.lectio.ui.LectioTheme
import io.github.benidrissa.lectio.ui.LocalGraph
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

internal fun SemanticsNodeInteraction.saveScreenshot(name: String) {
    val directory = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** The styled text of a node that shows text. */
internal fun SemanticsNodeInteraction.styledText(): AnnotatedString = fetchSemanticsNode().styledText()

internal fun SemanticsNode.styledText(): AnnotatedString = config[SemanticsProperties.Text].first()

/** Lets virtual time pass for the screen (animations, delays in effects) and for the view model, whose delays run on the main looper. */
internal fun ComposeContentTestRule.advance(millis: Long) {
    mainClock.advanceTimeBy(millis)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    waitForIdle()
}

/**
 * Waits for [condition], letting virtual time pass in small steps and real time for the work that runs on other threads (the view
 * model loads the text off the main thread, and its answers come back through the main looper).
 */
internal fun ComposeContentTestRule.await(timeoutMillis: Long = 10_000, condition: () -> Boolean) {
    val end = System.nanoTime() + timeoutMillis * 1_000_000
    while (!condition()) {
        check(System.nanoTime() < end) { "Timed out waiting for the condition" }
        advance(50)
        Thread.sleep(10)
    }
}

/** Waits for the text to be on screen. */
internal fun ComposeContentTestRule.waitForReader() {
    await { onAllNodesWithTag("reader_list").fetchSemanticsNodes().isNotEmpty() }
    waitForIdle()
}

internal fun ComposeContentTestRule.exists(tag: String): Boolean = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

internal fun ComposeContentTestRule.paragraph(startsWith: String): SemanticsNodeInteraction = onNode(hasText(startsWith, substring = true))

/** The block at the top of the screen. */
internal fun ComposeContentTestRule.firstVisibleBlock(): Int = onNodeWithTag("reader_list").fetchSemanticsNode().config[FirstVisibleBlockKey]

@Composable
internal fun Themed(graph: LectioGraph, mode: ThemeMode, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGraph provides graph) { LectioTheme(mode, content) }
}
