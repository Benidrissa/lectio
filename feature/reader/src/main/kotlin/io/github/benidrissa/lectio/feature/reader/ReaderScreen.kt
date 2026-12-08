package io.github.benidrissa.lectio.feature.reader

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.benidrissa.lectio.model.DocumentContent
import io.github.benidrissa.lectio.model.DocumentInfo
import io.github.benidrissa.lectio.ui.InfoNote
import io.github.benidrissa.lectio.ui.LectioTopBar
import io.github.benidrissa.lectio.ui.LocalGraph
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The reader: the text of a document with the skim mode, the marks of the pre-questions, the voice's highlight, search, a table of
 * contents, display settings and, for a PDF, the original pages. Everything comes from [LocalGraph].
 *
 * @param sessionId the running session, or null when the document is simply opened to read.
 * @param startBlock the block to show first (a passage opened from a review card); null means the saved reading position.
 * @param audioBar the small audio bar shown at the bottom while the voice is active (from `:feature:player`).
 * @param audioPlayer the full audio player, shown when asked (from `:feature:player`).
 */
@Composable
fun ReaderScreen(
    documentId: String,
    sessionId: Long?,
    onExit: (ReaderExit) -> Unit,
    onOpenVoices: () -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    startBlock: Int? = null,
    audioBar: @Composable (onOpenPlayer: () -> Unit) -> Unit = {},
    audioPlayer: @Composable (onDismiss: () -> Unit) -> Unit = {},
) {
    val graph = LocalGraph.current
    val viewModel: ReaderViewModel =
        viewModel(
            key = "reader:$documentId:$sessionId:$startBlock",
            factory =
                viewModelFactory {
                    initializer {
                        ReaderViewModel(
                            documentId = documentId,
                            sessionId = sessionId,
                            startBlock = startBlock,
                            documents = graph.documents,
                            coach = graph.coach,
                            sessions = graph.sessions,
                            questions = graph.questions,
                            audio = graph.audio,
                            voices = graph.voices,
                            pronunciation = graph.pronunciation,
                            settingsRepository = graph.settings,
                        )
                    }
                },
        )
    // A new view model (another session or starting block) must open its own list, not keep the scroll state of the previous one.
    key(viewModel) { ReaderHost(viewModel, onExit, onOpenVoices, onOpenSources, onBack, modifier, audioBar, audioPlayer) }
}

@Composable
internal fun ReaderHost(
    viewModel: ReaderViewModel,
    onExit: (ReaderExit) -> Unit,
    onOpenVoices: () -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    audioBar: @Composable (onOpenPlayer: () -> Unit) -> Unit = {},
    audioPlayer: @Composable (onDismiss: () -> Unit) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> viewModel.setInFront(true)
                    Lifecycle.Event.ON_STOP -> {
                        viewModel.setInFront(false)
                        viewModel.leave()
                    }
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setInFront(false)
            viewModel.leave()
        }
    }
    ReaderTheme(state.settings.theme) {
        Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val document = state.document
            val content = state.content
            if (state.phase == ReaderPhase.READY && document != null && content != null) {
                ReaderLoaded(viewModel, state, document, content, onExit, onOpenVoices, onOpenSources, onBack, audioBar, audioPlayer)
            } else {
                StatusView(unavailable = state.phase == ReaderPhase.UNAVAILABLE, onBack = onBack)
            }
        }
    }
}

/** Shown while the text opens, and when it cannot be opened at all. */
@Composable
private fun StatusView(unavailable: Boolean, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        LectioTopBar(title = "", onBack = onBack)
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            if (unavailable) {
                InfoNote(stringResource(R.string.reader_unavailable), Modifier.testTag("reader_unavailable"))
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator()
                    Text(
                        stringResource(R.string.reader_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private const val MAX_TEXT_WIDTH_DP = 720
private const val BARS_SCROLL_THRESHOLD_DP = 24

@Composable
private fun ReaderLoaded(
    viewModel: ReaderViewModel,
    state: ReaderState,
    document: DocumentInfo,
    content: DocumentContent,
    onExit: (ReaderExit) -> Unit,
    onOpenVoices: () -> Unit,
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    audioBar: @Composable (onOpenPlayer: () -> Unit) -> Unit,
    audioPlayer: @Composable (onDismiss: () -> Unit) -> Unit,
) {
    val blocks = content.blocks
    val lastIndex = blocks.lastIndex
    val reader = state.settings.reader
    val density = LocalDensity.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Two pages side by side: in the "Pages" layout, on a screen wide enough for the text size (see showsTwoPages).
    val configuration = LocalConfiguration.current
    var readerWidth by remember { mutableIntStateOf(0) }
    val twoPages =
        showsTwoPages(
            mode = reader.twoPages,
            paged = reader.paged,
            widthDp = if (readerWidth > 0) readerWidth / density.density else configuration.screenWidthDp.toFloat(),
            screenHeightDp = configuration.screenHeightDp.toFloat(),
            landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            textSizeDp = BASE_TEXT_SP * reader.fontScale * density.fontScale,
            lineHeightDp = BASE_TEXT_SP * reader.fontScale * reader.lineSpacing * density.fontScale,
        )
    val place = rememberReadingPlace(viewModel.currentPosition().coerceIn(0, lastIndex))
    val spread = remember(twoPages) { if (twoPages) SpreadState(place.anchor) else null }
    // The list starts again from the current position each time it takes over from the pages.
    val listState = key(twoPages) { rememberLazyListState(initialFirstVisibleItemIndex = viewModel.currentPosition().coerceIn(0, lastIndex)) }
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    var stripHeight by remember { mutableIntStateOf(0) }
    var persistentHeight by remember { mutableIntStateOf(0) }
    val statusTop = WindowInsets.statusBars.getTop(density)

    val barsVisible = state.barsVisible || state.search != null
    val hide by animateFloatAsState(if (barsVisible) 0f else 1f, label = "bars")

    val style = rememberReaderStyle(reader, document.language)
    val palette = rememberBlockPalette()
    val linkListener =
        remember(context) {
            LinkInteractionListener { link -> (link as? LinkAnnotation.Url)?.url?.let { openLink(context, it) } }
        }

    // The list tells the view model what is on screen: it saves the position and follows the voice from there.
    LaunchedEffect(listState, lastIndex) {
        if (twoPages) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex to (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: listState.firstVisibleItemIndex) }
            .collect { (first, last) -> viewModel.onViewport(first.coerceAtMost(lastIndex), last.coerceAtMost(lastIndex)) }
    }

    // A jump asked for by the table of contents or by search.
    val request = state.scrollRequest
    LaunchedEffect(request?.token, twoPages) {
        if (request == null || twoPages) return@LaunchedEffect
        val index = request.block.coerceIn(0, lastIndex)
        val onScreen = listState.layoutInfo.visibleItemsInfo.any { it.index == index }
        if (request.exact || !onScreen) listState.scrollToItem(index)
        viewModel.consumeScrollRequest(request.token)
    }

    // The list follows the voice: it moves only when the spoken block is off screen; the block itself then brings the sentence into view.
    val spokenBlock = state.spoken?.block
    LaunchedEffect(spokenBlock, state.followVoice, state.followToken) {
        if (!state.followVoice || spokenBlock == null || twoPages) return@LaunchedEffect
        val index = spokenBlock.coerceIn(0, lastIndex)
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.animateScrollToItem(index)
    }
    if (!twoPages) ListPlaceEffects(listState, blocks, place, slackPx = with(density) { style.body.lineHeight.toPx() }.roundToInt())

    // The warning of the skim mode stays long enough to be read, then gives the room back; the info button brings it back.
    LaunchedEffect(state.skimWarning) {
        if (state.skimWarning) {
            delay(SKIM_WARNING_MILLIS)
            viewModel.setSkimWarning(false)
        }
    }

    // A short line (the hint of a marked passage) goes away by itself.
    LaunchedEffect(state.noticeToken) {
        if (state.notice != null) {
            delay(NOTICE_MILLIS)
            viewModel.clearNotice(state.noticeToken)
        }
    }

    val view = LocalView.current
    DisposableEffect(reader.keepScreenOn, view) {
        view.keepScreenOn = reader.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    BackHandler(enabled = state.search != null && state.sheet == null) { viewModel.closeSearch() }

    val barsThresholdPx = with(density) { BARS_SCROLL_THRESHOLD_DP.dp.toPx() }

    fun turnPage(direction: Int) {
        viewModel.onUserScrolled()
        scope.launch {
            val viewport = listState.layoutInfo.viewportSize.height - topHeight - bottomHeight
            val overlap = with(density) { 28.dp.toPx() }
            listState.animateScrollBy(direction * (viewport - overlap).coerceAtLeast(120f))
        }
    }

    val part = state.part
    // What is on screen, from whichever shows the text. Before the pages are first laid out: the place they open at.
    val firstVisible by remember(listState, spread) {
        derivedStateOf {
            (if (spread != null) spread.result?.firstBlock ?: place.anchor.block else listState.firstVisibleItemIndex).coerceIn(0, lastIndex)
        }
    }
    val lastVisible by remember(listState, spread) {
        derivedStateOf {
            val last = if (spread != null) spread.result?.lastBlock ?: place.anchor.block else listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last.coerceIn(0, lastIndex)
        }
    }

    val env =
        BlockEnv(
            style = style,
            palette = palette,
            skim = state.skim,
            skeleton = state.skeleton,
            revealed = state.revealed,
            marks = state.marks,
            spoken = state.spoken,
            audioActive = state.audioActive,
            follow = state.followVoice && state.audioActive,
            followToken = state.followToken,
            search = state.search,
            topMarginPx = (topHeight + with(density) { 24.dp.toPx() }),
            bottomMarginPx = (bottomHeight + with(density) { 24.dp.toPx() }),
            linkListener = linkListener,
            imagePath = viewModel::imagePath,
            isOnScreen = { index -> spread?.isOnScreen(index) ?: listState.layoutInfo.visibleItemsInfo.any { it.index == index } },
            onToggleReveal = viewModel::toggleReveal,
            onSeek = viewModel::onSentenceTap,
            onShowMarks = viewModel::showMarks,
            onDwell = viewModel::onBlockDwell,
            part = part,
            partContinued = state.partContinued,
            blockCount = blocks.size,
            onFinishPart = { viewModel.finishPart { onExit(ReaderExit.DONE) } },
            onContinuePart = viewModel::continueBeyondPart,
        )

    // « J'ai terminé » from the menu: the whole document when the session covers all of it, else only the part.
    val finishFromMenu = { viewModel.finish { onExit(ReaderExit.DONE) } }
    // At the very end of the document: it is finished.
    val finishDocument = { viewModel.finishDocument { onExit(ReaderExit.DONE) } }

    // imePadding: with the keyboard up for the search, the toolbar and the text stay above it (a no-op when the window already resizes).
    Box(Modifier.fillMaxSize().onSizeChanged { readerWidth = it.width }.imePadding()) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(viewModel, barsThresholdPx, twoPages) { if (!twoPages) watchUserScroll(viewModel, barsThresholdPx) }
                .pointerInput(reader.paged, twoPages) {
                    if (twoPages) return@pointerInput
                    detectTapGestures { offset ->
                        val fraction = offset.x / size.width
                        when {
                            reader.paged && fraction < 1f / 3f -> turnPage(-1)
                            reader.paged && fraction > 2f / 3f -> turnPage(1)
                            else -> viewModel.toggleBars()
                        }
                    }
                },
        ) {
            if (spread != null) {
                SpreadReader(
                    spread = spread,
                    viewModel = viewModel,
                    state = state,
                    content = content,
                    language = document.language,
                    env = env,
                    place = place,
                    barsVisible = barsVisible,
                    barsTop = topHeight,
                    barsBottom = bottomHeight,
                    bareTop = statusTop + stripHeight,
                    bareBottom = persistentHeight,
                    hasEnd = part?.last != lastIndex,
                    onFinishDocument = finishDocument,
                )
            }
            if (spread == null) LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = with(density) { topHeight.toDp() } + 8.dp, bottom = with(density) { bottomHeight.toDp() } + 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("reader_list")
                        .semantics { this[FirstVisibleBlockKey] = listState.firstVisibleItemIndex },
            ) {
                items(count = blocks.size, key = { it }, contentType = { blocks[it].kind }) { index ->
                    BlockItem(blocks[index], env, Modifier.widthIn(max = MAX_TEXT_WIDTH_DP.dp))
                }
                // A session on the last part of the document ends with that part's own marker: it does not finish the document.
                if (part?.last != lastIndex) {
                    item(key = "end", contentType = "end") { EndCard(onFinish = finishDocument, Modifier.widthIn(max = MAX_TEXT_WIDTH_DP.dp)) }
                }
            }
        }

        TopChrome(
            barVisible = barsVisible,
            hide = { hide },
            statusTopPx = statusTop,
            onHeight = { topHeight = it },
            onStripHeight = { stripHeight = it },
            modifier = Modifier.align(Alignment.TopCenter),
            bar = {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column {
                        val search = state.search
                        if (search != null) {
                            ReaderSearchBar(
                                search = search,
                                onQuery = viewModel::setQuery,
                                onPrevious = { viewModel.moveMatch(-1) },
                                onNext = { viewModel.moveMatch(1) },
                                onClose = viewModel::closeSearch,
                            )
                        } else {
                            ReaderTopBar(
                                title = document.title,
                                hasOriginal = document.originalPath != null,
                                hasTimer = state.skim && state.budget != null,
                                onSkimInfo = viewModel::openSkimInfo,
                                timerHidden = state.timerHidden,
                                onBack = onBack,
                                onSearch = viewModel::openSearch,
                                onToc = viewModel::openToc,
                                onOriginal = { viewModel.showOriginal(true) },
                                onToggleTimer = viewModel::toggleTimer,
                                onFinish = finishFromMenu,
                            )
                        }
                        if (state.skim) {
                            SkimBadgeRow(state.skimEvidence, onOpenSources = onOpenSources, onShowWarning = { viewModel.setSkimWarning(true) })
                            if (state.skimWarning) {
                                SkimWarning(
                                    text = state.skimEvidence?.caveat?.ifBlank { null } ?: stringResource(R.string.reader_skim_warning),
                                    onDismiss = { viewModel.setSkimWarning(false) },
                                )
                            }
                        }
                    }
                }
            },
            strip = {
                if (state.skim) {
                    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                        CoverageBar(state.coverage)
                        val budget = state.budget
                        if (budget != null && !state.timerHidden) {
                            val elapsed by viewModel.skimElapsed.collectAsStateWithLifecycle()
                            TimerRow(budget, elapsed, blocks[firstVisible].section, onHide = viewModel::toggleTimer)
                        }
                    }
                }
            },
        )

        BottomChrome(
            toolbarVisible = barsVisible,
            hide = { hide },
            onHeight = { bottomHeight = it },
            onPersistentHeight = { persistentHeight = it },
            modifier = Modifier.align(Alignment.BottomCenter),
            persistent = {
                Column {
                    if (state.audioActive) audioBar { viewModel.showPlayer(true) }
                    ProgressLine(
                        page = blocks[firstVisible].page,
                        percent = progressPercent(lastVisible, blocks.size, part),
                        paged = reader.paged,
                        lastPage = if (spread != null) blocks[lastVisible].page else null,
                    )
                }
            },
            toolbar = {
                ReaderToolbar(
                    skim = state.skim,
                    audioActive = state.audioActive,
                    onSkim = viewModel::toggleSkim,
                    onQuestions = {
                        viewModel.leave()
                        onExit(ReaderExit.QUESTIONS)
                    },
                    onAudio = viewModel::onAudioClicked,
                    onRecall = {
                        viewModel.leave()
                        onExit(ReaderExit.RECALL)
                    },
                    onDisplay = viewModel::openDisplaySheet,
                )
            },
        )

        val notice = state.notice
        val showFollow = state.audioActive && !state.followVoice
        if (notice != null || showFollow) {
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = with(density) { bottomHeight.toDp() } + 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showFollow) FollowVoiceButton(onClick = viewModel::followVoiceAgain)
                if (notice != null) {
                    NoticeLine(
                        stringResource(
                            when (notice) {
                                ReaderNotice.MARK_HINT -> R.string.reader_mark_hint
                                ReaderNotice.NOTHING_TO_READ -> R.string.reader_nothing_to_read
                                ReaderNotice.AUDIO_FAILED -> R.string.reader_audio_failed
                            },
                        ),
                    )
                }
            }
        }

        when (val sheet = state.sheet) {
            ReaderSheet.Display ->
                DisplaySheet(
                    settings = state.settings,
                    onReader = { persist, transform -> viewModel.updateReader(persist, transform) },
                    onTheme = viewModel::updateTheme,
                    onPersist = viewModel::persistSettings,
                    onDismiss = viewModel::closeSheet,
                )
            ReaderSheet.SkimInfo ->
                SkimInfoSheet(
                    evidence = state.skimEvidence,
                    onOpenSources = {
                        viewModel.closeSheet()
                        onOpenSources()
                    },
                    onDismiss = viewModel::closeSheet,
                )
            ReaderSheet.Toc -> {
                val entries = remember(content) { tocEntries(content) }
                TocSheet(
                    entries = entries,
                    currentSection = entries.getOrNull(currentTocEntry(entries, firstVisible))?.section,
                    onJump = { entry -> viewModel.jumpTo(entry.firstBlock) },
                    onDismiss = viewModel::closeSheet,
                )
            }
            is ReaderSheet.NoVoice ->
                NoVoiceSheet(
                    readiness = sheet.readiness,
                    onDocumentLanguage = viewModel::setUnknownDocumentLanguage,
                    evidence = state.listeningEvidence,
                    onOpenSources = {
                        viewModel.closeSheet()
                        onOpenSources()
                    },
                    onChooseVoice = {
                        viewModel.closeSheet()
                        onOpenVoices()
                    },
                    onDismiss = viewModel::closeSheet,
                )
            is ReaderSheet.Questions -> QuestionsSheet(sheet.marks, onDismiss = viewModel::closeSheet)
            null -> Unit
        }

        val originalPath = document.originalPath
        if (state.showOriginal && originalPath != null) {
            OriginalPagesView(
                path = originalPath,
                initialPage = pageOfBlock(content, firstVisible),
                onClose = { viewModel.showOriginal(false) },
                twoPages = reader.twoPages,
            )
        }

        if (state.showPlayer) {
            BackHandler { viewModel.showPlayer(false) }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                audioPlayer { viewModel.showPlayer(false) }
            }
        }
    }
}

private const val NOTICE_MILLIS = 5000L
private const val SKIM_WARNING_MILLIS = 14_000L

/**
 * Watches the finger without taking part: a vertical drag on the text is the person scrolling by hand, so the list stops following the
 * voice, and the bars slide away when the text moves forward and come back when it moves back. Looking at the touches (rather than at
 * the scroll events) keeps the scrolls the screen makes by itself, for the voice or for a search, out of it.
 */
private suspend fun PointerInputScope.watchUserScroll(viewModel: ReaderViewModel, barsThresholdPx: Float) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var travelled = 0f
        var barsTravel = 0f
        var scrolling = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull() ?: break
            val dy = change.positionChange().y
            travelled += dy
            if (!scrolling && abs(travelled) > slop) {
                scrolling = true
                viewModel.onUserScrolled()
            }
            if (scrolling) {
                if (dy * barsTravel < 0f) barsTravel = 0f
                barsTravel += dy
                if (barsTravel < -barsThresholdPx) {
                    viewModel.setBarsVisible(false)
                    barsTravel = 0f
                } else if (barsTravel > barsThresholdPx) {
                    viewModel.setBarsVisible(true)
                    barsTravel = 0f
                }
            }
        } while (event.changes.any { it.pressed })
    }
}

/**
 * The block at the top of the screen, exposed as a semantics property that screen readers do not know. It lets tests and tools read
 * where the list is: the position the list reports to accessibility services is only an estimate in pixels.
 */
internal val FirstVisibleBlockKey = SemanticsPropertyKey<Int>("FirstVisibleBlock")

