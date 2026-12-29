package com.pauselet.pauselet.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pauselet.pauselet.R
import com.pauselet.pauselet.SubtleCard

/**
 * The quiet in-app card for a subtle reminder. It must register without
 * hijacking attention: no sound, small, and it disappears on its own.
 *
 * @param onAnswer true when ticked, false when swiped away.
 */
@Composable
fun SubtleCardView(card: SubtleCard, onAnswer: (Boolean) -> Unit) {
    val reminder = card.reminder
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        modifier = Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("subtleCard")
            .semantics {
                // Read out when it appears, without taking the focus away.
                liveRegion = LiveRegionMode.Polite
                dismiss {
                    onAnswer(false)
                    true
                }
            }
            .pointerInput(card.id) {
                var travelled = 0f
                detectVerticalDragGestures(
                    onDragStart = { travelled = 0f },
                    onDragEnd = { if (travelled < -20.dp.toPx()) onAnswer(false) },
                ) { change, amount ->
                    change.consume()
                    travelled += amount
                }
            },
    ) {
        Row(
            Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Symbol(reminder.symbolName, Modifier.size(28.dp), tint = Tint.of(reminder.priority))
            Column(Modifier.weight(1f)) {
                Text(
                    reminder.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (reminder.message.isNotEmpty()) {
                    Text(
                        reminder.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = { onAnswer(true) }) {
                Glyph(
                    R.drawable.ic_check_circle_fill, Modifier.size(30.dp),
                    tint = MaterialTheme.colorScheme.primary, description = "Mark as done",
                )
            }
        }
    }
}
