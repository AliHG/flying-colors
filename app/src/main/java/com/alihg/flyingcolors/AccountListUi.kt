package com.alihg.flyingcolors

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.DividerEntity
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.MAX_ACCOUNT_NAME_LENGTH
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** LazyColumn keys of the rows that take part in dragging. */
const val ACCOUNT_KEY = "acct_"
const val DIVIDER_KEY = "div_"
const val SPARE_DIVIDER_KEY = "spare_divider"

/** The id behind a row key: an account or divider id, null for the spare divider. */
private fun idOfKey(key: String): String? = when {
    key.startsWith(ACCOUNT_KEY) -> key.removePrefix(ACCOUNT_KEY)
    key.startsWith(DIVIDER_KEY) -> key.removePrefix(DIVIDER_KEY)
    else -> null
}

private fun isListKey(key: Any): Boolean = key is String && (key.startsWith(ACCOUNT_KEY) || key.startsWith(DIVIDER_KEY))

/** What is being dragged: [id] is null for the spare divider. [y] is the finger, within the list. */
data class Drag(val key: String, val id: String?, val label: String, val y: Float)

class DragState {
    var drag by mutableStateOf<Drag?>(null)

    /** How many of the other shown rows come before the finger; null while nothing is dragged. */
    fun slot(list: LazyListState, shownIds: List<String>): Int? {
        val current = drag ?: return null
        val others = shownIds.filter { it != current.id }
        val onScreen = list.layoutInfo.visibleItemsInfo
            .filter { isListKey(it.key) && idOfKey(it.key as String) != current.id }
        if (onScreen.isEmpty()) return null
        val below = onScreen.firstOrNull { it.offset + it.size / 2f > current.y }
        return if (below != null) {
            others.indexOf(idOfKey(below.key as String))
        } else {
            others.indexOf(idOfKey(onScreen.last().key as String)) + 1
        }
    }
}

/**
 * Long-press a row and drag it. A long press keeps it apart from scrolling and from sideways swipes. Events
 * are taken on the way down, so once a drag starts the row underneath doesn't also count it as a tap.
 * Near the top or bottom edge the list scrolls by itself.
 */
fun Modifier.reorderByLongPress(
    state: DragState,
    list: LazyListState,
    enabled: Boolean,
    labelFor: (key: String) -> String,
    onDrop: (id: String?, slot: Int) -> Unit,
    shownIds: List<String>,
): Modifier = composed {
    val haptics = LocalHapticFeedback.current
    val currentShown by rememberUpdatedState(shownIds)
    val currentDrop by rememberUpdatedState(onDrop)
    val currentLabel by rememberUpdatedState(labelFor)

    LaunchedEffect(state.drag?.key) {
        while (state.drag != null) {
            val y = state.drag?.y ?: break
            val height = list.layoutInfo.viewportSize.height
            val edge = 140f
            val step = when {
                y < edge -> -18f
                y > height - edge -> 18f
                else -> 0f
            }
            if (step != 0f) list.scrollBy(step)
            delay(16)
        }
    }

    if (!enabled) {
        Modifier
    } else {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val item = list.layoutInfo.visibleItemsInfo.firstOrNull {
                    down.position.y >= it.offset && down.position.y < it.offset + it.size
                } ?: return@awaitEachGesture
                val key = item.key as? String ?: return@awaitEachGesture
                if (!isListKey(key) && key != SPARE_DIVIDER_KEY) return@awaitEachGesture

                // Held still for the long-press time: anything else is a tap, a scroll or a swipe.
                val movedOrLifted = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) break
                        if (abs(change.position.x - down.position.x) > viewConfiguration.touchSlop ||
                            abs(change.position.y - down.position.y) > viewConfiguration.touchSlop
                        ) {
                            break
                        }
                    }
                    true
                }
                if (movedOrLifted != null) return@awaitEachGesture

                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                state.drag = Drag(key, idOfKey(key), currentLabel(key), down.position.y)
                var moved = false
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            ?: break
                        change.consume()
                        if (!change.pressed) {
                            val dragged = state.drag
                            val slot = state.slot(list, currentShown)
                            // A long press that never moved changes nothing.
                            if (moved && dragged != null && slot != null) currentDrop(dragged.id, slot)
                            break
                        }
                        if (abs(change.position.y - down.position.y) > viewConfiguration.touchSlop) moved = true
                        state.drag = state.drag?.copy(y = change.position.y)
                    }
                } finally {
                    state.drag = null
                }
            }
        }
    }
}

/** A line along the top or bottom of the row where a drop would land. */
fun Modifier.dropMarker(above: Boolean, below: Boolean, color: Color): Modifier = drawWithContent {
    drawContent()
    val stroke = 4.dp.toPx()
    if (above) drawLine(color, Offset(0f, stroke / 2), Offset(size.width, stroke / 2), stroke)
    if (below) drawLine(color, Offset(0f, size.height - stroke / 2), Offset(size.width, size.height - stroke / 2), stroke)
}

@Composable
fun DividerRow(
    divider: DividerEntity,
    members: List<AccountEntity>,
    closed: Boolean,
    onToggle: () -> Unit,
) {
    val total = if (divider.showSum) groupTotal(members, divider.sumCurrency, LocalRateSources.current) else null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onToggle)
            .testTag("divider_row"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(if (closed) "+" else "−", style = MaterialTheme.typography.titleLarge, modifier = Modifier.width(36.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                divider.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (divider.showSum) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        if (total == null) {
                            "–"
                        } else {
                            (if (total.converted) "≈ " else "") + formatMoney(total.amountMinor, total.currencyCode)
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    total?.missingCurrencies?.takeIf { it.isNotEmpty() }?.let {
                        Text(
                            "No rate for ${it.joinToString()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        HorizontalDivider()
    }
}

/** Name, whether to show a total, its currency, and the divider's place in the list. */
@Composable
fun DividerDialog(repository: LedgerRepository, divider: DividerEntity, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(divider.name) }
    var showSum by remember { mutableStateOf(divider.showSum) }
    var currency by remember { mutableStateOf(divider.sumCurrency) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun move(step: Int) {
        scope.launch {
            withContext(Dispatchers.IO) { repository.moveListItemBy(divider.id, step, System.currentTimeMillis()) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Divider") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_ACCOUNT_NAME_LENGTH); error = null },
                    label = { Text("Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("divider_name"),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show total", modifier = Modifier.weight(1f))
                    Switch(checked = showSum, onCheckedChange = { showSum = it })
                }
                if (showSum) {
                    CurrencyPicker(selected = currency, onSelected = { currency = it }, label = "Currency of total", tag = "divider_currency")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { move(-1) }, modifier = Modifier.testTag("divider_up")) { Text("Move up") }
                    OutlinedButton(onClick = { move(1) }, modifier = Modifier.testTag("divider_down")) { Text("Move down") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                repository.updateDivider(divider.id, name, showSum, currency, System.currentTimeMillis())
                            }
                            onDismiss()
                        } catch (e: Exception) {
                            error = e.message ?: "Couldn't save the divider."
                        }
                    }
                },
                modifier = Modifier.testTag("divider_save"),
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
