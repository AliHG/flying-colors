package com.alihg.flyingcolors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.style.TextDecoration
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.BalanceCheck
import com.alihg.flyingcolors.data.HISTORY_LIMIT
import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.EntryWithCategory
import com.alihg.flyingcolors.data.isTransfer
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.PeriodTotals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountDetailScreen(
    accountId: String,
    repository: LedgerRepository,
    onBack: () -> Unit,
    onRecordTransaction: (AccountEntity) -> Unit,
    onCopy: (entryId: String) -> Unit = {},
) {
    BackHandler(onBack = onBack)

    val account by remember(accountId) { repository.observeAccount(accountId) }.collectAsState(initial = null)
    val entries by remember(accountId) { repository.observeEntries(accountId) }.collectAsState(initial = null)
    val monthTotals by remember(accountId) {
        repository.observeMonthTotals(accountId, System.currentTimeMillis())
    }.collectAsState(initial = PeriodTotals(0, 0))

    // Re-check the ledger invariant whenever the balance changes.
    var balanceCheck by remember(accountId) { mutableStateOf<BalanceCheck?>(null) }
    var selectedEntryId by remember(accountId) { mutableStateOf<String?>(null) }
    val detailScope = rememberCoroutineScope()
    var editing by remember(accountId) { mutableStateOf(false) }
    LaunchedEffect(accountId, account?.balanceMinor) {
        if (account != null) {
            balanceCheck = withContext(Dispatchers.IO) { repository.checkBalance(accountId) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(account?.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("detail_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (account != null) {
                        IconButton(onClick = { editing = true }, modifier = Modifier.testTag("edit_account")) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit account")
                        }
                    }
                },
            )
        },
    ) { padding ->
        val current = account ?: return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SummaryCard(
                    current,
                    monthTotals,
                    onRecordTransaction = { onRecordTransaction(current) },
                    onShowInDefaultChange = { show ->
                        detailScope.launch {
                            withContext(Dispatchers.IO) {
                                repository.setShowInDefaultCurrency(accountId, show, System.currentTimeMillis())
                            }
                        }
                    },
                )
            }

            balanceCheck?.takeIf { !it.isConsistent }?.let { check ->
                item { BalanceMismatchCard(check, current.currencyCode) }
            }

            item {
                Text(
                    "History",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            val list = entries
            when {
                list == null -> Unit
                list.isEmpty() -> item {
                    Text(
                        "No entries yet. Record a transaction to see it here.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            list.forEachIndexed { index, entry ->
                                if (index > 0) HorizontalDivider()
                                EntryRow(entry, onClick = { selectedEntryId = entry.entry.id })
                            }
                        }
                    }
                    if (list.size >= HISTORY_LIMIT) {
                        item {
                            Text(
                                "Showing the latest $HISTORY_LIMIT entries.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    val currentAccount = account
    if (editing && currentAccount != null) {
        EditAccountDialog(
            account = currentAccount,
            hasEntries = !entries.isNullOrEmpty(),
            repository = repository,
            onDismiss = { editing = false },
            onDeleted = { editing = false; onBack() },
        )
    }

    // Looked up from the live list so the dialog reflects a reversal as soon as it's saved.
    entries?.firstOrNull { it.entry.id == selectedEntryId }?.let { selected ->
        EntryDetailsDialog(
            row = selected,
            onCopy = { selectedEntryId = null; onCopy(selected.entry.id) },
            onDismiss = { selectedEntryId = null },
            onReverse = {
                withContext(Dispatchers.IO) { repository.reverseEntry(selected.entry.id, System.currentTimeMillis()) }
            },
        )
    }
}

@Composable
private fun SummaryCard(
    account: AccountEntity,
    month: PeriodTotals,
    onRecordTransaction: () -> Unit,
    onShowInDefaultChange: (Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Balance", style = MaterialTheme.typography.labelLarge)
            Text(
                formatMoney(account.balanceMinor, account.currencyCode),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.testTag("detail_balance"),
            )
            if (account.showInDefaultCurrency) MainEquivalent(account.balanceMinor, account.currencyCode)
            ShowInDefaultCurrencyRow(account.currencyCode, account.showInDefaultCurrency, onShowInDefaultChange)
            Spacer(Modifier.padding(top = 8.dp))
            Text("This month", style = MaterialTheme.typography.labelLarge)
            TotalsRow("Income", formatMoney(month.incomeMinor, account.currencyCode), incomeColor())
            TotalsRow("Expenses", formatMoney(month.expenseMinor, account.currencyCode), MaterialTheme.colorScheme.error)
            TotalsRow("Net", formatSignedMoney(month.netMinor, account.currencyCode), null, bold = true)
            Button(
                onClick = onRecordTransaction,
                modifier = Modifier.padding(top = 12.dp).testTag("detail_record_transaction"),
            ) { Text("Record transaction") }
        }
    }
}

@Composable
private fun TotalsRow(label: String, value: String, color: Color?, bold: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Text(
            value,
            color = color ?: MaterialTheme.colorScheme.onSurface,
            fontWeight = if (bold) FontWeight.SemiBold else null,
        )
    }
}

@Composable
private fun BalanceMismatchCard(check: BalanceCheck, currencyCode: String) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("balance_mismatch"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "Balance doesn't match history",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                "Stored balance ${formatMoney(check.storedMinor, currencyCode)}, " +
                    "entries add up to ${formatMoney(check.entriesMinor, currencyCode)}.",
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

private fun entryTitle(row: EntryWithCategory): String {
    val entry = row.entry
    val base = when {
        entry.kind == EntryKind.TRANSFER_OUT -> "Transfer to " + (row.transferAccountName ?: "another account")
        entry.kind == EntryKind.TRANSFER_IN -> "Transfer from " + (row.transferAccountName ?: "another account")
        row.isReversal -> row.originalNote?.ifBlank { null } ?: row.categoryName ?: entry.kind.label()
        else -> entry.note.ifBlank { row.categoryName ?: entry.kind.label() }
    }
    return if (row.isReversal) "Reversal: $base" else base
}

@Composable
internal fun EntryRow(row: EntryWithCategory, onClick: () -> Unit, extraSubtitle: String? = null) {
    val entry = row.entry
    // Title: the note if there is one, else the category, else the kind.
    // Subtitle: category (when the title is the note), "Reversed" if cancelled, then date.
    val subtitle = listOfNotNull(
        extraSubtitle,
        row.categoryName?.takeIf { entry.note.isNotBlank() && !row.isReversal },
        "Reversed".takeIf { row.isReversed },
        formatEntryDate(entry.occurredAtEpochMs),
    ).joinToString(" · ")
    // A cancelled pair stays visible but steps back, so live entries stand out.
    val muted = row.isReversed || row.isReversal
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("entry_${entry.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                entryTitle(row),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            formatSignedMoney(entry.amountMinor, entry.currencyCode),
            color = amountColor(entry.amountMinor).copy(alpha = if (muted) 0.6f else 1f),
            fontWeight = FontWeight.Medium,
            textDecoration = if (row.isReversed) TextDecoration.LineThrough else null,
        )
    }
}

@Composable
internal fun EntryDetailsDialog(
    row: EntryWithCategory,
    onDismiss: () -> Unit,
    onReverse: suspend () -> Unit,
    accountName: String? = null,
    onCopy: (() -> Unit)? = null,
) {
    val entry = row.entry
    var confirming by remember(entry.id) { mutableStateOf(false) }
    var working by remember(entry.id) { mutableStateOf(false) }
    var error by remember(entry.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val canReverse = !row.isReversal && !row.isReversed

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(if (confirming) "Reverse this entry?" else entryTitle(row)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirming) {
                    val undo = formatSignedMoney(-entry.amountMinor, entry.currencyCode)
                    Text(
                        if (entry.kind.isTransfer) {
                            "This reverses both sides of the transfer (with ${row.transferAccountName ?: "the other account"}), " +
                                "so the money goes back. Both originals stay in your history, marked as reversed."
                        } else {
                            "This records a reversal of $undo that cancels this ${entry.kind.label().lowercase()}. " +
                                "The original stays in your history, marked as reversed, and the balance changes by $undo."
                        },
                    )
                    Text(
                        "A reversal can't be undone. If you reverse by mistake, record the entry again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    accountName?.let { DetailLine("Account", it) }
                    DetailLine("Amount", formatSignedMoney(entry.amountMinor, entry.currencyCode))
                    DetailLine("Type", entry.kind.label())
                    row.transferAccountName?.let {
                        DetailLine(if (entry.kind == EntryKind.TRANSFER_OUT) "To" else "From", it)
                    }
                    if (!entry.kind.isTransfer) DetailLine("Category", row.categoryName ?: "Uncategorized")
                    DetailLine("Date", formatEntryDate(entry.occurredAtEpochMs))
                    if (entry.note.isNotBlank()) DetailLine("Note", entry.note)
                    when {
                        row.isReversed -> Text(
                            "Reversed. A matching reversal cancels this entry.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        row.isReversal -> Text(
                            "This reversal cancels “${entryTitle(row).removePrefix("Reversal: ")}”. " +
                                "Reversals can't be reversed.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!confirming && onCopy != null && !row.isReversal) {
                    TextButton(onClick = onCopy, modifier = Modifier.testTag("copy_entry")) {
                        Text(if (entry.kind.isTransfer) "Copy this transfer" else "Copy this entry")
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                confirming -> TextButton(
                    enabled = !working,
                    onClick = {
                        working = true
                        scope.launch {
                            try {
                                onReverse()
                                onDismiss()
                            } catch (e: Exception) {
                                error = e.message ?: "Couldn't reverse the entry."
                                working = false
                                confirming = false
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_reverse"),
                ) { Text("Reverse", color = MaterialTheme.colorScheme.error) }
                canReverse -> TextButton(
                    onClick = { confirming = true; error = null },
                    modifier = Modifier.testTag("reverse_entry"),
                ) { Text("Reverse entry") }
                else -> TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        dismissButton = {
            if (confirming || canReverse) {
                TextButton(
                    enabled = !working,
                    onClick = { if (confirming) confirming = false else onDismiss() },
                ) { Text(if (confirming) "Back" else "Close") }
            }
        },
    )
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(value)
    }
}

/** Money in is green, money out is red; every amount also carries a +/− sign. */
@Composable
private fun amountColor(amountMinor: Long): Color =
    if (amountMinor > 0) incomeColor() else MaterialTheme.colorScheme.error

/** Green that stays readable on both light and dark surfaces. Amounts also carry a +/− sign. */
@Composable
private fun incomeColor(): Color = if (isSystemInDarkTheme()) Color(0xFF81C995) else Color(0xFF1B7F3B)

private val entryDateFormat: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun formatEntryDate(epochMs: Long): String =
    entryDateFormat.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

/**
 * Rename an account; change its currency only while it has no entries; delete it only if it has never
 * had an entry and isn't the last account. The repository enforces the same rules.
 */
@Composable
private fun EditAccountDialog(
    account: AccountEntity,
    hasEntries: Boolean,
    repository: LedgerRepository,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(account.name) }
    var currency by remember { mutableStateOf(account.currencyCode) }
    var error by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var deleteBlocker by remember { mutableStateOf<String?>("…") }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(account.id) {
        deleteBlocker = withContext(Dispatchers.IO) { repository.deleteBlocker(account.id) }
    }
    val changed = name.trim() != account.name || currency != account.currencyCode
    val canSave = !working && name.isNotBlank() && changed

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(if (confirmDelete) "Delete \"${account.name}\"?" else "Edit account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (confirmDelete) {
                    Text("This account has no entries. Deleting it can't be undone, but you can add it again any time.")
                } else {
                    androidx.compose.material3.OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(com.alihg.flyingcolors.data.MAX_ACCOUNT_NAME_LENGTH); error = null },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("edit_account_name"),
                    )
                    if (hasEntries) {
                        DetailLine("Currency", "${account.currencyCode} · ${currencyName(account.currencyCode)}")
                        Text(
                            "The currency can't change once an account has entries. To use another currency, add a new account.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        CurrencyPicker(selected = currency, onSelected = { currency = it; error = null }, label = "Currency", tag = "edit_account_currency")
                    }
                    val blocker = deleteBlocker
                    if (blocker == null) {
                        TextButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("delete_account")) {
                            Text("Delete account", color = MaterialTheme.colorScheme.error)
                        }
                    } else if (blocker != "…") {
                        Text(blocker, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (confirmDelete) {
                TextButton(
                    enabled = !working,
                    onClick = {
                        working = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { repository.deleteAccount(account.id, System.currentTimeMillis()) }
                                onDeleted()
                            } catch (e: Exception) {
                                error = e.message ?: "Couldn't delete the account."
                                working = false
                                confirmDelete = false
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_delete_account"),
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            } else {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        working = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    repository.updateAccount(account.id, name, currency, System.currentTimeMillis())
                                }
                                onDismiss()
                            } catch (e: Exception) {
                                error = e.message ?: "Couldn't save the account."
                                working = false
                            }
                        }
                    },
                    modifier = Modifier.testTag("save_account"),
                ) { Text("Save") }
            }
        },
        dismissButton = {
            TextButton(enabled = !working, onClick = { if (confirmDelete) confirmDelete = false else onDismiss() }) {
                Text(if (confirmDelete) "Back" else "Cancel")
            }
        },
    )
}
