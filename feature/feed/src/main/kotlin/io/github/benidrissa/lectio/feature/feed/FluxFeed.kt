package io.github.benidrissa.lectio.feature.feed

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier

/**
 * The cards of the run and, as the last page, the recap, in a vertical pager. The view model is the one source of truth: the page
 * that should be on screen is [FluxState.index] (or the recap page), the pager follows it, and a swipe that settles on the next
 * page tells the view model to move on. The finger can scroll only when the current card is answered or passed; a swipe back is
 * undone.
 */
@Composable
internal fun FluxFeed(state: FluxState, vm: FluxViewModel, modifier: Modifier = Modifier) {
    val pageCount = state.cards.size + 1
    val target = (if (state.screen == FluxScreenKind.RECAP) state.cards.size else state.index).coerceIn(0, pageCount - 1)
    val pager = rememberPagerState(initialPage = target) { pageCount }
    val latestTarget by rememberUpdatedState(target)
    val phase = state.current?.phase
    val unlocked = phase == CardPhase.ANSWERED || phase == CardPhase.SKIPPED

    LaunchedEffect(target) {
        when {
            pager.currentPage == target -> Unit
            // A new run starts again at the first page: no long ride back through the old cards.
            target < pager.currentPage -> pager.scrollToPage(target)
            else -> pager.animateScrollToPage(target)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { page ->
            when {
                page > latestTarget -> vm.next()
                page < latestTarget -> pager.animateScrollToPage(latestTarget)
            }
        }
    }

    VerticalPager(state = pager, modifier = modifier, userScrollEnabled = unlocked) { page ->
        val card = state.cards.getOrNull(page)
        val recap = state.recap
        when {
            card != null -> CardPage(card, state, vm)
            recap != null -> RecapPage(state, recap, vm)
            else -> Box(Modifier)
        }
    }
}
