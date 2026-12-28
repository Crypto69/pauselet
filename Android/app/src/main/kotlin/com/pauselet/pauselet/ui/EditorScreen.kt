package com.pauselet.pauselet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pauselet.core.EditorCatalog
import com.pauselet.core.Priority
import com.pauselet.core.Schedule
import com.pauselet.core.Settings
import com.pauselet.core.Takeover
import com.pauselet.core.TakeoverDismissal
import com.pauselet.pauselet.AppModel
import com.pauselet.pauselet.R
import com.pauselet.pauselet.delivery.SoundRoute
import com.pauselet.pauselet.delivery.Sounds
import java.util.UUID

val sentences = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)

/**
 * The one thing Android cannot promise, for the locked caption's last
 * sentence: Home always works, so the takeover follows the user as a
 * notification instead of holding the phone.
 */
private const val LOCKED_EXIT =
    "Leaving is always possible; Pauselet keeps the reminder as a notification until the timer ends."

/** Creates a reminder, or edits the one with [reminderId]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(model: AppModel, reminderId: UUID?, onClose: () -> Unit) {
    val state by model.engine.state.collectAsStateWithLifecycle()
    val existing = remember(reminderId) { reminderId?.let(model.engine::reminder) }
    val original = remember(reminderId) { EditorDraft.of(existing) }
    var draft by rememberSaveable(reminderId) { mutableStateOf(original) }
    var isImporting by rememberSaveable { mutableStateOf(false) }
    var isConfirmingDiscard by remember { mutableStateOf(false) }

    fun save() {
        if (!draft.isValid) return
        val reminder = draft.composed(existing)
        // Keeps whatever the engine stamped while the editor was open.
        model.change { if (existing == null) add(reminder) else applyEdits(reminder) }
        onClose()
    }

    fun close() {
        if (draft == original) onClose() else isConfirmingDiscard = true
    }

    if (isImporting) {
        ImportScreen(
            model.ai,
            onClose = { isImporting = false },
            onAdd = {
                draft = draft.withImported(it)
                isImporting = false
            },
        )
        return
    }

    BackHandler(onBack = ::close)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (existing == null) "New Reminder" else "Edit Reminder",
                        Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = ::close, modifier = Modifier.testTag("editorCancel")) {
                        Glyph(R.drawable.ic_close, description = "Cancel")
                    }
                },
                actions = {
                    TextButton(
                        onClick = ::save, enabled = draft.isValid,
                        modifier = Modifier.testTag("editorSave"),
                    ) { Text(if (existing == null) "Add" else "Save") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicsSection(draft) { draft = it }
            if (draft.type == ReminderType.EXERCISE) {
                ExerciseListSection(
                    draft.exercises, draft.restBetweenExercisesSeconds,
                    onExercises = { draft = draft.copy(exercises = it) },
                    onRest = { draft = draft.copy(restBetweenExercisesSeconds = it) },
                    onImport = { isImporting = true },
                )
            }
            ScheduleSection(draft, state.settings) { draft = it }
            ImportanceSection(draft, model::previewSound) { draft = it }
            // Only the tiers that show a thing are asked about it.
            if (draft.effectivePriority == Priority.SUBTLE) {
                OnScreenTimeSection(draft) { draft = it }
            }
            if (draft.effectivePriority == Priority.CRITICAL) {
                ActivityTimerSection(draft) { draft = it }
                WarningSection(draft, model::previewSound) { draft = it }
            }
            Section(
                title = null,
                footer = "Preview shows the reminder without touching its schedule or history.",
            ) {
                ActionRow(
                    "Preview", R.drawable.ic_visibility,
                    { model.preview(draft.composed(existing)) }, Modifier.testTag("editorPreview"),
                )
            }
        }
    }

    if (isConfirmingDiscard) {
        ConfirmDialog(
            title = "Discard changes?",
            text = null,
            confirm = "Discard",
            dismiss = "Keep editing",
            onDismiss = { isConfirmingDiscard = false },
            onConfirm = onClose,
        )
    }
}

private typealias Edit = (EditorDraft) -> Unit

@Composable
private fun BasicsSection(draft: EditorDraft, edit: Edit) = Section(
    title = null,
    footer = "Lists the exercises to work through. Exercise reminders are always Critical."
        .takeIf { draft.type == ReminderType.EXERCISE },
) {
    SegmentedRow(
        draft.type, ReminderType.entries.map { it to it.title }, { edit(draft.withType(it)) },
        Modifier.testTag("editorType"),
    )
    OutlinedTextField(
        draft.title, { edit(draft.copy(title = it)) },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("editorTitle"),
        label = { Text("Title") }, singleLine = true, keyboardOptions = sentences,
    )
    OutlinedTextField(
        draft.message, { edit(draft.copy(message = it)) },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("editorMessage"),
        label = { Text("Message") }, minLines = 2, maxLines = 4, keyboardOptions = sentences,
    )
    SymbolPicker(draft.symbolName) { edit(draft.copy(symbolName = it)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SymbolPicker(selected: String, onSelect: (String) -> Unit) = Column(
    Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    Caption("Icon")
    val symbols = remember(selected) { EditorDraft.symbols(selected) }
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (symbol in symbols) {
            val isSelected = symbol == selected
            Box(
                Modifier.size(48.dp).clip(MaterialTheme.shapes.small)
                    .background(
                        if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                    )
                    .selectable(isSelected, role = Role.RadioButton) { onSelect(symbol) }
                    .semantics { contentDescription = SymbolMap.spokenName(symbol) },
                contentAlignment = Alignment.Center,
            ) {
                Symbol(
                    symbol,
                    tint = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}

@Composable
private fun ScheduleSection(draft: EditorDraft, settings: Settings, edit: Edit) =
    Section("Schedule") {
        SegmentedRow(
            draft.scheduleKind, ScheduleKind.entries.map { it to it.title },
            { edit(draft.copy(scheduleKind = it)) },
        )
        val time = TimeOfDay(draft.timeMinutes)
        val onTime = { it: TimeOfDay -> edit(draft.copy(timeMinutes = it.minutes)) }
        val onDays = { it: Set<Int> -> edit(draft.copy(weekdays = it)) }
        when (draft.scheduleKind) {
            ScheduleKind.INTERVAL -> {
                IntervalPicker(draft.intervalMinutes) { edit(draft.copy(intervalMinutes = it)) }
                SwitchRow(
                    "Start at a set time", draft.hasStartTime,
                    { edit(draft.copy(hasStartTime = it)) },
                    Modifier.testTag("editorStartAtSetTime"),
                )
                if (draft.hasStartTime) {
                    TimeRow("From", time, onTime)
                    SwitchRow(
                        "End at a set time", draft.hasEndTime,
                        { edit(draft.copy(hasEndTime = it)) },
                    )
                    if (draft.hasEndTime) {
                        TimeRow("Until", TimeOfDay(draft.endTimeMinutes), {
                            edit(draft.copy(endTimeMinutes = it.minutes))
                        })
                    }
                    WeekdayPicker(draft.weekdays, onDays)
                    if (draft.endIsBeforeStart) {
                        Notice(
                            "The end time must be after the start time.", R.drawable.ic_error,
                            MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            ScheduleKind.DAILY -> {
                TimeRow("At", time, onTime)
                StepperRow(
                    if (draft.dayInterval == 1) "Every day" else "Every ${draft.dayInterval} days",
                    draft.dayInterval, 1..30, { edit(draft.copy(dayInterval = it)) },
                    spokenName = "days between",
                )
            }
            ScheduleKind.WEEKLY -> {
                TimeRow("At", time, onTime)
                WeekdayPicker(draft.weekdays, onDays)
            }
        }
        Caption(draft.schedule.summary, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        draft.quietHoursWarning(settings)?.let {
            Notice(it, R.drawable.ic_bedtime_off, Tint.caution)
        }
    }

/**
 * Common intervals as presets, with Custom as a choice of its own: inferring
 * it from the value would make it unreachable from a preset.
 */
@Composable
private fun IntervalPicker(minutes: Int, onChange: (Int) -> Unit) {
    var isCustom by rememberSaveable {
        mutableStateOf(minutes !in EditorCatalog.intervalPresets)
    }
    ChoiceRow<Int?>(
        "Every", minutes.takeIf { !isCustom },
        EditorCatalog.intervalPresets.map { it to Schedule.humanDuration(it) } + (null to "Custom"),
        { choice ->
            isCustom = choice == null
            choice?.let(onChange)
        },
    )
    if (isCustom) {
        StepperRow(
            "Minutes", minutes, 1..1440, onChange, step = 5, isTyped = true,
            spokenName = "minutes between",
        )
    }
}

@Composable
private fun WeekdayPicker(selected: Set<Int>, onChange: (Set<Int>) -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    for (day in EditorCatalog.weekdays) {
        val isOn = day.number in selected
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                .background(
                    if (isOn) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                )
                .toggleable(isOn, role = Role.Checkbox) {
                    onChange(if (it) selected + day.number else selected - day.number)
                }
                .semantics { contentDescription = day.name },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                day.label, style = MaterialTheme.typography.labelLarge,
                color = if (isOn) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

/** What a tier does on a phone, said where it is chosen. */
fun explanation(priority: Priority): String = when (priority) {
    Priority.SUBTLE -> "Silent. Straight to the notification list; a quiet card in-app."
    Priority.NORMAL -> "Standard notification, no sound."
    Priority.IMPORTANT -> "Notification with sound that stays until you deal with it."
    Priority.CRITICAL ->
        "A real alarm: full screen, rings even on Silent, stays until acknowledged."
}

private sealed interface SoundChoice {
    data object Default : SoundChoice
    data object None : SoundChoice
    data class Named(val name: String) : SoundChoice
}

@Composable
private fun ImportanceSection(draft: EditorDraft, play: (String, SoundRoute) -> Unit, edit: Edit) =
    Section("Importance") {
        if (draft.type == ReminderType.EXERCISE) {
            TierText(
                Priority.CRITICAL,
                "Exercise reminders always take over the screen, so the list is in front of you " +
                    "while you work through it.",
                Modifier.semantics(mergeDescendants = true) {},
            ) { Glyph(R.drawable.ic_lock_fill, Modifier.size(20.dp)) }
        } else {
            Column(Modifier.selectableGroup()) {
                for (level in Priority.entries) {
                    TierText(
                        level, explanation(level),
                        Modifier.selectable(draft.priority == level, role = Role.RadioButton) {
                            edit(draft.copy(priority = level))
                        }.testTag("tier-${level.rawValue}"),
                    ) { RadioButton(draft.priority == level, onClick = null) }
                }
            }
        }
        if (draft.effectivePriority >= Priority.IMPORTANT) {
            val selected = when {
                draft.isSilent -> SoundChoice.None
                draft.soundName == null -> SoundChoice.Default
                else -> SoundChoice.Named(draft.soundName)
            }
            ChoiceRow(
                "Sound", selected,
                listOf<Pair<SoundChoice, String>>(
                    SoundChoice.Default to "Default", SoundChoice.None to "None",
                ) + Sounds.available.map { SoundChoice.Named(it) to it },
                { choice ->
                    val name = (choice as? SoundChoice.Named)?.name
                    edit(draft.copy(isSilent = choice == SoundChoice.None, soundName = name))
                    name?.let { play(it, SoundRoute.POLITE) }
                },
                Modifier.testTag("editorSound"),
            )
            if (draft.isSilent) {
                Caption(
                    if (draft.effectivePriority == Priority.CRITICAL) {
                        "No sound and no vibration, on the takeover or the lock screen."
                    } else {
                        "No sound and no vibration."
                    },
                    Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }

@Composable
private fun TierText(
    priority: Priority, text: String, modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) = Row(
    modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
) {
    Symbol(priority.symbolName, tint = Tint.of(priority))
    Column(Modifier.weight(1f)) {
        Text(priority.displayName, style = MaterialTheme.typography.bodyLarge)
        Caption(text)
    }
    trailing()
}

@Composable
private fun OnScreenTimeSection(draft: EditorDraft, edit: Edit) = Section("On-screen Time") {
    SwitchRow(
        "Use a custom display time", draft.usesCustomDisplaySeconds,
        { edit(draft.copy(usesCustomDisplaySeconds = it)) },
        help = "How long this card stays on screen before fading, when it appears inside the app. " +
            "Turn on and increase it if the message is long, or if you need longer to read it.",
    )
    if (draft.usesCustomDisplaySeconds) {
        StepperRow(
            "Stay on screen for ${draft.displaySeconds}s", draft.displaySeconds, 2..120,
            { edit(draft.copy(displaySeconds = it)) }, spokenName = "time on screen",
        )
    }
}

@Composable
private fun ActivityTimerSection(draft: EditorDraft, edit: Edit) = Section("Activity Timer") {
    SwitchRow(
        "Run a countdown", draft.hasActivityDuration,
        { edit(draft.copy(hasActivityDuration = it)) }, Modifier.testTag("editorCountdown"),
        help = "Shows a timer on the full-screen takeover for activities with a set length, such " +
            "as tilting back for five minutes.",
    )
    if (!draft.hasActivityDuration) return@Section
    StepperRow(
        "For ${draft.activityMinutes} min", draft.activityMinutes, 1..120,
        { edit(draft.copy(activityMinutes = it)) }, spokenName = "countdown length",
    )
    SwitchRow(
        "Finish automatically", draft.autoFinish, { edit(draft.copy(autoFinish = it)) },
        Modifier.testTag("editorAutoFinish"),
        help = "Closes the takeover by itself when the countdown reaches zero, as if you had " +
            "tapped Done — unless an exercise is being coached, when it waits for you.",
    )
    ChoiceRow(
        "Can be dismissed", draft.dismissal, TakeoverDismissal.entries.map { it to it.title },
        { edit(draft.copy(dismissal = it)) }, Modifier.testTag("editorDismissal"),
    )
    Caption(draft.dismissal.caption(LOCKED_EXIT), Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun WarningSection(draft: EditorDraft, play: (String, SoundRoute) -> Unit, edit: Edit) =
    Section(
        "Warning",
        footer = "A notification that clears itself when the takeover arrives.",
    ) {
        WarningRows(draft, play, edit)
    }

@Composable
private fun ColumnScope.WarningRows(
    draft: EditorDraft, play: (String, SoundRoute) -> Unit, edit: Edit,
) {
    SwitchRow(
        "Warn me before it takes over", draft.hasWarning, { edit(draft.copy(hasWarning = it)) },
        Modifier.testTag("editorWarning"),
        help = "Sends a notification a set time before the full-screen takeover, so it never " +
            "arrives unannounced.",
    )
    if (!draft.hasWarning) return
    StepperRow(
        if (draft.warningMinutes == 1) "Minute before" else "Minutes before",
        draft.warningMinutes, Takeover.warningMinutesRange,
        { edit(draft.copy(warningMinutes = it)) }, isTyped = true, spokenName = "Minutes before",
    )
    SwitchRow(
        "Play a sound", draft.warningPlaysSound, { edit(draft.copy(warningPlaysSound = it)) },
        Modifier.testTag("editorWarningSound"),
        help = "Turn off for a quiet heads-up. The takeover itself still plays its sound.",
    )
    if (draft.warningPlaysSound) {
        ChoiceRow(
            "Warning sound", draft.warningSoundName,
            listOf<Pair<String?, String>>(null to "Default") + Sounds.available.map { it to it },
            { name ->
                edit(draft.copy(warningSoundName = name))
                name?.let { play(it, SoundRoute.POLITE) }
            },
            Modifier.testTag("editorWarningSoundName"),
        )
    }
    if (draft.warningOutlastsInterval) {
        Notice(
            "That is as long as the repeat interval, so there is no time to warn before each " +
                "takeover.",
            R.drawable.ic_warning, Tint.caution,
        )
    }
}
