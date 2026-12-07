package io.github.benidrissa.lectio.feature.document

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Subject
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Science
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.Goal
import io.github.benidrissa.lectio.model.ReadingMode
import io.github.benidrissa.lectio.model.SourceKind
import io.github.benidrissa.lectio.ui.VisualOption
import io.github.benidrissa.lectio.ui.description
import io.github.benidrissa.lectio.ui.label

@Composable
internal fun goalOptions(): List<VisualOption<Goal>> =
    Goal.entries.map { goal ->
        val icon =
            when (goal) {
                Goal.TRIAGE -> Icons.Outlined.Checklist
                Goal.UNDERSTAND -> Icons.Outlined.Psychology
                Goal.RETAIN -> Icons.Outlined.Bookmarks
            }
        VisualOption(goal, icon, goal.label(), goal.description())
    }

@Composable
internal fun typeOptions(): List<VisualOption<DocType>> =
    DocType.entries.map { type ->
        val icon: ImageVector
        val description: Int
        when (type) {
            DocType.SCIENTIFIC_ARTICLE -> {
                icon = Icons.Outlined.Science
                description = R.string.document_type_article_description
            }
            DocType.TEXTBOOK -> {
                icon = Icons.Outlined.School
                description = R.string.document_type_textbook_description
            }
            DocType.REPORT -> {
                icon = Icons.Outlined.Business
                description = R.string.document_type_report_description
            }
            DocType.ESSAY -> {
                icon = Icons.Outlined.Newspaper
                description = R.string.document_type_essay_description
            }
            DocType.NARRATIVE -> {
                icon = Icons.AutoMirrored.Outlined.MenuBook
                description = R.string.document_type_narrative_description
            }
            DocType.UNKNOWN -> {
                icon = Icons.Outlined.Description
                description = R.string.document_type_unknown_description
            }
        }
        VisualOption(type, icon, type.label(), stringResource(description))
    }

@Composable
internal fun readingModeOptions(): List<VisualOption<ReadingMode>> =
    listOf(
        VisualOption(
            ReadingMode.SKIM,
            Icons.AutoMirrored.Outlined.Subject,
            stringResource(R.string.document_reading_skim),
            stringResource(R.string.document_reading_skim_description),
        ),
        VisualOption(
            ReadingMode.SKIM_THEN_TARGETED,
            Icons.Outlined.CenterFocusStrong,
            stringResource(R.string.document_reading_targeted),
            stringResource(R.string.document_reading_targeted_description),
        ),
        VisualOption(
            ReadingMode.FULL,
            Icons.AutoMirrored.Outlined.MenuBook,
            stringResource(R.string.document_reading_full),
            stringResource(R.string.document_reading_full_description),
        ),
    )

internal fun SourceKind.icon(): ImageVector =
    when (this) {
        SourceKind.FILE -> Icons.Outlined.PhoneAndroid
        SourceKind.DRIVE -> Icons.Outlined.Cloud
        SourceKind.URL, SourceKind.DOI -> Icons.Outlined.Link
        SourceKind.WEB_PAGE -> Icons.Outlined.Language
        SourceKind.SHARED -> Icons.Outlined.Share
    }
