package com.pauselet.pauselet.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pauselet.pauselet.R
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * A row that slides aside. All the way right marks it done, and it springs
 * back; to the left uncovers Edit and Delete, which stay until used or slid
 * back.
 *
 * Swiping is a shortcut only. Everything here is also in the row's own menu
 * and actions, so the uncovered buttons are left out of what a screen reader
 * sees.
 */
@Composable
fun SwipeRow(
    onDone: (() -> Unit)?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var width by remember { mutableIntStateOf(0) }
    val buttonWidth = 84.dp
    val revealed = with(LocalDensity.current) { -(buttonWidth * 2).toPx() }

    fun settle(target: Float, then: () -> Unit = {}) {
        scope.launch { offset.animateTo(target) }
        then()
    }

    Box(modifier.clip(MaterialTheme.shapes.large).onSizeChanged { width = it.width }) {
        if (offset.value > 0) {
            Row(
                Modifier.matchParentSize().background(Color(0xFF2E7D46))
                    .padding(horizontal = 20.dp).clearAndSetSemantics {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(R.drawable.ic_check_circle, tint = Color.White)
                Text("Done", color = Color.White)
            }
        }
        if (offset.value < 0) {
            Row(
                Modifier.matchParentSize().clearAndSetSemantics {},
                horizontalArrangement = Arrangement.End,
            ) {
                SwipeButton(
                    "Edit", R.drawable.ic_edit, MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer, Modifier.width(buttonWidth),
                ) { settle(0f, onEdit) }
                SwipeButton(
                    "Delete", R.drawable.ic_delete, MaterialTheme.colorScheme.error,
                    MaterialTheme.colorScheme.onError, Modifier.width(buttonWidth),
                ) { settle(0f, onDelete) }
            }
        }
        Box(
            Modifier.fillMaxWidth()
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .draggable(
                    orientation = Orientation.Horizontal,
                    // `offset` is mirrored there, so the finger must be too.
                    reverseDirection = LocalLayoutDirection.current == LayoutDirection.Rtl,
                    state = rememberDraggableState { delta ->
                        val limit = if (onDone != null) width.toFloat() else 0f
                        scope.launch {
                            offset.snapTo((offset.value + delta).coerceIn(revealed * 1.2f, limit))
                        }
                    },
                    onDragStopped = { velocity ->
                        when {
                            offset.value > width * 0.4f && onDone != null -> settle(0f, onDone)
                            offset.value < revealed / 2 || (offset.value < 0 && velocity < -800) ->
                                settle(revealed)
                            else -> settle(0f)
                        }
                    },
                ),
        ) { content() }
    }
}

@Composable
private fun SwipeButton(
    title: String, @DrawableRes icon: Int, color: Color, contentColor: Color,
    modifier: Modifier, onClick: () -> Unit,
) = Column(
    modifier.fillMaxHeight().background(color).clickable(onClick = onClick),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
) {
    Glyph(icon, tint = contentColor)
    Text(title, style = MaterialTheme.typography.labelMedium, color = contentColor)
}
