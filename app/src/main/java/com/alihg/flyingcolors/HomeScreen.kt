package com.alihg.flyingcolors

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    onEditAccount: (String) -> Unit,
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

    // The account list: accounts and dividers in one order. Which groups are closed is only how it looks.
    val dividers by remember { repository.observeDividers() }.collectAsState(initial = emptyList())
    val prefs = LocalContext.current.getSharedPreferences("app_settings", android.content.Context.MODE_PRIVATE)
    var closedGroups by remember { mutableStateOf(prefs.getStringSet("closed_groups", emptySet()).orEmpty().toSet()) }
    fun toggleGroup(id: String) {
        closedGroups = if (id in closedGroups) closedGroups - id else closedGroups + id
        prefs.edit().putStringSet("closed_groups", closedGroups).apply()
    }
    val items = orderedItems(accounts, dividers)
    val members = groupMembers(items)
    val shownItems = visibleItems(items, closedGroups)
    // Only an account that can really be deleted gets a Delete button.
    val deletable by produceState(emptySet<String>(), accounts, repository) {
        value = withContext(Dispatchers.IO) {
            accounts.map { it.id }.filter { repository.deleteBlocker(it) == null }.toSet()
        }
    }
    var editedDividerId by remember { mutableStateOf<String?>(null) }
    var accountToDelete by remember { mutableStateOf<AccountEntity?>(null) }
    val listState = rememberLazyListState()
    val dragState = remember { DragState() }
    val scope = rememberCoroutineScope()
    val dragEnabled = section == HomeSection.ACCOUNTS && accountSearch.isBlank()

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
        val shownIds = shownItems.map { it.id }
        val slot = dragState.slot(listState, shownIds)
        // The rows a drop would sit between, so one of them can show the line.
        val others = shownIds.filter { it != dragState.drag?.id }
        val markAbove = if (slot == 0) others.firstOrNull() else null
        val markBelow = if (slot != null && slot > 0) others.getOrNull(slot - 1) else null
        val markColor = MaterialTheme.colorScheme.primary
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().reorderByLongPress(
                state = dragState,
                list = listState,
                enabled = dragEnabled,
                shownIds = shownIds,
                labelFor = { key ->
                    when {
                        key == SPARE_DIVIDER_KEY -> "New divider"
                        key.startsWith(DIVIDER_KEY) ->
                            dividers.firstOrNull { DIVIDER_KEY + it.id == key }?.name?.ifBlank { null } ?: "Divider"
                        else -> accounts.firstOrNull { ACCOUNT_KEY + it.id == key }?.name ?: ""
                    }
                },
                onDrop = { id, droppedAt ->
                    val index = dropIndex(items.map { it.id }, shownIds, id, droppedAt)
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                val now = System.currentTimeMillis()
                                if (id == null) {
                                    repository.createDivider(index, target, now)
                                } else {
                                    repository.moveListItem(id, index, now)
                                }
                            }
                        } catch (e: Exception) {
                            snackbar.showSnackbar(e.message ?: "Couldn't move it.")
                        }
                    }
                },
            ),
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
                val searching = full && accountSearch.isNotBlank()
                val shown: kotlin.collections.List<ListItem> = when {
                    searching -> items.filter {
                        it is ListItem.Account && it.account.name.contains(accountSearch.trim(), ignoreCase = true)
                    }
                    full -> shownItems
                    else -> shownItems.take(ACCOUNT_ROWS_ON_HOME)
                }
                items(shown, key = { (if (it is ListItem.Account) ACCOUNT_KEY else DIVIDER_KEY) + it.id }) { item ->
                    Box(modifier = Modifier.dropMarker(item.id == markAbove, item.id == markBelow, markColor)) {
                        when (item) {
                            is ListItem.Account -> {
                                val account = item.account
                                val edit = swipeEdit { onEditAccount(account.id) }
                                SwipeRow(
                                    leading = listOf(edit),
                                    trailing = listOfNotNull(
                                        swipeDelete { accountToDelete = account }.takeIf { account.id in deletable },
                                        edit,
                                    ),
                                ) {
                                    CompactAccountRow(account) { onOpenAccount(account.id) }
                                }
                            }
                            is ListItem.Divider -> {
                                val divider = item.divider
                                val edit = swipeEdit { editedDividerId = divider.id }
                                val remove = swipeDelete {
                                    scope.launch {
                                        val removed = withContext(Dispatchers.IO) {
                                            repository.deleteDivider(divider.id, System.currentTimeMillis())
                                        }
                                        val result = snackbar.showSnackbar(
                                            "Divider deleted; its accounts stay",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Long,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            withContext(Dispatchers.IO) {
                                                repository.restoreDivider(removed, System.currentTimeMillis())
                                            }
                                        }
                                    }
                                }
                                SwipeRow(leading = listOf(edit), trailing = listOf(remove, edit)) {
                                    DividerRow(
                                        divider,
                                        members[divider.id].orEmpty(),
                                        closed = divider.id in closedGroups,
                                    ) { toggleGroup(divider.id) }
                                }
                            }
                        }
                    }
                }
                if (full) {
                    if (!searching) {
                        item(key = SPARE_DIVIDER_KEY) {
                            Text(
                                "Divider: long-press and drag into the list\n(or tap to add it at the end)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                repository.createDivider(items.size, target, System.currentTimeMillis())
                                            }
                                        }
                                    }
                                    .testTag("spare_divider")
                                    .padding(12.dp),
                            )
                        }
                    }
                    item(key = "add_account") {
                        TextButton(onClick = onAddAccount, modifier = Modifier.padding(horizontal = 8.dp).testTag("add_account")) {
                            Text("Add account")
                        }
                    }
                } else if (shownItems.size > ACCOUNT_ROWS_ON_HOME) {
                    item(key = "more_accounts") {
                        TextButton(
                            onClick = { sectionName = HomeSection.ACCOUNTS.name },
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) { Text("Show all accounts") }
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
            dragState.drag?.let { drag ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .offset { IntOffset(48, (drag.y - 60f).toInt()) },
                ) { Text(drag.label, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) }
            }
        }
    }

    editedDividerId?.let { id ->
        dividers.firstOrNull { it.id == id }?.let { divider ->
            key(id) { DividerDialog(repository, divider) { editedDividerId = null } }
        }
    }

    accountToDelete?.let { account ->
        AlertDialog(
            onDismissRequest = { accountToDelete = null },
            title = { Text("Delete \"${account.name}\"?") },
            text = { Text("This account has no entries. Deleting it can't be undone, but you can add it again any time.") },
            confirmButton = {
                TextButton(onClick = {
                    accountToDelete = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { repository.deleteAccount(account.id, System.currentTimeMillis()) }
                        } catch (e: Exception) {
                            snackbar.showSnackbar(e.message ?: "Couldn't delete the account.")
                        }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { accountToDelete = null }) { Text("Cancel") } },
        )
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
            AccountBadge(account.iconKey, account.colorKey)
            Spacer(Modifier.width(12.dp))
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
