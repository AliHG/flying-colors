package com.alihg.flyingcolors

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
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

/** The swipe buttons for an entry row: Edit from the left; Copy, Delete and Edit from the right. */
@Composable
fun SwipeableEntry(
    row: EntryWithCategory,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val copy = SwipeAction("Copy", colors.primary, colors.onPrimary, "swipe_copy", onCopy)
    val delete = SwipeAction("Delete", colors.error, colors.onError, "swipe_delete", onDelete)
    val edit = SwipeAction("Edit", colors.tertiary, colors.onTertiary, "swipe_edit", onEdit)
    SwipeRow(
        leading = listOfNotNull(edit.takeIf { row.canEdit }),
        trailing = listOfNotNull(copy.takeIf { row.canCopy }, delete, edit.takeIf { row.canEdit }),
        content = content,
    )
}
