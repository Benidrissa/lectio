package io.github.benidrissa.lectio.feature.library

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.model.CoverCandidate
import io.github.benidrissa.lectio.model.CoverSearch
import io.github.benidrissa.lectio.model.CoverService
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.ui.InfoNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class CoverPage { CHOICES, PAGES, SEARCH }

internal const val CoverPageChoiceTag = "cover-choice-page"
internal const val CoverPictureChoiceTag = "cover-choice-picture"
internal const val CoverOriginalChoiceTag = "cover-choice-original"
internal const val CoverMorePagesTag = "cover-more-pages"
internal const val CoverSearchChoiceTag = "cover-choice-search"
internal const val CoverSearchStartTag = "cover-search-start"
internal const val CoverSearchRetryTag = "cover-search-retry"

internal fun coverPageTag(page: Int): String = "cover-page-$page"

internal fun coverCandidateTag(id: String): String = "cover-candidate-$id"

/** How many pages are drawn at a time to choose among. A cover is nearly always within the first of them. */
internal const val CoverPagesAtATime = 12

/** What the sheet asks for. Each of them closes it: the cover changes in the library a moment later. */
internal class CoverActions(
    val onPickPicture: () -> Unit = {},
    val onUsePage: (page: Int) -> Unit = {},
    val onUseOriginal: () -> Unit = {},
    val onUseCandidate: (CoverCandidate) -> Unit = {},
    /** The person has read what a search sends and goes on. Unlike the others, this does not close the sheet. */
    val onSearchNoteSeen: () -> Unit = {},
)

/** The sheet opened by « Changer la couverture »: where the new cover comes from, then which page of the book or which cover of the catalogue. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CoverSheet(document: DocumentInfo, covers: CoverService, actions: CoverActions, searchNoteSeen: Boolean, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        CoverSheetContent(document, covers, actions, searchNoteSeen = searchNoteSeen)
    }
}

/** The inside of the sheet, apart from its window so that it can be shown and tested on its own. */
@Composable
internal fun CoverSheetContent(
    document: DocumentInfo,
    covers: CoverService,
    actions: CoverActions,
    modifier: Modifier = Modifier,
    initialPage: CoverPage = CoverPage.CHOICES,
    /** True once the person has read, on this phone, what a search sends to the catalogue: it is then not said again. */
    searchNoteSeen: Boolean = false,
) {
    var page by rememberSaveable { mutableStateOf(initialPage) }
    // What the catalogue answered. It is kept here, above the part of the sheet that shows it, and across a turn of the phone:
    // the catalogue is asked when the person asks, not each time the answer comes back on screen.
    var search by rememberSaveable(document.id, stateSaver = CoverSearchSaver) { mutableStateOf<CoverSearch?>(null) }
    BackHandler(enabled = page != CoverPage.CHOICES) { page = CoverPage.CHOICES }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        when (page) {
            CoverPage.CHOICES -> CoverChoices(document, actions, onPages = { page = CoverPage.PAGES }, onSearch = { page = CoverPage.SEARCH })
            CoverPage.PAGES -> PagesOfTheBook(document, covers, onBack = { page = CoverPage.CHOICES }, onUsePage = actions.onUsePage)
            CoverPage.SEARCH ->
                CoversOfTheCatalogue(
                    document = document,
                    covers = covers,
                    result = search,
                    onResult = { search = it },
                    noteSeen = searchNoteSeen,
                    onNoteSeen = actions.onSearchNoteSeen,
                    onBack = { page = CoverPage.CHOICES },
                    onUse = actions.onUseCandidate,
                )
        }
    }
}

@Composable
private fun CoverChoices(document: DocumentInfo, actions: CoverActions, onPages: () -> Unit, onSearch: () -> Unit) {
    Text(
        text = stringResource(R.string.library_cover_title),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
    )
    Text(
        text = document.title,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    // Only a document that kept its original has pages to show: a PDF.
    if (document.originalPath != null) {
        Choice(Icons.AutoMirrored.Outlined.MenuBook, R.string.library_cover_page_title, R.string.library_cover_page_description, onPages, CoverPageChoiceTag)
    }
    Choice(Icons.Outlined.Image, R.string.library_cover_picture_title, R.string.library_cover_picture_description, actions.onPickPicture, CoverPictureChoiceTag)
    Choice(Icons.Outlined.TravelExplore, R.string.library_cover_search_title, R.string.library_cover_search_description, onSearch, CoverSearchChoiceTag)
    if (document.coverChosen) {
        Choice(Icons.Outlined.Restore, R.string.library_cover_original_title, R.string.library_cover_original_description, actions.onUseOriginal, CoverOriginalChoiceTag)
    }
}

/** One page offered as a cover: its number, and its picture once it is drawn (null: it could not be). */
private class OfferedPage(val number: Int, val picture: ImageBitmap?)

/**
 * The first pages of the book, drawn small, three to a row; more of them on request. They are asked for when this part of the
 * sheet opens, and again if the phone is turned: drawing a dozen pages small takes a moment, not more.
 */
@Composable
private fun PagesOfTheBook(document: DocumentInfo, covers: CoverService, onBack: () -> Unit, onUsePage: (Int) -> Unit) {
    val pages = remember(document.id) { mutableStateListOf<OfferedPage>() }
    var total by remember(document.id) { mutableIntStateOf(-1) }
    var wanted by rememberSaveable(document.id) { mutableIntStateOf(CoverPagesAtATime) }
    // False while pages are being drawn. A request that brings nothing ends the wait too: the button asks again.
    var settled by remember(document.id) { mutableStateOf(false) }
    val widthPx = with(LocalDensity.current) { 120.dp.roundToPx() }

    LaunchedEffect(document.id, wanted) {
        settled = false
        while (pages.size < wanted && (total < 0 || pages.size < total)) {
            val batch = covers.pages(document.id, firstPage = pages.size + 1, count = minOf(CoverPagesAtATime, wanted - pages.size), widthPx = widthPx)
            total = batch.total
            if (batch.pictures.isEmpty()) break
            val drawn =
                withContext(Dispatchers.Default) {
                    batch.pictures.mapIndexed { index, bytes ->
                        OfferedPage(batch.firstPage + index, bytes?.let { decodePage(it) })
                    }
                }
            pages.addAll(drawn)
        }
        settled = true
    }

    PartHeader(stringResource(R.string.library_cover_pages_title), onBack)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        pages.chunked(PagesPerRow).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { offered -> PageToChoose(offered, onClick = { onUsePage(offered.number) }, modifier = Modifier.weight(1f)) }
                // A last row that is not full keeps its pages the size of the others.
                repeat(PagesPerRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        when {
            !settled ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.library_cover_pages_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            pages.isEmpty() -> InfoNote(stringResource(R.string.library_cover_pages_none))
            pages.size < total ->
                TextButton(onClick = { wanted = pages.size + CoverPagesAtATime }, modifier = Modifier.heightIn(min = 48.dp).testTag(CoverMorePagesTag)) {
                    Text(stringResource(R.string.library_cover_pages_more))
                }
        }
    }
}

private const val PagesPerRow = 3

private val CoverSearchSaver: Saver<CoverSearch?, ArrayList<String>> = Saver(save = { encodeCoverSearch(it) }, restore = { decodeCoverSearch(it) })

/** The title of a part of the sheet, with the way back to its choices. */
@Composable
private fun PartHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.library_cover_back))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
}

/**
 * The covers the catalogue has for this document. The first time on a phone, what the search sends is said before anything is
 * sent, and the search waits for « Chercher ». The covers found are always shown to choose among, even a single one: found by
 * the title, they may be those of another edition or of another book.
 */
@Composable
private fun CoversOfTheCatalogue(
    document: DocumentInfo,
    covers: CoverService,
    /** The answer already had, if any: the catalogue is not asked again for it. */
    result: CoverSearch?,
    onResult: (CoverSearch?) -> Unit,
    noteSeen: Boolean,
    onNoteSeen: () -> Unit,
    onBack: () -> Unit,
    onUse: (CoverCandidate) -> Unit,
) {
    var started by rememberSaveable(document.id) { mutableStateOf(noteSeen) }
    var attempt by rememberSaveable(document.id) { mutableIntStateOf(0) }

    // Asked once the person has gone on, and again only when they ask again: not when the phone is turned, nor when this part
    // of the sheet is left and come back to.
    LaunchedEffect(document.id, started, attempt) {
        if (started && result == null) onResult(covers.search(document.id))
    }

    PartHeader(stringResource(R.string.library_cover_search_title), onBack)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val found = result
        when {
            !started -> {
                InfoNote(stringResource(R.string.library_cover_search_note))
                Button(
                    onClick = {
                        onNoteSeen()
                        started = true
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(CoverSearchStartTag),
                ) {
                    Text(stringResource(R.string.library_cover_search_start))
                }
            }
            found == null ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.library_cover_search_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            found is CoverSearch.Found -> {
                Text(
                    text = stringResource(if (found.byIsbn) R.string.library_cover_search_by_isbn else R.string.library_cover_search_by_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                found.candidates.chunked(PagesPerRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { candidate -> CandidateToChoose(candidate, covers, onClick = { onUse(candidate) }, modifier = Modifier.weight(1f)) }
                        repeat(PagesPerRow - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Text(
                    text = stringResource(R.string.library_cover_search_source),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            found is CoverSearch.NoneFound -> InfoNote(stringResource(R.string.library_cover_search_none))
            else -> {
                InfoNote(stringResource(R.string.library_cover_search_unreachable))
                TextButton(
                    onClick = {
                        onResult(null)
                        attempt++
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(CoverSearchRetryTag),
                ) {
                    Text(stringResource(R.string.library_cover_search_retry))
                }
            }
        }
    }
}

/** One cover of the catalogue: its picture once it has come, and under it what tells which book and which edition it is. */
@Composable
private fun CandidateToChoose(candidate: CoverCandidate, covers: CoverService, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val picture by produceState<ImageBitmap?>(initialValue = null, key1 = candidate.id) {
        value = covers.candidatePicture(candidate)?.let { bytes -> withContext(Dispatchers.Default) { decodePage(bytes) } }
    }
    val details = listOfNotNull(candidate.author, candidate.year?.toString()).joinToString(" · ")
    val spoken = listOfNotNull(candidate.title.takeIf { it.isNotBlank() }, candidate.author, candidate.year?.toString()).joinToString(", ")
    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = spoken }
                .testTag(coverCandidateTag(candidate.id)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().aspectRatio(5f / 7f),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            val shown = picture
            if (shown != null) {
                Image(bitmap = shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize())
            }
        }
        Text(
            text = candidate.title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp).clearAndSetSemantics { },
        )
        Text(
            text = details,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 4.dp).clearAndSetSemantics { },
        )
    }
}

@Composable
private fun PageToChoose(offered: OfferedPage, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.library_cover_page_number, offered.number)
    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label }
                .testTag(coverPageTag(offered.number)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().aspectRatio(5f / 7f),
            shape = RoundedCornerShape(10.dp),
            // Paper white in both themes: these are pages, and a page that could not be drawn is an empty one.
            color = Color.White,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            val picture = offered.picture
            if (picture != null) {
                Image(bitmap = picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize())
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp).clearAndSetSemantics { },
        )
    }
}

private fun decodePage(bytes: ByteArray): ImageBitmap? =
    try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
