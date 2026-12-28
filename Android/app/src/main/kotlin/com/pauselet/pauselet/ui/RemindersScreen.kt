package com.pauselet.pauselet.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pauselet.core.Reminder
import com.pauselet.core.ReminderEngine
import com.pauselet.core.Scheduler
import com.pauselet.pauselet.AppModel
import com.pauselet.pauselet.R
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** A reminder with the moment it is next obliged to fire. */
data class ReminderEntry(val reminder: Reminder, val next: Instant?)

/**
 * Ordered by the pending fire, which does not depend on "now", so the order
 * only changes when the engine's state does. Reminders with nothing pending
 * come last, by title.
 */
fun sortedEntries(reminders: List<Reminder>, zone: ZoneId): List<ReminderEntry> = reminders
    .map { ReminderEntry(it, Scheduler.pendingFireDate(it, zone)) }
    .sortedWith(
        compareBy<ReminderEntry, Instant?>(nullsLast()) { it.next }.thenBy { it.reminder.title },
    )

/** A copy under a new name that starts counting from now. */
fun Reminder.duplicated(): Reminder = copy(
    id = UUID.randomUUID(), title = "$title copy",
    lastFiredAt = null, lastAcknowledgedAt = null, snoozedUntil = null,
)

/**
 * The everyday surface: see what is coming, mark something done, pause for a
 * while.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindersScreen(model: AppModel, onAdd: () -> Unit, onEdit: (UUID) -> Unit) {
    val state by model.engine.state.collectAsStateWithLifecycle()
    // Asked again as time goes by, because the phone may have changed time zone.
    val zone = rememberNow(everyMillis = 60_000).let { ZoneId.systemDefault() }
    val entries = remember(state.reminders, zone) { sortedEntries(state.reminders, zone) }
    var pendingDeletion by remember { mutableStateOf<Reminder?>(null) }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("Pauselet", Modifier.semantics { heading() }) },
                actions = { PauseMenu(state, model) },
                scrollBehavior = scroll,
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd, modifier = Modifier.testTag("addReminder")) {
                Glyph(R.drawable.ic_add, description = "Add Reminder")
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            // Room to scroll the last row clear of the add button.
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "next") { NextUpHeader(state) }
            if (entries.isEmpty()) item(key = "empty") { EmptyList() }
            items(entries, key = { it.reminder.id }) { entry ->
                val id = entry.reminder.id
                ReminderRow(
                    entry,
                    isPaused = { Scheduler.isPaused(state.settings, it) },
                    onDone = { model.markDone(id) },
                    onEdit = { onEdit(id) },
                    onDuplicate = { model.change { add(entry.reminder.duplicated()) } },
                    onDelete = { pendingDeletion = entry.reminder },
                    onEnabled = { enabled -> model.change { setEnabled(enabled, id) } },
                    modifier = Modifier.animateItem(),
                )
            }
            if (entries.isNotEmpty()) {
                item(key = "count") {
                    Caption(
                        "${state.reminders.count { it.isEnabled }} active",
                        Modifier.widthIn(max = contentWidth).fillMaxWidth()
                            .padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }

    // A confirmation step, because deleting a reminder silently loses it.
    pendingDeletion?.let { reminder ->
        ConfirmDialog(
            title = "Delete ${reminder.title}?",
            text = "This cannot be undone.",
            confirm = "Delete",
            onDismiss = { pendingDeletion = null },
            onConfirm = {
                pendingDeletion = null
                model.change { delete(reminder.id) }
            },
        )
    }
}

@Composable
private fun EmptyList() = Column(
    Modifier.fillMaxWidth().padding(vertical = 40.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    Glyph(
        R.drawable.ic_notifications_off, Modifier.size(40.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("No reminders yet", style = MaterialTheme.typography.titleMedium)
    Text("Tap + to add one.", color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** "Next up" with a live countdown, or the pause. */
@Composable
private fun NextUpHeader(state: ReminderEngine.State) {
    val now = rememberNow()
    val isPaused = Scheduler.isPaused(state.settings, now)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.widthIn(max = contentWidth).fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (isPaused) "Paused" else "Next up",
                    style = MaterialTheme.typography.labelMedium,
                )
                val next = state.nextUp
                if (isPaused) {
                    val until = state.settings.pausedUntil
                    Headline(
                        if (until == null) {
                            "All reminders"
                        } else {
                            "Resumes in ${Scheduler.countdownText(now, until)}"
                        },
                    )
                } else if (next != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Symbol(
                            next.reminder.symbolName, Modifier.size(20.dp),
                            tint = Tint.of(next.reminder.priority),
                        )
                        Headline(
                            "${next.reminder.title} · ${Scheduler.countdownText(now, next.date)}",
                        )
                    }
                } else {
                    Headline("Nothing scheduled")
                }
            }
            if (isPaused) {
                Glyph(R.drawable.ic_pause_circle_fill, Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun Headline(text: String) =
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)

/** 30 minutes, 1 hour, 2 hours, or until resumed. */
@Composable
private fun PauseMenu(state: ReminderEngine.State, model: AppModel) {
    var isOpen by remember { mutableStateOf(false) }
    val isPaused = Scheduler.isPaused(state.settings, rememberNow())
    fun choose(action: ReminderEngine.() -> Unit) {
        isOpen = false
        model.change(action)
    }
    Box {
        IconButton(onClick = { isOpen = true }, modifier = Modifier.testTag("pauseMenu")) {
            if (isPaused) {
                Glyph(R.drawable.ic_play_circle, description = "Resume")
            } else {
                Glyph(R.drawable.ic_pause_circle, description = "Pause")
            }
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            if (isPaused) {
                DropdownMenuItem(
                    text = { Text("Resume") },
                    leadingIcon = { Glyph(R.drawable.ic_play_circle) },
                    onClick = { choose { resume() } },
                )
            } else {
                for ((title, minutes) in listOf("30 minutes" to 30, "1 hour" to 60, "2 hours" to 120)) {
                    DropdownMenuItem(
                        text = { Text("Pause for $title") },
                        onClick = { choose { pause(minutes) } },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Pause until resumed") },
                    onClick = { choose { setPaused(true) } },
                )
            }
        }
    }
}

/**
 * Icon, title, tier and schedule, countdown, and the switch. Swipe right for
 * Done, left for Edit and Delete; hold for a menu with all of them, which is
 * also how a screen reader and a switch reach them.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReminderRow(
    entry: ReminderEntry,
    isPaused: (Instant) -> Boolean,
    onDone: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reminder = entry.reminder
    val next = entry.next
    val now = rememberNow()
    val isOverdue = next != null && reminder.isEnabled && next <= now && !isPaused(now)
    val countdown = when {
        !reminder.isEnabled || next == null -> null
        isOverdue -> "due"
        else -> Scheduler.countdownText(now, next)
    }
    var isMenuOpen by remember { mutableStateOf(false) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant

    SwipeRow(
        onDone = onDone.takeIf { reminder.isEnabled },
        onEdit = onEdit,
        onDelete = onDelete,
        modifier = modifier.widthIn(max = contentWidth).fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .heightIn(min = 72.dp)
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f)
                    .heightIn(min = 72.dp)
                    .combinedClickable(
                        onClickLabel = "edit",
                        onClick = onEdit,
                        onLongClickLabel = "show actions",
                        onLongClick = { isMenuOpen = true },
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = spokenRow(reminder, countdown, isOverdue)
                        customActions = buildList {
                            if (reminder.isEnabled) add(action("Done", onDone))
                            add(action("Duplicate", onDuplicate))
                            add(action("Delete", onDelete))
                        }
                    }
                    .testTag("reminder-${reminder.title}")
                    .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Symbol(
                    reminder.symbolName, Modifier.size(26.dp),
                    tint = if (reminder.isEnabled) Tint.of(reminder.priority) else quiet,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        reminder.title,
                        Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = if (reminder.isEnabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            quiet
                        },
                    )
                    Row(
                        Modifier.clearAndSetSemantics {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PriorityDot(reminder.priority)
                        Text(
                            reminder.scheduleLine,
                            style = MaterialTheme.typography.bodyMedium, color = quiet,
                        )
                    }
                }
                if (countdown != null) {
                    Text(
                        countdown,
                        Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isOverdue) Tint.caution else quiet,
                    )
                }
            }
            Switch(
                reminder.isEnabled, onEnabled,
                Modifier.semantics { contentDescription = "${reminder.title} on" },
            )
            DropdownMenu(expanded = isMenuOpen, onDismissRequest = { isMenuOpen = false }) {
                @Composable
                fun entry(title: String, icon: Int, onClick: () -> Unit) = DropdownMenuItem(
                    text = { Text(title) },
                    leadingIcon = { Glyph(icon) },
                    onClick = {
                        isMenuOpen = false
                        onClick()
                    },
                )
                if (reminder.isEnabled) entry("Done", R.drawable.ic_check_circle, onDone)
                entry("Edit", R.drawable.ic_edit, onEdit)
                entry("Duplicate", R.drawable.ic_content_copy, onDuplicate)
                HorizontalDivider()
                entry("Delete", R.drawable.ic_delete, onDelete)
            }
        }
    }
}

private fun action(label: String, onClick: () -> Unit) = CustomAccessibilityAction(label) {
    onClick()
    true
}

private fun spokenRow(reminder: Reminder, countdown: String?, isOverdue: Boolean): String =
    listOfNotNull(
        reminder.title, reminder.priority.displayName, reminder.scheduleLine,
        when {
            !reminder.isEnabled -> "off"
            isOverdue -> "due now"
            countdown != null -> "in $countdown"
            else -> null
        },
    ).joinToString(", ")
