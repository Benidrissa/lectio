package io.github.benidrissa.lectio.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.Evidence
import io.github.benidrissa.lectio.model.Reference
import io.github.benidrissa.lectio.model.Technique
import io.github.benidrissa.lectio.ui.EvidenceBadge
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LocalGraph
import io.github.benidrissa.lectio.ui.label
import kotlinx.coroutines.launch

internal fun techniqueTag(technique: Technique): String = "sources-technique:${technique.name}"

internal fun referenceTag(id: String): String = "sources-reference:$id"

internal const val StudyLimitsTag = "sources-limits"
internal const val NotPromisedTag = "sources-not-promised"
internal const val OtherReferencesTag = "sources-other-references"

/** The techniques in the order of the design: the three reading techniques, the review, the routine, then listening. */
internal val SourceTechniques: List<Technique> =
    listOf(
        Technique.SKIM,
        Technique.PREQUESTIONS,
        Technique.RECALL,
        Technique.SPACED_REVIEW,
        Technique.FULL_ROUTINE,
        Technique.LISTENING,
    )

/** What the page shows, from the coach's texts. */
internal class SourcesContentData(
    val techniques: List<Pair<Evidence, List<Reference>>>,
    /** References that no technique cites, so that none of the coach's sources goes missing. */
    val others: List<Reference>,
    val limits: List<String>,
)

internal fun sourcesOf(evidence: (Technique) -> Evidence, references: List<Reference>, limits: List<String>): SourcesContentData {
    val byId = references.associateBy { it.id }
    val rows = SourceTechniques.map { technique ->
        val e = evidence(technique)
        e to e.references.mapNotNull { byId[it] }.distinctBy { it.id }
    }
    val cited = rows.flatMap { (_, refs) -> refs.map { it.id } }.toSet()
    return SourcesContentData(rows, references.filter { it.id !in cited }, limits)
}

@Composable
internal fun SourcesPage(onBack: (() -> Unit)?) {
    val coach = LocalGraph.current.coach
    val data = remember(coach) { sourcesOf(coach::evidence, coach.references(), coach.studyLimits()) }
    SourcesContent(data, onBack)
}

@Composable
internal fun SourcesContent(data: SourcesContentData, onBack: (() -> Unit)?) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val noBrowser = stringResource(R.string.settings_sources_no_browser)
    val open: (String) -> Unit = { url ->
        if (!openLink(context, url)) scope.launch { snackbar.showSnackbar(noBrowser) }
    }

    PageScaffold(SettingsPage.SOURCES, stringResource(R.string.settings_sources_title), onBack, snackbarHost = snackbar) {
        PageHeading(stringResource(R.string.settings_sources_heading))
        Paragraph(stringResource(R.string.settings_sources_intro))

        data.techniques.forEach { (evidence, references) -> TechniqueCard(evidence, references, open) }

        if (data.others.isNotEmpty()) {
            SectionHeading(stringResource(R.string.settings_sources_others), Modifier.testTag(OtherReferencesTag))
            SettingsCard {
                data.others.forEach { ReferenceLine(it, open) }
            }
        }

        SectionHeading(stringResource(R.string.settings_sources_limits_title))
        SettingsCard(Modifier.testTag(StudyLimitsTag)) {
            data.limits.forEach { limit -> Bullet(limit) }
            Bullet(stringResource(R.string.settings_sources_indicative))
        }

        SectionHeading(stringResource(R.string.settings_sources_not_promised_title))
        InfoNote(stringResource(R.string.settings_sources_not_promised), Modifier.testTag(NotPromisedTag))
    }
}

@Composable
private fun TechniqueCard(evidence: Evidence, references: List<Reference>, open: (String) -> Unit) {
    val title =
        if (evidence.technique == Technique.LISTENING) stringResource(R.string.settings_sources_listening_title) else evidence.technique.label()
    SettingsCard(Modifier.testTag(techniqueTag(evidence.technique))) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        EvidenceBadge(level = evidence.level, scope = evidence.scope.takeIf { it.isNotBlank() })
        Text(evidence.summary, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        InfoNote(evidence.caveat)
        if (references.isNotEmpty()) {
            Text(
                stringResource(R.string.settings_sources_references),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            references.forEach { ReferenceLine(it, open) }
        }
    }
}

/** One source. With a link the whole line opens it in the browser; without one it is only read. */
@Composable
private fun ReferenceLine(reference: Reference, open: (String) -> Unit) {
    val url = reference.url
    if (url == null) {
        Text(
            reference.citation,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(vertical = 4.dp).testTag(referenceTag(reference.id)),
        )
        return
    }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(onClickLabel = stringResource(R.string.settings_sources_open_link), role = Role.Button) { open(url) }
                .testTag(referenceTag(reference.id)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(reference.citation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun Bullet(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text("•", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}
