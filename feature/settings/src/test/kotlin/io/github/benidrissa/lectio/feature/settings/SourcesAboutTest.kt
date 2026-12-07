package io.github.benidrissa.lectio.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.benidrissa.lectio.model.EvidenceLevel
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.testing.FakeGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class SourcesAboutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val graph = FakeGraph()
    private val coach = graph.coach

    private fun open(page: SettingsPage) {
        compose.show(graph) { SettingsHost(start = page) }
    }

    private fun inCard(technique: Technique, vararg matchers: SemanticsMatcher) =
        compose.onNode(matchers.fold(hasAnyAncestor(hasTestTag(techniqueTag(technique)))) { acc, m -> acc and m })

    // ---- sources ------------------------------------------------------------------------------------------------------------------

    @Test
    fun `every technique has its card, in the order of the design`() {
        open(SettingsPage.SOURCES)
        compose.onNodeWithText("Sur quoi s'appuie Lectio$NB?").assertExists()
        val tops = SourceTechniques.map { compose.onNodeWithTag(techniqueTag(it)).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(6, tops.size)
        assertEquals(tops.sorted(), tops)
        listOf("Survol", "Pré-questions", "Rappel", "Révisions espacées", "Routine complète").forEach { compose.onNodeWithText(it).assertExists() }
        // Listening is titled as a question.
        compose.onNodeWithText("Lire ou écouter$NB?").assertExists()
    }

    @Test
    fun `each technique shows its badge, summary and caveat from the coach`() {
        open(SettingsPage.SOURCES)
        SourceTechniques.forEach { technique ->
            val evidence = coach.evidence(technique)
            inCard(technique, hasText(evidence.summary)).assertExists()
            inCard(technique, hasText(evidence.caveat)).assertExists()
            // The badge names its level and its scope.
            val label = if (evidence.scope.isBlank()) "" else " · ${evidence.scope}"
            val levelName =
                when (evidence.level) {
                    EvidenceLevel.HIGH -> "Preuve élevée"
                    EvidenceLevel.MODERATE -> "Preuve modérée"
                    EvidenceLevel.LIMITED -> "Preuve limitée"
                    EvidenceLevel.UNTESTED -> "Non testé tel quel"
                }
            inCard(technique, hasText("$levelName$label")).assertExists()
        }
    }

    @Test
    fun `the routine says it was never tested as such`() {
        open(SettingsPage.SOURCES)
        inCard(Technique.FULL_ROUTINE, hasText("Cette combinaison n'a pas été testée telle quelle par la recherche.")).assertExists()
        inCard(Technique.FULL_ROUTINE, hasText("Non testé tel quel")).assertExists()
    }

    @Test
    fun `every reference of the coach is listed under the techniques that cite it, with its citation`() {
        open(SettingsPage.SOURCES)
        val references = coach.references().associateBy { it.id }
        SourceTechniques.forEach { technique ->
            coach.evidence(technique).references.forEach { id ->
                val reference = references.getValue(id)
                inCard(technique, hasTestTag(referenceTag(id))).assertExists()
                inCard(technique, hasText(reference.citation)).assertExists()
            }
        }
        // Each of the four references appears somewhere on the page.
        references.keys.forEach { id -> assertTrue(id, compose.onAllNodesWithTag(referenceTag(id)).fetchSemanticsNodes().isNotEmpty()) }
    }

    @Test
    fun `a reference opens its link in the browser`() {
        open(SettingsPage.SOURCES)
        inCard(Technique.SKIM, hasTestTag(referenceTag("duggan2009"))).performScrollTo().performClick()
        compose.settle()
        val started = shadowOf(compose.activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://doi.org/10.1037/a0016995", started.dataString)
        assertNull(shadowOf(compose.activity).nextStartedActivity)
    }

    @Test
    fun `the limits of the studies and what Lectio does not promise close the page`() {
        open(SettingsPage.SOURCES)
        compose.onNodeWithText("Limites des études").assertExists()
        coach.studyLimits().forEach { limit -> compose.onNode(hasAnyAncestor(hasTestTag(StudyLimitsTag)) and hasText(limit)).assertExists() }
        compose.onNode(hasAnyAncestor(hasTestTag(StudyLimitsTag)) and hasText("indicatifs", substring = true)).assertExists()
        compose.onNodeWithText("Ce que Lectio ne promet pas").assertExists()
        compose.onNode(hasAnyAncestor(hasTestTag(NotPromisedTag)) and hasText("1${NB}000 mots par minute", substring = true)).assertExists()
        compose.onNode(
            hasAnyAncestor(hasTestTag(NotPromisedTag)) and hasText("le temps total pour maîtriser un document", substring = true),
        ).assertExists()
    }

    // ---- about --------------------------------------------------------------------------------------------------------------------

    @Test
    fun `about gives the name, the provisional name, the licence and the link to the source`() {
        open(SettingsPage.ABOUT)
        compose.onNodeWithText("Lectio").assertExists()
        compose.onNodeWithTag(AboutVersionTag).assertExists()
        compose.onNodeWithText("Lectio est un nom de travail provisoire.").assertExists()
        compose.onNodeWithText("logiciel libre, publié sous licence GPL-3.0", substring = true).assertExists()
        compose.onNodeWithText("https://github.com/Benidrissa/lectio").assertExists()
    }

    @Test
    fun `the source link opens in the browser`() {
        open(SettingsPage.ABOUT)
        compose.tap(AboutSourceTag)
        val started = shadowOf(compose.activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://github.com/Benidrissa/lectio", started.dataString)
    }

    @Test
    fun `the components are listed with their licences, one for one`() {
        open(SettingsPage.ABOUT)
        val resources = compose.activity.resources
        val names = resources.getStringArray(R.array.settings_about_component_names).toList()
        val licences = resources.getStringArray(R.array.settings_about_component_licences).toList()
        assertEquals(names.size, licences.size)
        listOf(
            "sherpa-onnx", "ONNX Runtime", "espeak-ng", "Piper", "Kokoro", "PdfBox-Android", "Tesseract4Android", "tessdata", "LiteRT-LM",
            "Gemma", "jsoup", "OkHttp", "Commons Compress", "AndroidX", "Compose", "Media3", "Kotlin", "kotlinx",
        ).forEach { wanted -> assertTrue("$wanted is credited", names.any { it.contains(wanted) }) }
        names.forEach { compose.onNode(hasAnyAncestor(hasTestTag(AboutComponentsTag)) and hasText(it)).assertExists() }
        assertEquals("Apache-2.0", licences[names.indexOf("sherpa-onnx")])
        assertEquals("MIT", licences[names.indexOf("ONNX Runtime")])
        assertEquals("GPL-3.0", licences[names.indexOfFirst { it.startsWith("espeak-ng") }])
        assertEquals("MIT", licences[names.indexOf("jsoup")])
        assertTrue(licences[names.indexOfFirst { it.startsWith("Voix Piper") }].contains("Voix"))
    }

    @Test
    fun `the version is read from the package manager`() {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val info =
            PackageInfo().apply {
                packageName = "io.github.benidrissa.lectio.test"
                versionName = "1.2.3"
                applicationInfo = ApplicationInfo().apply { packageName = "io.github.benidrissa.lectio.test" }
            }
        shadowOf(application.packageManager).installPackage(info)
        val context =
            object : ContextWrapper(application) {
                override fun getPackageName(): String = "io.github.benidrissa.lectio.test"
            }
        assertEquals("1.2.3", appVersionName(context))
    }

    @Test
    fun `an unknown package gives no version instead of a crash`() {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val context =
            object : ContextWrapper(application) {
                override fun getPackageName(): String = "absent.package"
            }
        assertNull(appVersionName(context))
    }

    @Test
    fun `a link that nothing can open is not a crash`() {
        val context =
            object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
                override fun startActivity(intent: Intent?) {
                    throw ActivityNotFoundException("no browser")
                }
            }
        assertFalse(openLink(context, "https://example.org"))
    }
}
