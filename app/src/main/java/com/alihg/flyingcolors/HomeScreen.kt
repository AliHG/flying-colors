package com.alihg.flyingcolors

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.TRANSACTIONS_LIMIT
import com.alihg.flyingcolors.data.TransactionFilter
import com.alihg.flyingcolors.data.TransactionRow
import com.alihg.flyingcolors.rates.ExchangeRates
import com.alihg.flyingcolors.rates.RatesSession
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which part of the main screen is showing in full. */
private enum class HomeSection { BOTH, ACCOUNTS, TRANSACTIONS }

private const val ACCOUNT_ROWS_ON_HOME = 5

private fun monthTitle(month: YearMonth): String =
    DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()).format(month)

/**
 * The main screen: the total of all accounts in the top bar, a compact account list and the transactions
 * grouped by month, with one button to add a transaction. Either part can be opened to fill the screen.
 * With [accountsOnly] it is the "Accounts" page: every account, search and "Add account".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repository: LedgerRepository,
    accounts: List<AccountEntity>,
    accountsOnly: Boolean,
    onMenu: () -> Unit,
    onOpenAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onNewTransaction: () -> Unit,
    onCopy: (entryId: String) -> Unit,
    onEdit: (entryId: String) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val sources = LocalRateSources.current
    val rates by RatesSession.state.collectAsState()
    val target = rates.mainCurrency
    val total = ExchangeRates.total(accounts.map { it.balanceMinor to it.currencyCode }, target, sources)
    val approximate = accounts.any { it.currencyCode != target }

    var sectionName by rememberSaveable { mutableStateOf(HomeSection.BOTH.name) }
    val section = if (accountsOnly) HomeSection.ACCOUNTS else HomeSection.valueOf(sectionName)
    var accountSearch by rememberSaveable { mutableStateOf("") }
    // Open months as "2026-11,2026-10"; null until the user opens or closes one (then only the newest is open).
    var openMonthsText by rememberSaveable { mutableStateOf<String?>(null) }

    val moves by remember { repository.observeMoneyMoves() }.collectAsState(initial = emptyList())
    val months = monthSummaries(moves, zone, target, sources)
    val openMonths: Set<String> = openMonthsText?.split(',')?.filter { it.isNotEmpty() }?.toSet()
        ?: setOfNotNull(months.firstOrNull()?.month?.toString())

    // Only open months load their entries, each by its own dates, so no month can come up falsely empty.
    val monthRows: Map<String, List<TransactionRow>> = months
        .map { it.month }
        .filter { section != HomeSection.ACCOUNTS && it.toString() in openMonths }
        .associate { month ->
            month.toString() to key(month) {
                val flow = remember(month) {
                    val from = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val to = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    repository.observeTransactions(TransactionFilter(fromEpochMs = from, toEpochMs = to))
                }
                val rows by flow.collectAsState(initial = emptyList())
                rows
            }
        }

    val snackbar = remember { SnackbarHostState() }
    val delete = rememberDeleteWithUndo(repository, snackbar)
    var selectedEntryId by remember { mutableStateOf<String?>(null) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            CenterAlignedTopAppBar(
                navigationIcon = {
                    IconButton(onClick = onMenu, modifier = Modifier.testTag("open_menu")) {
                        Icon(Icons.Filled.Menu, contentDescription = "Menu")
                    }
                },
                title = {
                    if (accountsOnly) {
                        Text("Accounts")
                    } else {
                        Text(
                            (if (approximate) "≈ " else "") + formatMoney(total.amountMinor, target),
                            maxLines = 1,
                            modifier = Modifier.testTag("total_amount"),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { if (accountsOnly) onAddAccount() else onNewTransaction() },
                modifier = Modifier.testTag("home_add"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = if (accountsOnly) "Add account" else "New transaction")
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            // What the single total can't say for itself.
            val notes = listOfNotNull(
                total.missingCurrencies.takeIf { it.isNotEmpty() }
                    ?.let { "Total doesn't include ${it.joinToString()}: no rate yet." },
                total.manualCurrencies.takeIf { it.isNotEmpty() }
                    ?.let { "Using your rate for ${it.joinToString()}" },
            )
            if (notes.isNotEmpty()) {
                item(key = "rate_notes") {
                    Text(
                        notes.joinToString(" "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }

            if (!accountsOnly) {
                item(key = "accounts_header") {
                    SectionHeader(
                        title = "Accounts",
                        expanded = section == HomeSection.ACCOUNTS,
                        tag = "accounts_section",
                    ) {
                        sectionName = (if (section == HomeSection.ACCOUNTS) HomeSection.BOTH else HomeSection.ACCOUNTS).name
                        accountSearch = ""
                    }
                }
            }

            if (section != HomeSection.TRANSACTIONS) {
                val full = section == HomeSection.ACCOUNTS
                if (full) {
                    item(key = "account_search") {
                        OutlinedTextField(
                            value = accountSearch,
                            onValueChange = { accountSearch = it.take(MAX_SEARCH) },
                            placeholder = { Text("Search accounts") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                .testTag("account_search"),
                        )
                    }
                }
                val shown = if (full) {
                    accounts.filter { it.name.contains(accountSearch.trim(), ignoreCase = true) }
                } else {
                    accounts.take(ACCOUNT_ROWS_ON_HOME)
                }
                items(shown, key = { "acct_" + it.id }) { account ->
                    CompactAccountRow(account) { onOpenAccount(account.id) }
                }
                if (full) {
                    item(key = "add_account") {
                        TextButton(onClick = onAddAccount, modifier = Modifier.padding(horizontal = 8.dp).testTag("add_account")) {
                            Text("Add account")
                        }
                    }
                } else if (accounts.size > ACCOUNT_ROWS_ON_HOME) {
                    item(key = "more_accounts") {
                        TextButton(
                            onClick = { sectionName = HomeSection.ACCOUNTS.name },
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) { Text("Show all ${accounts.size} accounts") }
                    }
                }
            }

            if (!accountsOnly) {
                item(key = "transactions_header") {
                    SectionHeader(
                        title = "Transactions",
                        expanded = section == HomeSection.TRANSACTIONS,
                        tag = "transactions_section",
                    ) {
                        sectionName =
                            (if (section == HomeSection.TRANSACTIONS) HomeSection.BOTH else HomeSection.TRANSACTIONS).name
                    }
                }
            }

            if (section != HomeSection.ACCOUNTS) {
                if (months.isEmpty()) {
                    item(key = "no_entries") {
                        Text(
                            "No transactions yet. Tap + to add one.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                months.forEach { summary ->
                    val id = summary.month.toString()
                    val open = id in openMonths
                    item(key = "month_$id") {
                        MonthRow(summary, target, open) {
                            openMonthsText = (if (open) openMonths - id else openMonths + id).joinToString(",")
                        }
                    }
                    if (open) {
                        val rows = monthRows[id].orEmpty()
                        items(rows, key = { "entry_" + it.entry.id }) { row ->
                            val entry = row.asEntryWithCategory()
                            SwipeableEntry(
                                entry,
                                onCopy = { onCopy(row.entry.id) },
                                onDelete = { delete(entry) },
                                onEdit = { onEdit(row.entry.id) },
                            ) {
                                EntryRow(
                                    entry,
                                    onClick = { selectedEntryId = row.entry.id },
                                    accountName = row.accountName,
                                    extraSubtitle = row.accountName,
                                    signedTransfer = false,
                                )
                            }
                            HorizontalDivider()
                        }
                        if (rows.size >= TRANSACTIONS_LIMIT) {
                            item(key = "limit_$id") {
                                Text(
                                    "Showing the latest $TRANSACTIONS_LIMIT of this month. See Transactions to filter.",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    monthRows.values.flatten().firstOrNull { it.entry.id == selectedEntryId }?.let { selected ->
        EntryDetailsDialog(
            row = selected.asEntryWithCategory(),
            accountName = selected.accountName,
            onCopy = { selectedEntryId = null; onCopy(selected.entry.id) },
            onEdit = { selectedEntryId = null; onEdit(selected.entry.id) },
            onDelete = { selectedEntryId = null; delete(selected.asEntryWithCategory()) },
            onDismiss = { selectedEntryId = null },
        )
    }
}

private const val MAX_SEARCH = 40

@Composable
private fun SectionHeader(title: String, expanded: Boolean, tag: String, onToggle: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = if (expanded) "Collapse $title" else "Expand $title",
        )
    }
}

@Composable
private fun CompactAccountRow(account: AccountEntity, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick)
            .testTag("account_row_${account.id}"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(account.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(formatMoney(account.balanceMinor, account.currencyCode))
                if (account.showInDefaultCurrency) MainEquivalent(account.balanceMinor, account.currencyCode)
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun MonthRow(summary: MonthSummary, currency: String, open: Boolean, onToggle: () -> Unit) {
    val approx = if (summary.converted) "≈ " else ""
    Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).testTag("month_${summary.month}")) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(if (open) "−" else "+", style = MaterialTheme.typography.titleLarge, modifier = Modifier.width(28.dp))
            Text(monthTitle(summary.month), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "Income " + approx + formatMoney(summary.incomeMinor, currency),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Expenses " + approx + formatMoney(summary.expenseMinor, currency),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (summary.missingCurrencies.isNotEmpty()) {
                    Text(
                        "No rate for ${summary.missingCurrencies.joinToString()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        HorizontalDivider()
    }
}
