package com.pauselet.pauselet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pauselet.core.HistoryTime
import com.pauselet.core.Reminder
import com.pauselet.core.ReminderEngine
import com.pauselet.core.ReminderEvent
import com.pauselet.pauselet.AppModel
import com.pauselet.pauselet.R
import java.time.Instant
import java.time.ZoneId

/** Adherence and recent events over 24 hours, 7 days or 30 days. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(model: AppModel) {
    val state by model.engine.state.collectAsStateWithLifecycle()
    var windowDays by rememberSaveable { mutableIntStateOf(7) }
    var isConfirmingClear by remember { mutableStateOf(false) }
    // Once a minute is all the "when" column needs: a record of what happened,
    // not a stopwatch.
    val now = rememberNow(everyMillis = 60_000)
    val since = HistoryTime.windowStart(windowDays, now, ZoneId.systemDefault())
    val events = remember(state.events, since) {
        state.events.filter { it.date >= since }.sortedByDescending { it.date }
    }
    val adherence = remember(state.events, since) { ReminderEngine.adherence(state.events, since) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("History", Modifier.semantics { heading() }) },
                actions = {
                    TextButton(
                        onClick = { isConfirmingClear = true }, enabled = state.events.isNotEmpty(),
                    ) { Text("Clear") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "window") {
                SegmentedRow(
                    windowDays,
                    listOf(1 to "24 hours", 7 to "7 days", 30 to "30 days"),
                    { windowDays = it },
                    Modifier.widthIn(max = contentWidth),
                )
            }
            if (events.isEmpty()) {
                item(key = "empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                        Glyph(R.drawable.ic_bar_chart, Modifier.size(40.dp), tint = quiet)
                        Text("No activity in this period", color = quiet)
                    }
                }
            } else {
                item(key = "adherence") {
                    val fired = state.reminders.filter { it.id in adherence }
                    if (fired.isNotEmpty()) {
                        Section("Adherence", Modifier.padding(top = 16.dp)) {
                            for (reminder in fired) {
                                AdherenceRow(reminder, adherence.getValue(reminder.id))
                            }
                        }
                    }
                }
                item(key = "recent") {
                    Text(
                        "Recent",
                        Modifier.widthIn(max = contentWidth).fillMaxWidth()
                            .padding(start = 16.dp, top = 24.dp, bottom = 4.dp)
                            .semantics { heading() },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(events.take(200), key = { it.id }) { EventRow(it, now) }
                item(key = "footnote") {
                    Caption(FOOTNOTE, Modifier.widthIn(max = contentWidth).padding(16.dp))
                }
            }
        }
    }

    if (isConfirmingClear) {
        ConfirmDialog(
            title = "Clear all history?",
            text = "This cannot be undone.",
            confirm = "Clear History",
            onDismiss = { isConfirmingClear = false },
            onConfirm = {
                isConfirmingClear = false
                model.change { clearHistory() }
            },
        )
    }
}

private const val FOOTNOTE =
    "Pauselet itself runs at every reminder, open or not, so nothing here is guessed. One you " +
        "never answered shows only as Fired. One that fell due while the phone was off, or that " +
        "quiet hours skipped, shows as Missed."

@Composable
private fun EventRow(event: ReminderEvent, now: Instant) = Row(
    Modifier.widthIn(max = contentWidth).fillMaxWidth().heightIn(min = 44.dp)
        .semantics(mergeDescendants = true) {}
        .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(event.reminderTitle, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Text(event.outcome.displayName, style = MaterialTheme.typography.bodySmall, color = quiet)
    Text(
        HistoryTime.label(event.date, now),
        // The abbreviation never hides when something actually happened.
        Modifier.widthIn(min = 84.dp)
            .semantics { contentDescription = HistoryTime.exact(event.date) },
        style = MaterialTheme.typography.bodySmall,
        color = quiet,
        textAlign = TextAlign.End,
    )
}

@Composable
private fun AdherenceRow(reminder: Reminder, adherence: Double) {
    val percent = (adherence * 100).toInt()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 6.dp)
            .clearAndSetSemantics {
                contentDescription = "${reminder.title}, $percent percent completed"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Symbol(reminder.symbolName, tint = Tint.of(reminder.priority))
        Text(reminder.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { adherence.toFloat() }, modifier = Modifier.width(90.dp))
        Text(
            "$percent%", Modifier.widthIn(min = 44.dp),
            style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End,
        )
    }
}
