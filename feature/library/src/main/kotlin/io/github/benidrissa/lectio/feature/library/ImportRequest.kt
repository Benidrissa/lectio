package io.github.benidrissa.lectio.feature.library

import io.github.benidrissa.lectio.model.SourceKind

/** What another app, a link or the picker hands over to be imported. */
sealed interface ImportRequest {
    data class FromUri(val uri: String, val source: SourceKind = SourceKind.FILE) : ImportRequest

    data class FromUrl(val url: String) : ImportRequest

    data class FromText(val title: String?, val text: String) : ImportRequest
}
