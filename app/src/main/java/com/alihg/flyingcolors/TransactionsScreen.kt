package com.alihg.flyingcolors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.isTransfer
import com.alihg.flyingcolors.data.CategoryEntity
import com.alihg.flyingcolors.data.CategoryFilter
import com.alihg.flyingcolors.data.CurrencyTotals
import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.TRANSACTIONS_LIMIT
import com.alihg.flyingcolors.data.TransactionFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Date ranges offered as one tap. CUSTOM uses a date-range picker. */
enum class PeriodPreset(val label: String) {
    ALL("All time"),
    THIS_MONTH("This month"),
    LAST_MONTH("Last month"),
    LAST_3_MONTHS("Last 3 months"),
    THIS_YEAR("This year"),
    CUSTOM("Custom…"),
}

/** [start, end) in epoch ms for a preset, in [zone]. For CUSTOM, [customFrom]/[customTo] are inclusive dates. */
fun periodRange(
    preset: PeriodPreset,
    today: LocalDate,
    zone: ZoneId,
    customFrom: LocalDate? = null,
    customTo: LocalDate? = null,
): Pair<Long, Long> {
    fun ms(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val monthStart = today.withDayOfMonth(1)
    return when (preset) {
        PeriodPreset.ALL -> Long.MIN_VALUE to Long.MAX_VALUE
        PeriodPreset.THIS_MONTH -> ms(monthStart) to ms(monthStart.plusMonths(1))
        PeriodPreset.LAST_MONTH -> ms(monthStart.minusMonths(1)) to ms(monthStart)
        PeriodPreset.LAST_3_MONTHS -> ms(monthStart.minusMonths(2)) to ms(monthStart.plusMonths(1))
        PeriodPreset.THIS_YEAR -> ms(today.withDayOfYear(1)) to ms(today.withDayOfYear(1).plusYears(1))
        PeriodPreset.CUSTOM -> {
            val from = customFrom ?: today
            val to = customTo ?: from
            ms(minOf(from, to)) to ms(maxOf(from, to).plusDays(1))
        }
    }
}

/**
 * Every entry across all accounts, newest first, with search and filters. Totals are per currency
 * (amounts in different currencies are never added together here) and cover everything that matches,
 * not just the rows on screen. Tapping a row opens the same details view as on an account page,
 * including Reverse.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionsScreen(
    repository: LedgerRepository,
    onBack: () -> Unit,
    onCopy: (entryId: String) -> Unit = {},
    onEdit: (entryId: String) -> Unit = {},
    onOpenChangeLog: () -> Unit = {},
) {
    BackHandler(onBack = onBack)
    val snackbar = remember { SnackbarHostState() }
    val delete = rememberDeleteWithUndo(repository, snackbar)
    val zone = ZoneId.systemDefault()

    var search by rememberSaveable { mutableStateOf("") }
    var preset by rememberSaveable { mutableStateOf(PeriodPreset.ALL) }
    var customFrom by rememberSaveable { mutableStateOf<Long?>(null) } // epoch day
    var customTo by rememberSaveable { mutableStateOf<Long?>(null) }
    var accountId by rememberSaveable { mutableStateOf<String?>(null) }
    var categoryMode by rememberSaveable { mutableStateOf(0) }
    var categoryId by rememberSaveable { mutableStateOf("") }
    var kindName by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingRange by remember { mutableStateOf(false) }
    var selectedEntryId by remember { mutableStateOf<String?>(null) }

    val (from, to) = periodRange(
        preset, LocalDate.now(zone), zone,
        customFrom?.let(LocalDate::ofEpochDay), customTo?.let(LocalDate::ofEpochDay),
    )
    val category = when (categoryMode) {
        1 -> CategoryFilter.Uncategorized
        2 -> CategoryFilter.Is(categoryId)
        else -> CategoryFilter.Any
    }
    val filter = TransactionFilter(from, to, accountId, category, kindName?.let(EntryKind::valueOf), search)

    val rows by remember(filter) { repository.observeTransactions(filter) }.collectAsState(initial = null)
    val totals by remember(filter) { repository.observeTransactionTotals(filter) }.collectAsState(initial = emptyList())
    val accounts by remember { repository.observeAccounts() }.collectAsState(initial = emptyList())
    val expenseCategories by remember { repository.observeCategories(EntryKind.EXPENSE) }.collectAsState(initial = emptyList())
    val incomeCategories by remember { repository.observeCategories(EntryKind.INCOME) }.collectAsState(initial = emptyList())
    val allCategories = expenseCategories + incomeCategories

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("All transactions") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("transactions_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = onOpenChangeLog, modifier = Modifier.testTag("open_changelog")) {
                        Text("Change log")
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
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it.take(100) },
                    placeholder = { Text("Search notes, categories, accounts") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (search.isNotEmpty()) {
                            IconButton(onClick = { search = "" }) { Icon(Icons.Filled.Clear, contentDescription = "Clear search") }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("transactions_search"),
                )
            }
            item {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val periodLabel = if (preset == PeriodPreset.CUSTOM && customFrom != null) {
                        formatDay(LocalDate.ofEpochDay(customFrom!!)) + " – " + formatDay(LocalDate.ofEpochDay(customTo ?: customFrom!!))
                    } else {
                        preset.label
                    }
                    ChipMenu(
                        label = periodLabel,
                        active = preset != PeriodPreset.ALL,
                        tag = "filter_period",
                        options = PeriodPreset.entries.map { it.label to { if (it == PeriodPreset.CUSTOM) pickingRange = true else preset = it } },
                    )
                    ChipMenu(
                        label = accounts.firstOrNull { it.id == accountId }?.name ?: "All accounts",
                        active = accountId != null,
                        tag = "filter_account",
                        options = listOf("All accounts" to { accountId = null }) +
                            accounts.map { a -> "${a.name} (${a.currencyCode})" to { accountId = a.id } },
                    )
                    ChipMenu(
                        label = when (categoryMode) {
                            1 -> "Uncategorized"
                            2 -> allCategories.firstOrNull { it.id == categoryId }?.name ?: "Category"
                            else -> "All categories"
                        },
                        active = categoryMode != 0,
                        tag = "filter_category",
                        options = listOf(
                            "All categories" to { categoryMode = 0 },
                            "Uncategorized" to { categoryMode = 1 },
                        ) + allCategories.map { c: CategoryEntity ->
                            "${c.name} · ${c.kind.label().lowercase()}" to { categoryMode = 2; categoryId = c.id }
                        },
                    )
                    ChipMenu(
                        label = kindName?.let { kindFilterLabel(EntryKind.valueOf(it)) } ?: "All types",
                        active = kindName != null,
                        tag = "filter_kind",
                        options = listOf("All types" to { kindName = null }) +
                            listOf(EntryKind.EXPENSE, EntryKind.INCOME, EntryKind.TRANSFER_OUT)
                                .map { k -> kindFilterLabel(k) to { kindName = k.name } },
                    )
                }
            }
            item { TotalsSummary(totals) }

            val list = rows
            when {
                list == null -> Unit
                list.isEmpty() -> item {
                    Text(
                        "No entries match these filters.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("transactions_empty"),
                    )
                }
                else -> {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            list.forEachIndexed { index, row ->
                                if (index > 0) HorizontalDivider()
                                key(row.entry.id) {
                                    val item = row.asEntryWithCategory()
                                    SwipeableEntry(
                                        item,
                                        onCopy = { onCopy(row.entry.id) },
                                        onDelete = { delete(item) },
                                        onEdit = { onEdit(row.entry.id) },
                                    ) {
                                        EntryRow(
                                            item,
                                            onClick = { selectedEntryId = row.entry.id },
                                            accountName = row.accountName,
                                            extraSubtitle = row.accountName,
                                            // Filtered to one account, a transfer reads as money in or out of it.
                                            signedTransfer = accountId != null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (list.size >= TRANSACTIONS_LIMIT) {
                        item {
                            Text(
                                "Showing the latest $TRANSACTIONS_LIMIT. Narrow the filters to see older entries.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    rows?.firstOrNull { it.entry.id == selectedEntryId }?.let { selected ->
        EntryDetailsDialog(
            row = selected.asEntryWithCategory(),
            accountName = selected.accountName,
            onCopy = { selectedEntryId = null; onCopy(selected.entry.id) },
            onDismiss = { selectedEntryId = null },
            onEdit = { selectedEntryId = null; onEdit(selected.entry.id) },
            onDelete = { selectedEntryId = null; delete(selected.asEntryWithCategory()) },
        )
    }

    if (pickingRange) {
        val state = rememberDateRangePickerState(
            initialSelectedStartDateMillis = customFrom?.let { LocalDate.ofEpochDay(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() },
            initialSelectedEndDateMillis = customTo?.let { LocalDate.ofEpochDay(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() },
        )
        DatePickerDialog(
            onDismissRequest = { pickingRange = false },
            confirmButton = {
                TextButton(
                    enabled = state.selectedStartDateMillis != null,
                    onClick = {
                        // The picker returns UTC midnight for the chosen calendar days.
                        val start = state.selectedStartDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                        val end = state.selectedEndDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() } ?: start
                        customFrom = start?.toEpochDay()
                        customTo = end?.toEpochDay()
                        preset = PeriodPreset.CUSTOM
                        pickingRange = false
                    },
                    modifier = Modifier.testTag("range_ok"),
                ) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingRange = false }) { Text("Cancel") } },
        ) {
            DateRangePicker(state = state, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

private fun kindFilterLabel(kind: EntryKind): String = if (kind.isTransfer) "Transfers" else kind.label()

/** A filter chip that opens a menu of choices. */
@Composable
private fun ChipMenu(label: String, active: Boolean, tag: String, options: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(selected = active, onClick = { open = true }, label = { Text(label) }, modifier = Modifier.testTag(tag))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (text, action) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; action() })
            }
        }
    }
}

/** "3 entries" and, per currency, income / expenses / net. Currencies are never added together here. */
@Composable
private fun TotalsSummary(totals: List<CurrencyTotals>) {
    val count = totals.sumOf { it.entryCount }
    Card(modifier = Modifier.fillMaxWidth().testTag("transactions_totals")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (count == 1) "1 entry" else "$count entries", style = MaterialTheme.typography.labelLarge)
            totals.forEach { t ->
                Text(
                    "${t.currencyCode}: income ${formatMoney(t.incomeMinor, t.currencyCode)} · " +
                        "expenses ${formatMoney(t.expenseMinor, t.currencyCode)} · " +
                        "net ${formatSignedMoney(t.incomeMinor - t.expenseMinor, t.currencyCode)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

private val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

private fun formatDay(date: LocalDate): String = dayFormat.format(date)
