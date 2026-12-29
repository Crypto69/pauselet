package com.pauselet.pauselet.ui

import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pauselet.core.Priority
import com.pauselet.pauselet.R
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** Lines of settings are easier to read when they do not span a whole tablet. */
val contentWidth = 680.dp

/** The current moment, refreshed on whole multiples of [everyMillis] while on screen. */
@Composable
fun rememberNow(everyMillis: Long = 1_000): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), everyMillis, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = Instant.now()
                delay(everyMillis - System.currentTimeMillis() % everyMillis)
            }
        }
    }
    return now
}

/** A titled group of rows. */
@Composable
fun Section(
    title: String?,
    modifier: Modifier = Modifier,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.widthIn(max = contentWidth).fillMaxWidth()) {
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
            )
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                content = content,
            )
        }
        if (footer != null) {
            Caption(footer, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        }
    }
}

private val rowPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)

@Composable
fun Caption(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** A line of small print with an icon: a caution, an error, a success. */
@Composable
fun Notice(
    text: String,
    @DrawableRes icon: Int,
    color: Color,
    modifier: Modifier = Modifier,
) = Row(
    modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Glyph(icon, Modifier.size(18.dp), tint = color)
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}

/**
 * A circled "i" that explains a setting when tapped. A real button with an
 * explanation that stays until dismissed, so it works with a switch, a
 * keyboard and TalkBack as well as with a finger.
 */
@Composable
fun HelpBadge(title: String, text: String) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { isOpen = true }) {
        Glyph(
            R.drawable.ic_info, Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            description = "Help: $title",
        )
    }
    if (isOpen) {
        AlertDialog(
            onDismissRequest = { isOpen = false },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { isOpen = false }) { Text("OK") } },
        )
    }
}

/** A switch with its label. The whole row is the target, not just the switch. */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    help: String? = null,
) = Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Row(
        Modifier.weight(1f)
            .heightIn(min = 56.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(rowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, onCheckedChange = null)
    }
    if (help != null) HelpBadge(title, help)
}

/** A whole number with buttons either side, and optionally typed as well. */
@Composable
fun StepperRow(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    step: Int = 1,
    help: String? = null,
    /** What the buttons change, for a screen reader; [label] unless given. */
    spokenName: String = label,
    isTyped: Boolean = false,
) = Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp).padding(rowPadding),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    if (help != null) HelpBadge(spokenName, help)
    StepButton(R.drawable.ic_remove, "Decrease $spokenName", value > range.first) {
        onChange((value - step).coerceIn(range))
    }
    if (isTyped) {
        NumberField(value, range, onChange, spokenName, Modifier.padding(horizontal = 4.dp))
    } else {
        Box(Modifier.size(8.dp))
    }
    StepButton(R.drawable.ic_add, "Increase $spokenName", value < range.last) {
        onChange((value + step).coerceIn(range))
    }
}

@Composable
private fun StepButton(
    @DrawableRes icon: Int, description: String, isEnabled: Boolean, onClick: () -> Unit,
) = FilledTonalIconButton(onClick = onClick, enabled = isEnabled) {
    Glyph(icon, description = description)
}

/**
 * Digits only. While it is being typed in, the field may be empty or out of
 * range; leaving it puts back a number that is allowed.
 */
@Composable
private fun NumberField(
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
) {
    /** The text as typed, and the number it was taken to mean. */
    var typed by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val focus = LocalFocusManager.current
    // Changed by the buttons beside it: what was typed no longer holds.
    LaunchedEffect(value) { if (typed?.second != value) typed = null }
    OutlinedTextField(
        value = typed?.first ?: value.toString(),
        onValueChange = { text ->
            val digits = text.filter { it in '0'..'9' }.take(4)
            val number = digits.toIntOrNull()?.coerceIn(range)
            typed = digits to (number ?: value)
            number?.let(onChange)
        },
        modifier = modifier
            .width(76.dp)
            .onFocusChanged { if (!it.isFocused) typed = null }
            .semantics { contentDescription = description },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
    )
}

/** A choice from a list, shown as a drop-down field. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> ChoiceRow(
    label: String,
    selected: T,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isOpen by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = isOpen,
        onExpandedChange = { isOpen = it },
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        OutlinedTextField(
            value = options.firstOrNull { it.first == selected }?.second.orEmpty(),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(isOpen) },
            modifier = Modifier.fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            for ((value, title) in options) {
                DropdownMenuItem(
                    text = { Text(title) },
                    trailingIcon = if (value == selected) {
                        { Glyph(R.drawable.ic_check, description = "Selected") }
                    } else {
                        null
                    },
                    onClick = {
                        isOpen = false
                        onSelect(value)
                    },
                )
            }
        }
    }
}

/** A handful of choices side by side. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> SegmentedRow(
    selected: T,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) = SingleChoiceSegmentedButtonRow(
    // As tall as the tallest, when large text wraps in only one of them.
    modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        .height(IntrinsicSize.Max),
) {
    val hasRoomForTick = LocalDensity.current.fontScale <= 1.3f
    options.forEachIndexed { index, (value, title) ->
        SegmentedButton(
            selected = value == selected,
            onClick = { onSelect(value) },
            shape = SegmentedButtonDefaults.itemShape(index, options.size),
            modifier = Modifier.fillMaxHeight(),
            icon = { if (hasRoomForTick) SegmentedButtonDefaults.Icon(value == selected) },
        ) { Text(title, textAlign = TextAlign.Center) }
    }
}

/** "09:00" or "9:00 am", as the phone is set. */
@Composable
fun timeText(time: TimeOfDay): String {
    val pattern = if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a"
    return LocalTime.of(time.hour, time.minute)
        .format(DateTimeFormatter.ofPattern(pattern, LocalConfiguration.current.locales[0]))
}

/** A time of day, set with the phone's usual clock face. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeRow(
    label: String,
    time: TimeOfDay,
    onChange: (TimeOfDay) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val text = timeText(time)
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "change") { isOpen = true }
            .padding(rowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
    if (isOpen) {
        val state = rememberTimePickerState(
            initialHour = time.hour, initialMinute = time.minute,
            is24Hour = DateFormat.is24HourFormat(LocalContext.current),
        )
        AlertDialog(
            onDismissRequest = { isOpen = false },
            title = { Text(label) },
            text = {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        isOpen = false
                        onChange(TimeOfDay.of(state.hour, state.minute))
                    },
                ) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { isOpen = false }) { Text("Cancel") } },
        )
    }
}

/** A row that does something when tapped, such as adding an exercise. */
@Composable
fun ActionRow(
    title: String,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val tint = if (isEnabled) color else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(enabled = isEnabled, role = Role.Button, onClick = onClick)
            .padding(rowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Glyph(icon, tint = tint)
        Text(title, style = MaterialTheme.typography.bodyLarge, color = tint)
    }
}

/** A small coloured dot giving a reminder's tier at a glance. */
@Composable
fun PriorityDot(priority: Priority, modifier: Modifier = Modifier) = Box(
    modifier.size(8.dp).background(Tint.of(priority), CircleShape).clearAndSetSemantics {},
)

/** The question asked before anything is lost for good. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String?,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    dismiss: String = "Cancel",
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = text?.let { { Text(it) } },
    confirmButton = {
        TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirm")) {
            Text(confirm, color = MaterialTheme.colorScheme.error)
        }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
)
