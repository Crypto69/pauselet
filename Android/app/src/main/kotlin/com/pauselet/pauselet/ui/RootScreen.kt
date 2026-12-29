package com.pauselet.pauselet.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pauselet.pauselet.AppModel
import com.pauselet.pauselet.R
import com.pauselet.pauselet.SubtleCard
import com.pauselet.pauselet.coach.SpeechCoach
import java.util.UUID

enum class Tab(
    val title: String, @DrawableRes val icon: Int, @DrawableRes val selectedIcon: Int,
) {
    REMINDERS("Reminders", R.drawable.ic_notifications_unread, R.drawable.ic_notifications_unread_fill),
    HISTORY("History", R.drawable.ic_bar_chart, R.drawable.ic_bar_chart_fill),
    SETTINGS("Settings", R.drawable.ic_settings, R.drawable.ic_settings_fill),
    ABOUT("About", R.drawable.ic_info, R.drawable.ic_info_fill),
}

/** What the editor is open on: a new reminder, or the one with this id. */
private const val NEW_REMINDER = "new"

/**
 * The four tabs, the editor over them, and the subtle card over everything.
 * The tabs sit along the bottom of a phone and down the side of a tablet.
 */
@Composable
fun RootScreen(model: AppModel, speech: SpeechCoach) {
    var tab by rememberSaveable { mutableStateOf(Tab.REMINDERS) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val surfaces by model.surfaces.collectAsStateWithLifecycle()
    val tabs = rememberSaveableStateHolder()

    Box(Modifier.fillMaxSize()) {
        val open = editing
        if (open != null) {
            val id = open.takeIf { it != NEW_REMINDER }?.let(UUID::fromString)
            EditorScreen(model, reminderId = id, onClose = { editing = null })
        } else {
            NavigationSuiteScaffold(
                navigationSuiteItems = {
                    for (entry in Tab.entries) {
                        item(
                            selected = tab == entry,
                            onClick = { tab = entry },
                            icon = { Glyph(if (tab == entry) entry.selectedIcon else entry.icon) },
                            label = { TabLabel(entry.title) },
                        )
                    }
                },
            ) {
                tabs.SaveableStateProvider(tab) {
                    when (tab) {
                        Tab.REMINDERS -> RemindersScreen(
                            model,
                            onAdd = { editing = NEW_REMINDER },
                            onEdit = { editing = it.toString() },
                        )
                        Tab.HISTORY -> HistoryScreen(model)
                        Tab.SETTINGS -> SettingsScreen(model, speech)
                        Tab.ABOUT -> AboutScreen()
                    }
                }
            }
        }
        SubtleCardOverlay(
            surfaces.subtleCard, model::answerSubtle, Modifier.align(Alignment.TopCenter),
        )
    }
}

/** Four labels share the width of a phone, so these stop growing sooner than the rest. */
@Composable
private fun TabLabel(title: String) {
    val density = LocalDensity.current
    val limited = Density(density.density, density.fontScale.coerceAtMost(1.3f))
    CompositionLocalProvider(LocalDensity provides limited) { Text(title, maxLines = 1) }
}

@Composable
private fun SubtleCardOverlay(
    card: SubtleCard?, onAnswer: (SubtleCard, Boolean) -> Unit, modifier: Modifier,
) {
    // Kept while it slides away, when there is no longer a card to draw.
    var last by remember { mutableStateOf(card) }
    if (card != null) last = card
    AnimatedVisibility(
        visible = card != null,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier.safeDrawingPadding(),
    ) {
        last?.let { shown -> SubtleCardView(shown) { completed -> onAnswer(shown, completed) } }
    }
}
