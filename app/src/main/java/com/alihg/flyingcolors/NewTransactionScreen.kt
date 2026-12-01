package com.alihg.flyingcolors

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.CategoryEntity
import com.alihg.flyingcolors.data.EntryDraft
import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.MAX_CATEGORY_NAME_LENGTH
import com.alihg.flyingcolors.data.MAX_NOTE_LENGTH
import com.alihg.flyingcolors.rates.RateSources
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/** What the page asks the app to save. Amounts are positive minor units; dates are epoch ms. */
sealed interface RecordRequest {
    /** The account chosen on the page (it can differ from the one the page was opened with). */
    val accountId: String
    val note: String
    val occurredAtEpochMs: Long

    data class Entry(
        override val accountId: String,
        val kind: EntryKind,
        val amountMinor: Long,
        val categoryId: String?,
        override val note: String,
        override val occurredAtEpochMs: Long,
    ) : RecordRequest

    data class Transfer(
        override val accountId: String,
        val toAccountId: String,
        val sentMinor: Long,
        val receivedMinor: Long,
        override val note: String,
        override val occurredAtEpochMs: Long,
    ) : RecordRequest
}

/** The three tabs on the page. */
private enum class Mode(val label: String) { TRANSFER("Transfer"), EXPENSE("Expenses"), INCOME("Incomes") }

/** The keypad while it's open: which number it edits, what's been typed, and why it can't be left. */
private data class Editing(val field: AmountField, val keypad: Keypad, val error: String? = null)

private const val RATE_KEYPAD_DECIMALS = 8

/** Minor units -> editable text, e.g. 1525 USD -> "15.25". */
private fun minorToText(minor: Long, currencyCode: String): String =
    BigDecimal.valueOf(minor, fractionDigits(currencyCode)).toPlainString()

private val dialogDateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/**
 * The full-screen "New transaction" page: record an expense, an income, or a transfer from [account].
 * Amounts are typed on a built-in calculator keypad. For a transfer between currencies the exchange rate
 * (yours, or else the downloaded one) is shown and fills in the received amount; either can be changed
 * for this transfer only (see [transferQuote]). [draft] prefills everything for "Copy".
 * It covers the current screen, which keeps its state underneath.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun NewTransactionScreen(
    initialAccount: AccountEntity,
    allAccounts: List<AccountEntity>,
    categoriesFor: (EntryKind) -> Flow<List<CategoryEntity>>,
    onCreateCategory: suspend (name: String, kind: EntryKind) -> CategoryEntity,
    onDismiss: () -> Unit,
    onSave: suspend (RecordRequest) -> Unit,
    draft: EntryDraft? = null,
) {
    val zone = ZoneId.systemDefault()
    var sourceId by remember { mutableStateOf(initialAccount.id) }
    var pickingAccount by remember { mutableStateOf(false) }
    val account = allAccounts.firstOrNull { it.id == sourceId } ?: initialAccount
    val others = allAccounts.filter { it.id != account.id }
    var mode by remember {
        mutableStateOf(
            when (draft?.kind) {
                EntryKind.INCOME -> Mode.INCOME
                EntryKind.TRANSFER_OUT -> Mode.TRANSFER
                else -> Mode.EXPENSE
            },
        )
    }
    // No destination is chosen for the user; only a copy brings one with it.
    var toAccountId by remember { mutableStateOf(draft?.toAccountId) }
    var values by remember {
        mutableStateOf(
            FormValues(
                amount = draft?.let { minorToText(it.amountMinor, account.currencyCode) } ?: "",
                // A copied transfer keeps the amount that was received.
                basis = draft?.receivedMinor?.let { minor ->
                    others.firstOrNull { it.id == draft.toAccountId }
                        ?.let { TransferBasis.CustomReceived(minorToText(minor, it.currencyCode)) }
                } ?: TransferBasis.DefaultRate,
            ),
        )
    }
    var editing by remember {
        mutableStateOf(
            if (draft == null) {
                Editing(AmountField.SENT, Keypad.startingWith("", fractionDigits(account.currencyCode)))
            } else {
                null
            },
        )
    }
    var rateFlip by remember { mutableStateOf<Boolean?>(null) }
    var note by remember { mutableStateOf(draft?.note ?: "") }
    var categoryId by remember { mutableStateOf(draft?.categoryId) }
    var categorySearch by remember { mutableStateOf("") }
    // Editing keeps the entry's own date and time unless they're changed. Its account and type are fixed.
    val isEdit = draft?.editingEntryId != null
    val original = remember {
        draft?.occurredAtEpochMs?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }
    }
    var date by remember { mutableStateOf(original?.toLocalDate() ?: LocalDate.now(zone)) }
    var time by remember {
        mutableStateOf((original?.toLocalTime() ?: LocalTime.now(zone)).truncatedTo(ChronoUnit.MINUTES))
    }
    var datePicked by remember { mutableStateOf(false) }
    var timePicked by remember { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }
    var pickingTime by remember { mutableStateOf(false) }
    var addingCategory by remember { mutableStateOf(false) }
    var newCategoryName by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val sources = LocalRateSources.current
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val timeFormat = DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a")

    val toAccount = others.firstOrNull { it.id == toAccountId }
    val crossCurrency = mode == Mode.TRANSFER && toAccount != null && toAccount.currencyCode != account.currencyCode

    fun quoteFor(form: FormValues): TransferQuote? = if (crossCurrency) {
        transferQuote(
            parseAmount(form.amount, account.currencyCode).minor,
            account.currencyCode, toAccount!!.currencyCode, sources, form.basis, rateFlip,
        )
    } else {
        null
    }

    /** True when [form] can be saved as it stands. */
    fun isComplete(form: FormValues): Boolean =
        parseAmount(form.amount, account.currencyCode).minor != null &&
            (mode != Mode.TRANSFER || (toAccount != null && (!crossCurrency || quoteFor(form)?.receivedMinor != null)))

    // While the keypad is open the other fields follow what's being typed.
    val rateInverted = quoteFor(values)?.rateInverted ?: false
    val shownValues = editing?.let { previewKeypad(values, it.field, it.keypad, rateInverted) } ?: values
    val quote = quoteFor(shownValues)

    /** Leaves the keypad, keeping what was typed. Returns the values, or null if the entry isn't usable. */
    fun commitEditing(): FormValues? {
        val current = editing ?: return values
        return when (val commit = commitKeypad(values, current.field, current.keypad, rateInverted)) {
            is KeypadCommit.Applied -> {
                values = commit.values
                editing = null
                commit.values
            }
            is KeypadCommit.Blocked -> {
                editing = current.copy(error = commit.message)
                null
            }
        }
    }

    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun openKeypad(field: AmountField) {
        if (editing?.field == field) return
        val committed = commitEditing() ?: return
        keyboard?.hide()
        focusManager.clearFocus()
        val current = quoteFor(committed)
        editing = Editing(
            field,
            when (field) {
                AmountField.SENT -> Keypad.startingWith(committed.amount, fractionDigits(account.currencyCode))
                AmountField.RATE -> Keypad.startingWith(current?.rateText ?: "", RATE_KEYPAD_DECIMALS)
                AmountField.RECEIVED ->
                    Keypad.startingWith(current?.receivedText ?: "", fractionDigits(toAccount!!.currencyCode))
            },
        )
        saveError = null
    }

    fun save() {
        if (saving) return
        // Anything still on the keypad is applied first; the value from before the edit is never saved.
        val form = commitEditing() ?: return
        if (!isComplete(form)) return
        val sent = checkNotNull(parseAmount(form.amount, account.currencyCode).minor)
        // Unless a time was picked, use the time of saving (with seconds), so entries keep the order they were made in.
        val keptDate = draft?.occurredAtEpochMs?.takeIf { !datePicked && !timePicked }
        val occurredAt = keptDate
            ?: date.atTime(if (timePicked) time else original?.toLocalTime() ?: LocalTime.now(zone))
                .atZone(zone).toInstant().toEpochMilli()
        val request = if (mode == Mode.TRANSFER) {
            RecordRequest.Transfer(
                accountId = account.id,
                toAccountId = checkNotNull(toAccount).id,
                sentMinor = sent,
                receivedMinor = if (crossCurrency) checkNotNull(quoteFor(form)?.receivedMinor) else sent,
                note = note,
                occurredAtEpochMs = occurredAt,
            )
        } else {
            val kind = if (mode == Mode.INCOME) EntryKind.INCOME else EntryKind.EXPENSE
            RecordRequest.Entry(account.id, kind, sent, categoryId, note, occurredAt)
        }
        saving = true
        scope.launch {
            try {
                onSave(request)
            } catch (e: Exception) {
                saveError = e.message ?: "Couldn't save."
                saving = false
            }
        }
    }

    val canSave = !saving && (editing != null || isComplete(values))

    val entryKind = if (mode == Mode.INCOME) EntryKind.INCOME else EntryKind.EXPENSE
    val categories by remember(entryKind) { categoriesFor(entryKind) }.collectAsState(initial = emptyList())
    val shownCategories = categories.filter { it.name.contains(categorySearch.trim(), ignoreCase = true) }
    val trimmedNewName = newCategoryName.trim()
    val newNameError = if (trimmedNewName.isNotEmpty() && categories.any { it.name.equals(trimmedNewName, ignoreCase = true) }) {
        "That category already exists."
    } else {
        null
    }

    // Back closes the keypad first (discarding what's on it), then the page.
    BackHandler {
        if (editing != null) editing = null else if (!saving) onDismiss()
    }

    // Drawn over the current screen in the same window, so that screen keeps its state. (A separate
    // dialog window can't see the system bars on this Android version, and cut off the keypad.)
    Surface(modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        Scaffold(
            modifier = Modifier.safeDrawingPadding(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    title = {
                        Text(
                            when {
                                isEdit -> "Edit transaction"
                                draft != null -> "Copy transaction"
                                else -> "New transaction"
                            },
                        )
                    },
                    navigationIcon = {
                        IconButton(enabled = !saving, onClick = onDismiss, modifier = Modifier.testTag("transaction_close")) {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    },
                    actions = {
                        IconButton(enabled = canSave, onClick = { save() }, modifier = Modifier.testTag("transaction_save")) {
                            Icon(Icons.Filled.Check, contentDescription = "Save")
                        }
                    },
                )
            },
            bottomBar = {
                editing?.let { current ->
                    KeypadPanel(
                        editing = current,
                        onKey = { editing = current.copy(keypad = current.keypad.press(it), error = null) },
                        onCancel = { editing = null },
                        onApply = { commitEditing() },
                    )
                }
            },
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // The account and amounts stay put, so the keypad never hides them.
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                // Editing keeps the entry's account; otherwise tap to choose another.
                                .clickable(enabled = !isEdit) { if (commitEditing() != null) pickingAccount = true }
                                .testTag("source_account")
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            AccountBadge(account.iconKey, account.colorKey, size = 28.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(account.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Text(formatMoney(account.balanceMinor, account.currencyCode))
                        }
                    }
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        AmountRow(
                            label = if (crossCurrency) "Sent" else "Amount",
                            text = editing.textFor(AmountField.SENT, shownValues.amount),
                            currency = account.currencyCode,
                            active = editing?.field == AmountField.SENT,
                            tag = "transaction_amount",
                            onClick = { openKeypad(AmountField.SENT) },
                        )
                        parseAmount(shownValues.amount, account.currencyCode).error?.let { Hint(it, isError = true) }
                        if (quote != null) {
                            val from = account.currencyCode
                            val to = toAccount!!.currencyCode
                            val base = if (quote.rateInverted) to else from
                            val priced = if (quote.rateInverted) from else to
                            HorizontalDivider()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = {
                                        val inverted = quote.rateInverted
                                        if (commitEditing() != null) rateFlip = !inverted
                                    },
                                    modifier = Modifier.padding(start = 4.dp).testTag("transfer_rate_flip"),
                                ) { Text("$base/$priced  ⇄") }
                                Text(
                                    editing.textFor(AmountField.RATE, quote.rateText).ifEmpty { "Tap to enter" },
                                    textAlign = TextAlign.End,
                                    modifier = Modifier
                                        .weight(1f)
                                        .background(fieldColor(editing?.field == AmountField.RATE))
                                        .clickable { openKeypad(AmountField.RATE) }
                                        .testTag("transfer_rate")
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.weight(1f)) {
                                    val meaning = if (quote.rateText.isEmpty()) "" else "1 $base = ${quote.rateText} $priced · "
                                    Hint(
                                        quote.rateError ?: (meaning + rateSourceText(quote.source, sources)),
                                        isError = quote.rateError != null,
                                    )
                                }
                                if (shownValues.basis != TransferBasis.DefaultRate) {
                                    TextButton(
                                        onClick = {
                                            editing = null
                                            values = values.copy(basis = TransferBasis.DefaultRate)
                                        },
                                        modifier = Modifier.testTag("transfer_rate_reset"),
                                    ) { Text("Use default") }
                                }
                            }
                            HorizontalDivider()
                            AmountRow(
                                label = "Received",
                                text = editing.textFor(AmountField.RECEIVED, quote.receivedText),
                                currency = to,
                                active = editing?.field == AmountField.RECEIVED,
                                tag = "transfer_received",
                                onClick = { openKeypad(AmountField.RECEIVED) },
                            )
                            quote.receivedError?.let { Hint(it, isError = true) }
                        }
                    }
                    saveError?.let { Hint(it, isError = true) }

                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(bottom = 96.dp),
                    ) {
                        item(key = "when") {
                            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                                TextButton(
                                    onClick = { if (commitEditing() != null) pickingDate = true },
                                    modifier = Modifier.testTag("entry_date"),
                                ) {
                                    Icon(Icons.Filled.DateRange, contentDescription = "Date")
                                    Spacer(Modifier.width(8.dp))
                                    Text(dialogDateFormat.format(date) + if (date == LocalDate.now(zone)) " (today)" else "")
                                }
                                Spacer(Modifier.weight(1f))
                                TextButton(
                                    onClick = { if (commitEditing() != null) pickingTime = true },
                                    modifier = Modifier.testTag("entry_time"),
                                ) { Text("Time " + timeFormat.format(time)) }
                            }
                        }
                        item(key = "note") {
                            OutlinedTextField(
                                value = note,
                                onValueChange = { note = it.take(MAX_NOTE_LENGTH); saveError = null },
                                placeholder = { Text("Comment (optional)") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp)
                                    .onFocusChanged {
                                        if (it.isFocused && editing != null && commitEditing() == null) {
                                            focusManager.clearFocus()
                                        }
                                    }
                                    .testTag("transaction_note"),
                            )
                        }
                        item(key = "tabs") {
                            TabRow(
                                selectedTabIndex = mode.ordinal,
                                modifier = Modifier.padding(top = 8.dp).testTag("transaction_kind"),
                            ) {
                                Mode.entries.forEach { option ->
                                    Tab(
                                        selected = mode == option,
                                        enabled = if (isEdit) {
                                            option == mode
                                        } else {
                                            option != Mode.TRANSFER || others.isNotEmpty()
                                        },
                                        onClick = {
                                            if (mode != option && commitEditing() != null) {
                                                mode = option
                                                categoryId = null // categories belong to one kind; transfers have none
                                                categorySearch = ""
                                                addingCategory = false
                                                saveError = null
                                            }
                                        },
                                        text = { Text(option.label) },
                                    )
                                }
                            }
                        }
                        if (mode == Mode.TRANSFER) {
                            items(others, key = { "to_" + it.id }) { option ->
                                ChoiceRow(
                                    name = option.name,
                                    detail = formatMoney(option.balanceMinor, option.currencyCode),
                                    selected = option.id == toAccountId,
                                    tag = "transfer_to",
                                    account = option,
                                    onClick = {
                                        val committed = commitEditing()
                                        if (committed != null && option.id != toAccountId) {
                                            toAccountId = option.id
                                            // A rate typed for one pair of currencies doesn't fit another.
                                            values = committed.copy(basis = TransferBasis.DefaultRate)
                                            rateFlip = null
                                            saveError = null
                                        }
                                    },
                                )
                            }
                        } else {
                            item(key = "search") {
                                OutlinedTextField(
                                    value = categorySearch,
                                    onValueChange = { categorySearch = it },
                                    placeholder = { Text("Search categories") },
                                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                        .onFocusChanged {
                                            if (it.isFocused && editing != null && commitEditing() == null) {
                                                focusManager.clearFocus()
                                            }
                                        }
                                        .testTag("category_search"),
                                )
                            }
                            items(shownCategories, key = { "category_" + it.id }) { category ->
                                ChoiceRow(
                                    name = category.name,
                                    detail = null,
                                    selected = category.id == categoryId,
                                    tag = "category_row",
                                    onClick = {
                                        if (commitEditing() != null) {
                                            categoryId = if (categoryId == category.id) null else category.id
                                        }
                                    },
                                )
                            }
                            item(key = "add_category") {
                                if (addingCategory) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    ) {
                                        OutlinedTextField(
                                            value = newCategoryName,
                                            onValueChange = { newCategoryName = it.take(MAX_CATEGORY_NAME_LENGTH) },
                                            label = { Text("New ${entryKind.label().lowercase()} category") },
                                            singleLine = true,
                                            isError = newNameError != null,
                                            supportingText = newNameError?.let { { Text(it) } },
                                            keyboardOptions = KeyboardOptions(
                                                capitalization = KeyboardCapitalization.Sentences,
                                            ),
                                            modifier = Modifier.weight(1f).testTag("new_category_name"),
                                        )
                                        TextButton(
                                            enabled = trimmedNewName.isNotEmpty() && newNameError == null && !saving,
                                            onClick = {
                                                scope.launch {
                                                    try {
                                                        val created = onCreateCategory(trimmedNewName, entryKind)
                                                        categoryId = created.id
                                                        categorySearch = ""
                                                        addingCategory = false
                                                        newCategoryName = ""
                                                    } catch (e: Exception) {
                                                        saveError = "Couldn't add the category."
                                                    }
                                                }
                                            },
                                        ) { Text("Add") }
                                    }
                                } else {
                                    TextButton(
                                        onClick = {
                                            if (commitEditing() != null) {
                                                addingCategory = true
                                                newCategoryName = ""
                                            }
                                        },
                                        modifier = Modifier.padding(horizontal = 8.dp).testTag("new_category"),
                                    ) { Text("+ Add category") }
                                }
                            }
                        }
                    }
                }

                // The second pair of cancel and save buttons, within thumb's reach.
                if (editing == null && !WindowInsets.isImeVisible) {
                    FloatingActionButton(
                        onClick = { if (!saving) onDismiss() },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.align(Alignment.BottomStart).padding(20.dp),
                    ) { Icon(Icons.Filled.Close, contentDescription = "Cancel transaction") }
                    FloatingActionButton(
                        onClick = { if (canSave) save() },
                        containerColor = if (canSave) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
                    ) { Icon(Icons.Filled.Check, contentDescription = "Save transaction") }
                }
            }
        }
    }

    if (pickingAccount) {
        AlertDialog(
            onDismissRequest = { pickingAccount = false },
            title = { Text("Account") },
            text = {
                LazyColumn {
                    items(allAccounts, key = { "from_" + it.id }) { option ->
                        ChoiceRow(
                            name = option.name,
                            detail = formatMoney(option.balanceMinor, option.currencyCode),
                            selected = option.id == account.id,
                            tag = "from_account",
                            account = option,
                            onClick = {
                                pickingAccount = false
                                if (option.id != account.id) {
                                    sourceId = option.id
                                    if (toAccountId == option.id) toAccountId = null
                                    // The old rate or received amount belonged to the old pair of currencies.
                                    values = values.copy(basis = TransferBasis.DefaultRate)
                                    rateFlip = null
                                    saveError = null
                                }
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingAccount = false }) { Text("Cancel") } },
        )
    }

    if (pickingDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    // The picker works in UTC calendar days.
                    state.selectedDateMillis?.let {
                        val chosen = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        if (chosen != date) {
                            date = chosen
                            datePicked = true
                        }
                    }
                    pickingDate = false
                }, modifier = Modifier.testTag("entry_date_ok")) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }) { Text("Cancel") } },
        ) {
            DatePicker(state = state)
        }
    }

    if (pickingTime) {
        val state = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute, is24Hour = is24Hour)
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            confirmButton = {
                TextButton(onClick = {
                    time = LocalTime.of(state.hour, state.minute)
                    timePicked = true
                    pickingTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text("Cancel") } },
            text = { TimePicker(state = state) },
        )
    }
}

/** The typed expression while this field is on the keypad, otherwise [value]. */
private fun Editing?.textFor(field: AmountField, value: String): String =
    if (this != null && this.field == field && keypad.touched) keypad.display else value

@Composable
private fun fieldColor(active: Boolean): Color =
    if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent

@Composable
private fun AmountRow(
    label: String,
    text: String,
    currency: String,
    active: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(fieldColor(active))
            .clickable(onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(
            text.ifEmpty { "0" },
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(currency)
    }
}

@Composable
private fun Hint(text: String, isError: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

/** A tappable account or category in the list, ticked when chosen. */
@Composable
private fun ChoiceRow(
    name: String,
    detail: String?,
    selected: Boolean,
    tag: String,
    account: AccountEntity? = null,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).testTag(tag)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp),
        ) {
            account?.let {
                AccountBadge(it.iconKey, it.colorKey, size = 32.dp)
                Spacer(Modifier.width(12.dp))
            }
            Text(name, modifier = Modifier.weight(1f))
            detail?.let { Text(it) }
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "$name selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun KeypadPanel(editing: Editing, onKey: (Char) -> Unit, onCancel: () -> Unit, onApply: () -> Unit) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = onCancel, modifier = Modifier.testTag("keypad_cancel")) { Text("Cancel") }
                // The running result, or why the entry can't be used yet.
                val result = editing.keypad.result()
                val isCalculation = editing.keypad.expression.any { it in "+-*/" }
                Text(
                    editing.error ?: if (isCalculation && result is KeypadResult.Value) "= " + result.text else "",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (editing.error != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onApply, modifier = Modifier.testTag("keypad_apply")) { Text("Apply") }
            }
            Row {
                KeypadKey("÷", "divide") { onKey('/') }
                KeypadKey("×", "times") { onKey('*') }
                KeypadKey("+", "plus") { onKey('+') }
                KeypadKey("−", "minus") { onKey('-') }
                KeypadKey("=", "equals") { onKey('=') }
            }
            listOf("789", "456", "123").forEach { digits ->
                Row { digits.forEach { digit -> KeypadKey(digit.toString(), digit.toString()) { onKey(digit) } } }
            }
            Row {
                KeypadKey(".", "point", enabled = editing.keypad.decimals > 0) { onKey('.') }
                KeypadKey("0", "0") { onKey('0') }
                KeypadKey("⌫", "delete") { onKey(Keypad.BACKSPACE) }
            }
        }
    }
}

@Composable
private fun RowScope.KeypadKey(label: String, name: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.weight(1f).height(52.dp).semantics { contentDescription = "Key $name" },
    ) { Text(label, style = MaterialTheme.typography.titleLarge) }
}

private fun rateSourceText(source: QuoteSource, sources: RateSources): String = when (source) {
    QuoteSource.YOUR_RATE -> "Your rate from Settings"
    QuoteSource.ONLINE_RATE -> "Online rate" + (
        sources.table?.let {
            ", updated " + dialogDateFormat.format(
                Instant.ofEpochMilli(it.providerUpdatedAtEpochMs).atZone(ZoneId.systemDefault()).toLocalDate(),
            )
        } ?: ""
        )
    QuoteSource.TYPED_RATE -> "Changed for this transfer only"
    QuoteSource.FROM_RECEIVED -> "Worked out from the amount received"
    QuoteSource.NO_RATE -> "No rate available. Type one, or the amount received."
}
