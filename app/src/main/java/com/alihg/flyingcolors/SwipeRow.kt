package com.alihg.flyingcolors

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** One button revealed by swiping a row. */
data class SwipeAction(
    val label: String,
    val color: Color,
    val contentColor: Color,
    val tag: String,
    val onClick: () -> Unit,
)

private val actionWidth = 76.dp

/**
 * A row that slides sideways to uncover buttons: [leading] when dragged to the right, [trailing] when
 * dragged to the left. The row stays where it is released (open or closed); tapping a button closes it.
 * The same actions are also in the row's details view, for anyone who can't swipe.
 */
@Composable
fun SwipeRow(leading: List<SwipeAction>, trailing: List<SwipeAction>, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val leadingPx = with(density) { (actionWidth * leading.size).toPx() }
    val trailingPx = with(density) { (actionWidth * trailing.size).toPx() }
    val offset = remember { Animatable(0f) }
    var dragged by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()

    Box(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).clipToBounds()) {
        // Only the side being uncovered exists, so hidden buttons can't be tapped or read out.
        val side = when {
            offset.value > 0.5f -> leading to Alignment.CenterStart
            offset.value < -0.5f -> trailing to Alignment.CenterEnd
            else -> null
        }
        if (side != null) {
            Box(modifier = Modifier.matchParentSize(), contentAlignment = side.second) {
                Row(modifier = Modifier.fillMaxHeight()) {
                    side.first.forEach { action ->
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .width(actionWidth)
                                .fillMaxHeight()
                                .background(action.color)
                                .clickable {
                                    scope.launch { offset.animateTo(0f) }
                                    action.onClick()
                                }
                                .testTag(action.tag),
                        ) {
                            Text(action.label, color = action.contentColor, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        dragged += delta
                        val next = (offset.value + delta).coerceIn(-trailingPx, leadingPx)
                        scope.launch { offset.snapTo(next) }
                    },
                    onDragStarted = { dragged = 0f },
                    onDragStopped = {
                        // A third of the way is enough to open; swiping back toward the middle closes.
                        val position = offset.value
                        val target = when {
                            position < 0 && -position > trailingPx / 3 && dragged <= 0 -> -trailingPx
                            position > 0 && position > leadingPx / 3 && dragged >= 0 -> leadingPx
                            else -> 0f
                        }
                        offset.animateTo(target)
                    },
                ),
        ) { content() }
    }
}
