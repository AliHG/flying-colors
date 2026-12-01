package com.alihg.flyingcolors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.isTransfer
import com.alihg.flyingcolors.data.CHANGE_DELETED
import com.alihg.flyingcolors.data.ChangeLogEntity
import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.LedgerEntryEntity
import com.alihg.flyingcolors.data.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs

private val changeDateFormat: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun formatWhen(epochMs: Long): String =
    changeDateFormat.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

/** The row that stands for a change: a transfer's sending side, or the entry that isn't the reversal. */
private fun List<LedgerEntryEntity>.main(): LedgerEntryEntity? =
    firstOrNull { it.reversesEntryId == null && it.kind == EntryKind.TRANSFER_OUT }
        ?: firstOrNull { it.reversesEntryId == null }
        ?: firstOrNull()

/** Every delete and edit, newest first, each with an Undo button while it hasn't been undone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangeLogScreen(repository: LedgerRepository, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val changes by remember { repository.observeChanges() }.collectAsState(initial = null)
    val accounts by remember { repository.observeAccounts() }.collectAsState(initial = emptyList())
    val expense by remember { repository.observeCategories(EntryKind.EXPENSE) }.collectAsState(initial = emptyList())
    val income by remember { repository.observeCategories(EntryKind.INCOME) }.collectAsState(initial = emptyList())
    val accountNames = accounts.associate { it.id to it.name }
    val categoryNames = (expense + income).associate { it.id to it.name }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun accountName(id: String) = accountNames[id] ?: "a deleted account"

    /** Label to text for everything a person would recognise the entry by. */
    fun describe(rows: List<LedgerEntryEntity>): List<Pair<String, String>> {
        val entry = rows.main() ?: return emptyList()
        val destination = rows.firstOrNull { it.kind == EntryKind.TRANSFER_IN && it.reversesEntryId == null }
        return listOfNotNull(
            "Amount" to formatMoney(abs(entry.amountMinor), entry.currencyCode),
            destination?.let { "Received" to formatMoney(abs(it.amountMinor), it.currencyCode) },
            "Account" to (accountName(entry.accountId) + (destination?.let { " → " + accountName(it.accountId) } ?: "")),
            if (entry.kind.isTransfer) {
                null
            } else {
                "Category" to (entry.categoryId?.let { categoryNames[it] } ?: "Uncategorized")
            },
            "Date" to formatWhen(entry.occurredAtEpochMs),
            "Note" to entry.note.ifBlank { "—" },
        )
    }

    fun title(change: ChangeLogEntity): String {
        val entry = change.before.main()
        val what = when {
            entry == null -> "entry"
            entry.kind.isTransfer -> "transfer"
            else -> entry.kind.label().lowercase()
        }
        val withReversal = if (change.before.any { it.reversesEntryId != null }) " and its reversal" else ""
        return (if (change.action == CHANGE_DELETED) "Deleted " else "Edited ") + what + withReversal
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Change log") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("changelog_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val list = changes
            if (list != null && list.isEmpty()) {
                item {
                    Text(
                        "Nothing yet. Entries you delete or edit appear here, and you can undo them.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(list ?: emptyList(), key = { it.id }) { change ->
                Card(modifier = Modifier.fillMaxWidth().testTag("change_${change.id}")) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title(change), style = MaterialTheme.typography.titleSmall)
                        Text(
                            formatWhen(change.createdAtEpochMs),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val old = describe(change.before)
                        if (change.action == CHANGE_DELETED) {
                            old.forEach { (label, value) -> Text("$label: $value") }
                        } else {
                            val new = describe(change.after).toMap()
                            val account = old.firstOrNull { it.first == "Account" }?.second
                            if (account != null && new["Account"] == account) Text("Account: $account")
                            old.filter { (label, value) -> new[label] != value }
                                .forEach { (label, value) -> Text("$label: $value  →  ${new[label] ?: "—"}") }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            if (change.undoneAtEpochMs == null) {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            val message = try {
                                                withContext(Dispatchers.IO) {
                                                    repository.undoChange(change.id, System.currentTimeMillis())
                                                }
                                                "Undone"
                                            } catch (e: Exception) {
                                                e.message ?: "Couldn't undo."
                                            }
                                            snackbar.showSnackbar(message)
                                        }
                                    },
                                    modifier = Modifier.testTag("undo_change_${change.id}"),
                                ) { Text("Undo") }
                            } else {
                                Text(
                                    "Undone",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
