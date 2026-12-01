package com.alihg.flyingcolors

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import com.alihg.flyingcolors.data.isTransfer
import com.alihg.flyingcolors.data.EntryWithCategory
import com.alihg.flyingcolors.data.LedgerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What can be done with an entry. A reversed entry or a reversal can't be edited; either can be deleted. */
val EntryWithCategory.canEdit: Boolean get() = !isReversal && !isReversed
val EntryWithCategory.canCopy: Boolean get() = !isReversal

/** Deletes straight away and offers Undo; the change log keeps it afterwards too. */
@Composable
fun rememberDeleteWithUndo(repository: LedgerRepository, snackbar: SnackbarHostState): (EntryWithCategory) -> Unit {
    val scope = rememberCoroutineScope()
    return { row ->
        scope.launch {
            try {
                val changeId = withContext(Dispatchers.IO) {
                    repository.deleteEntry(row.entry.id, System.currentTimeMillis())
                }
                val what = when {
                    row.isReversal || row.isReversed -> "Deleted the entry and its reversal"
                    row.entry.kind.isTransfer -> "Deleted the transfer (both accounts)"
                    else -> "Deleted"
                }
                val result = snackbar.showSnackbar(what, actionLabel = "Undo", duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) {
                    withContext(Dispatchers.IO) { repository.undoChange(changeId, System.currentTimeMillis()) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbar.showSnackbar(e.message ?: "That didn't work.")
            }
        }
    }
}

private val editColor = Color(0xFF9A5B00)
private val deleteColor = Color(0xFFB3261E)

fun swipeEdit(onClick: () -> Unit) = SwipeAction("Edit", editColor, Color.White, "swipe_edit", onClick)

fun swipeDelete(onClick: () -> Unit) = SwipeAction("Delete", deleteColor, Color.White, "swipe_delete", onClick)

/** The swipe buttons for an entry row: Edit from the left; Copy, Delete and Edit from the right. */
@Composable
fun SwipeableEntry(
    row: EntryWithCategory,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
    content: @Composable () -> Unit,
) {
    // Fixed, strongly different colours (white text), so Delete can't be mistaken for Edit in either theme.
    val copy = SwipeAction("Copy", Color(0xFF1565C0), Color.White, "swipe_copy", onCopy)
    val delete = swipeDelete(onDelete)
    val edit = swipeEdit(onEdit)
    SwipeRow(
        leading = listOfNotNull(edit.takeIf { row.canEdit }),
        trailing = listOfNotNull(copy.takeIf { row.canCopy }, delete, edit.takeIf { row.canEdit }),
        content = content,
    )
}
