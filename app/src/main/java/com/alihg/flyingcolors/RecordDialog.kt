package com.alihg.flyingcolors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.CategoryEntity
import com.alihg.flyingcolors.data.EntryDraft
import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.MAX_CATEGORY_NAME_LENGTH
import com.alihg.flyingcolors.data.MAX_NOTE_LENGTH
import com.alihg.flyingcolors.rates.ExchangeRates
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

/** What the dialog asks the app to save. Amounts are positive minor units; dates are epoch ms. */
sealed interface RecordRequest {
    val note: String
    val occurredAtEpochMs: Long

    data class Entry(
        val kind: EntryKind,
        val amountMinor: Long,
        val categoryId: String?,
        override val note: String,
        override val occurredAtEpochMs: Long,
    ) : RecordRequest

    data class Transfer(
        val toAccountId: String,
        val sentMinor: Long,
        val receivedMinor: Long,
        override val note: String,
        override val occurredAtEpochMs: Long,
    ) : RecordRequest
}

/** The three choices at the top of the dialog. */
private enum class Mode(val label: String) { EXPENSE("Expense"), INCOME("Income"), TRANSFER("Transfer") }

/** Minor units -> editable text, e.g. 1525 USD -> "15.25". */
private fun minorToText(minor: Long, currencyCode: String): String =
    BigDecimal.valueOf(minor, fractionDigits(currencyCode)).toPlainString()

private val dialogDateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/**
 * Record an expense, an income, or a transfer from [account] to another account. Any date can be chosen
 * (default today); the time of day is taken from when it's saved. For a transfer between currencies the
 * received amount is prefilled from your rate (or the downloaded one) and can be changed to what actually
 * arrived; once you edit it, it stops following the sent amount. [draft] prefills everything for "Copy".
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RecordTransactionDialog(
    account: AccountEntity,
    allAccounts: List<AccountEntity>,
    categoriesFor: (EntryKind) -> Flow<List<CategoryEntity>>,
    onCreateCategory: suspend (name: String, kind: EntryKind) -> CategoryEntity,
    onDismiss: () -> Unit,
    onSave: suspend (RecordRequest) -> Unit,
    draft: EntryDraft? = null,
) {
    val zone = ZoneId.systemDefault()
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
    var amount by remember { mutableStateOf(draft?.let { minorToText(it.amountMinor, account.currencyCode) } ?: "") }
    var note by remember { mutableStateOf(draft?.note ?: "") }
    var categoryId by remember { mutableStateOf(draft?.categoryId) }
    var date by remember { mutableStateOf(LocalDate.now(zone)) }
    var pickingDate by remember { mutableStateOf(false) }
    var toAccountId by remember { mutableStateOf(draft?.toAccountId ?: others.firstOrNull()?.id) }
    var received by remember { mutableStateOf("") }
    var receivedEdited by remember { mutableStateOf(draft?.receivedMinor != null) }
    var addingCategory by remember { mutableStateOf(false) }
    var newCategoryName by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val toAccount = others.firstOrNull { it.id == toAccountId }
    val crossCurrency = mode == Mode.TRANSFER && toAccount != null && toAccount.currencyCode != account.currencyCode
    val sources = LocalRateSources.current

    val parsed = parseAmount(amount, account.currencyCode)
    val parsedReceived = if (crossCurrency) parseAmount(received, toAccount!!.currencyCode) else null

    // Prefill the received amount from the rate until the user types their own.
    LaunchedEffect(draft) {
        if (draft?.receivedMinor != null && draft.toAccountId != null) {
            val currency = allAccounts.firstOrNull { it.id == draft.toAccountId }?.currencyCode
            if (currency != null) received = minorToText(draft.receivedMinor, currency)
        }
    }
    LaunchedEffect(parsed.minor, toAccountId, crossCurrency, sources) {
        if (crossCurrency && !receivedEdited) {
            val sent = parsed.minor
            received = if (sent == null) {
                ""
            } else {
                ExchangeRates.convert(sent, account.currencyCode, toAccount!!.currencyCode, sources)
                    ?.let { minorToText(it.amountMinor, toAccount.currencyCode) } ?: ""
            }
        }
    }

    val entryKind = if (mode == Mode.INCOME) EntryKind.INCOME else EntryKind.EXPENSE
    val categories by remember(entryKind) { categoriesFor(entryKind) }.collectAsState(initial = emptyList())
    val trimmedNewName = newCategoryName.trim()
    val newNameError = if (trimmedNewName.isNotEmpty() && categories.any { it.name.equals(trimmedNewName, ignoreCase = true) }) {
        "That category already exists."
    } else {
        null
    }
    val canSave = !saving && parsed.minor != null && when (mode) {
        Mode.TRANSFER -> toAccount != null && (!crossCurrency || parsedReceived?.minor != null)
        else -> true
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (draft != null) "Copy entry" else "Record transaction") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(account.name + " · " + account.currencyCode)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().testTag("transaction_kind")) {
                    Mode.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = mode == option,
                            enabled = option != Mode.TRANSFER || others.isNotEmpty(),
                            onClick = {
                                if (mode != option) {
                                    mode = option
                                    categoryId = null // categories belong to one kind; transfers have none
                                    addingCategory = false
                                    saveError = null
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, Mode.entries.size),
                        ) { Text(option.label) }
                    }
                }

                if (mode == Mode.TRANSFER) {
                    AccountMenu(
                        label = "To account",
                        selected = toAccount,
                        options = others,
                        onSelected = { toAccountId = it.id; receivedEdited = false },
                    )
                }

                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it; saveError = null },
                    label = { Text(if (mode == Mode.TRANSFER) "Amount sent (${account.currencyCode})" else "Amount") },
                    placeholder = { Text("0.00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    isError = parsed.error != null,
                    supportingText = { parsed.error?.let { Text(it) } },
                    modifier = Modifier.fillMaxWidth().testTag("transaction_amount"),
                )

                if (crossCurrency) {
                    OutlinedTextField(
                        value = received,
                        onValueChange = { received = it; receivedEdited = true; saveError = null },
                        label = { Text("Amount received (${toAccount!!.currencyCode})") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        isError = parsedReceived?.error != null,
                        supportingText = {
                            Text(
                                parsedReceived?.error
                                    ?: if (receivedEdited) "As entered by you" else "From the exchange rate; change it to what actually arrived",
                            )
                        },
                        modifier = Modifier.fillMaxWidth().testTag("transfer_received"),
                    )
                }

                OutlinedButton(onClick = { pickingDate = true }, modifier = Modifier.testTag("entry_date")) {
                    Text("Date: " + dialogDateFormat.format(date) + if (date == LocalDate.now(zone)) " (today)" else "")
                }

                if (mode != Mode.TRANSFER) {
                    Text("Category (optional)", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        categories.forEach { category ->
                            FilterChip(
                                selected = categoryId == category.id,
                                onClick = { categoryId = if (categoryId == category.id) null else category.id },
                                label = { Text(category.name) },
                            )
                        }
                        FilterChip(
                            selected = addingCategory,
                            onClick = { addingCategory = !addingCategory; newCategoryName = "" },
                            label = { Text("+ New") },
                            modifier = Modifier.testTag("new_category"),
                        )
                    }
                    if (addingCategory) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = newCategoryName,
                                onValueChange = { newCategoryName = it.take(MAX_CATEGORY_NAME_LENGTH) },
                                label = { Text("New ${entryKind.label().lowercase()} category") },
                                singleLine = true,
                                isError = newNameError != null,
                                supportingText = newNameError?.let { { Text(it) } },
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                modifier = Modifier.weight(1f).testTag("new_category_name"),
                            )
                            TextButton(
                                enabled = trimmedNewName.isNotEmpty() && newNameError == null && !saving,
                                onClick = {
                                    scope.launch {
                                        try {
                                            val created = onCreateCategory(trimmedNewName, entryKind)
                                            categoryId = created.id
                                            addingCategory = false
                                            newCategoryName = ""
                                        } catch (e: Exception) {
                                            saveError = "Couldn't add the category."
                                        }
                                    }
                                },
                            ) { Text("Add") }
                        }
                    }
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(MAX_NOTE_LENGTH); saveError = null },
                    label = { Text("Note") },
                    placeholder = { Text("Optional") },
                    modifier = Modifier.fillMaxWidth().testTag("transaction_note"),
                )
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    saving = true
                    // Chosen day, current time of day: keeps same-day ordering natural.
                    val occurredAt = date.atTime(LocalTime.now(zone)).atZone(zone).toInstant().toEpochMilli()
                    val sent = checkNotNull(parsed.minor)
                    val request = when (mode) {
                        Mode.TRANSFER -> RecordRequest.Transfer(
                            toAccountId = checkNotNull(toAccount).id,
                            sentMinor = sent,
                            receivedMinor = if (crossCurrency) checkNotNull(parsedReceived?.minor) else sent,
                            note = note,
                            occurredAtEpochMs = occurredAt,
                        )
                        else -> RecordRequest.Entry(entryKind, sent, categoryId, note, occurredAt)
                    }
                    scope.launch {
                        try {
                            onSave(request)
                        } catch (e: Exception) {
                            saveError = e.message ?: "Couldn't save."
                            saving = false
                        }
                    }
                },
                modifier = Modifier.testTag("transaction_save"),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
        },
    )

    if (pickingDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    // The picker works in UTC calendar days.
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    pickingDate = false
                }, modifier = Modifier.testTag("entry_date_ok")) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingDate = false }) { Text("Cancel") } },
        ) {
            DatePicker(state = state)
        }
    }
}

@Composable
private fun AccountMenu(
    label: String,
    selected: AccountEntity?,
    options: List<AccountEntity>,
    onSelected: (AccountEntity) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("transfer_to")) {
            Text("$label: " + (selected?.let { "${it.name} (${it.currencyCode})" } ?: "choose"))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text("${option.name} (${option.currencyCode})") },
                    onClick = { onSelected(option); open = false },
                )
            }
        }
    }
}
