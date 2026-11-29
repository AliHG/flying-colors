package com.alihg.flyingcolors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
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
) {
    BackHandler(onBack = onBack)

    val account by remember(accountId) { repository.observeAccount(accountId) }.collectAsState(initial = null)
    val entries by remember(accountId) { repository.observeEntries(accountId) }.collectAsState(initial = null)
    val monthTotals by remember(accountId) {
        repository.observeMonthTotals(accountId, System.currentTimeMillis())
    }.collectAsState(initial = PeriodTotals(0, 0))

    // Re-check the ledger invariant whenever the balance changes.
    var balanceCheck by remember(accountId) { mutableStateOf<BalanceCheck?>(null) }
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
            )
        },
    ) { padding ->
        val current = account ?: return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SummaryCard(current, monthTotals, onRecordTransaction = { onRecordTransaction(current) }) }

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
                                EntryRow(entry)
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
}

@Composable
private fun SummaryCard(account: AccountEntity, month: PeriodTotals, onRecordTransaction: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Balance", style = MaterialTheme.typography.labelLarge)
            Text(
                formatMoney(account.balanceMinor, account.currencyCode),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.testTag("detail_balance"),
            )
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

@Composable
private fun EntryRow(row: EntryWithCategory) {
    val entry = row.entry
    val isIncome = entry.kind == EntryKind.INCOME
    // Title: the note if there is one, else the category, else the kind.
    // Subtitle: category (when the title is the note), then date.
    val title = entry.note.ifBlank { row.categoryName ?: entry.kind.label() }
    val subtitle = listOfNotNull(
        row.categoryName?.takeIf { entry.note.isNotBlank() },
        formatEntryDate(entry.occurredAtEpochMs),
    ).joinToString(" · ")
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            formatSignedMoney(entry.amountMinor, entry.currencyCode),
            color = if (isIncome) incomeColor() else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** Green that stays readable on both light and dark surfaces. Amounts also carry a +/− sign. */
@Composable
private fun incomeColor(): Color = if (isSystemInDarkTheme()) Color(0xFF81C995) else Color(0xFF1B7F3B)

private val entryDateFormat: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun formatEntryDate(epochMs: Long): String =
    entryDateFormat.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
