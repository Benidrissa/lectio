package io.github.benidrissa.lectio.feature.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.benidrissa.lectio.model.DocType
import io.github.benidrissa.lectio.model.SourceKind

internal fun DocType.filterIcon(): ImageVector =
    when (this) {
        DocType.SCIENTIFIC_ARTICLE -> Icons.Outlined.Science
        DocType.TEXTBOOK -> Icons.Outlined.School
        DocType.REPORT -> Icons.Outlined.Business
        DocType.ESSAY -> Icons.Outlined.Newspaper
        DocType.NARRATIVE -> Icons.AutoMirrored.Outlined.MenuBook
        DocType.UNKNOWN -> Icons.Outlined.Description
    }

internal fun SourceKind.filterIcon(): ImageVector =
    when (this) {
        SourceKind.FILE -> Icons.Outlined.PhoneAndroid
        SourceKind.DRIVE -> Icons.Outlined.Cloud
        SourceKind.URL -> Icons.Outlined.Link
        SourceKind.WEB_PAGE -> Icons.Outlined.Language
        SourceKind.DOI -> Icons.Outlined.Fingerprint
        SourceKind.SHARED -> Icons.Outlined.Share
    }
