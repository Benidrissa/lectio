package io.github.benidrissa.lectio.app.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Style
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.benidrissa.lectio.app.R
import io.github.benidrissa.lectio.model.ReviewRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

private class Tab(val route: String, val label: Int, val selected: ImageVector, val unselected: ImageVector)

private val tabs =
    listOf(
        Tab(Routes.FEED, R.string.app_tab_feed, Icons.Filled.Bolt, Icons.Outlined.Bolt),
        Tab(Routes.LIBRARY, R.string.app_tab_library, Icons.AutoMirrored.Filled.LibraryBooks, Icons.AutoMirrored.Outlined.LibraryBooks),
        Tab(Routes.REVIEWS, R.string.app_tab_reviews, Icons.Filled.Style, Icons.Outlined.Style),
        Tab(Routes.PROGRESS, R.string.app_tab_progress, Icons.Filled.Insights, Icons.Outlined.Insights),
        Tab(Routes.SETTINGS, R.string.app_tab_settings, Icons.Filled.Settings, Icons.Outlined.Settings),
    )

/** Test tag of the bottom bar item of the tab with this route: `tab_library`, `tab_reviews`... */
internal fun tabTag(route: String) = "tab_$route"

/**
 * The bottom navigation: five tabs with icon and label, and the number of cards due on the Reviews tab. The colours come from the
 * theme's own roles (never fixed black or white), chosen so that the selected tab and the others stay readable in light, dark and sepia.
 */
@Composable
internal fun LectioBottomBar(currentRoute: String?, dueCards: Int, onSelect: (route: String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surface, contentColor = colors.onSurface, tonalElevation = 0.dp) {
            for (tab in tabs) {
                val label = stringResource(tab.label)
                val selected = currentRoute == tab.route
                val showBadge = tab.route == Routes.REVIEWS && dueCards > 0
                val badgeDescription = if (showBadge) pluralStringResource(R.plurals.app_tab_reviews_due, dueCards, dueCards) else ""
                NavigationBarItem(
                    selected = selected,
                    onClick = { if (!selected) onSelect(tab.route) },
                    modifier = Modifier.testTag(tabTag(tab.route)),
                    icon = {
                        BadgedBox(
                            badge = {
                                if (showBadge) {
                                    // The primary colour, not the error red: a card to review is not an alarm.
                                    Badge(containerColor = colors.primary, contentColor = colors.onPrimary) {
                                        Text(
                                            text = if (dueCards > 99) "99+" else dueCards.toString(),
                                            modifier = Modifier.semantics { contentDescription = badgeDescription },
                                        )
                                    }
                                }
                            },
                        ) {
                            Icon(imageVector = if (selected) tab.selected else tab.unselected, contentDescription = null)
                        }
                    },
                    // One line that shrinks to fit its fifth of the bar (« Bibliothèque » at 360 dp) instead of being cut.
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 12.sp)) },
                    alwaysShowLabel = true,
                    colors =
                        NavigationBarItemDefaults.colors(
                            selectedIconColor = colors.onSecondaryContainer,
                            selectedTextColor = colors.onSurface,
                            indicatorColor = colors.secondaryContainer,
                            unselectedIconColor = colors.onSurfaceVariant,
                            unselectedTextColor = colors.onSurfaceVariant,
                        ),
                )
            }
        }
    }
}

/** How many cards are due at each change of the deck (the clock is read each time, so a card that falls due is counted). */
internal fun dueCountFlow(reviews: ReviewRepository, clock: () -> Long = System::currentTimeMillis): Flow<Int> =
    reviews.observeAll().map { cards ->
        val now = clock()
        cards.count { it.dueAt <= now }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

/** The number of cards due now, for the badge. Counted again each time the app comes back to the front. */
@Composable
internal fun rememberDueCount(reviews: ReviewRepository): State<Int> {
    var comebacks by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { comebacks++ }
    val flow = remember(reviews, comebacks) { dueCountFlow(reviews) }
    return flow.collectAsStateWithLifecycle(initialValue = 0)
}
