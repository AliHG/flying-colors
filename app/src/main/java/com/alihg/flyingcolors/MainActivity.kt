package com.alihg.flyingcolors

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.LedgerDatabaseFactory
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.MAX_ACCOUNT_NAME_LENGTH
import com.alihg.flyingcolors.data.MAX_NOTE_LENGTH
import com.alihg.flyingcolors.data.isValidCurrencyCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Draws behind the system bars and picks status-bar icon colors that match the theme.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val database = LedgerDatabaseFactory(applicationContext).create()
        val repository = LedgerRepository(database)
        setContent { FlyingColorsApp(repository, database.ledgerDao().observeAccounts()) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FlyingColorsApp(
    repository: LedgerRepository,
    accounts: Flow<List<AccountEntity>>,
) {
    val accountList by accounts.collectAsState(initial = emptyList())
    var showAddAccount by remember { mutableStateOf(false) }
    var transactionAccount by remember { mutableStateOf<AccountEntity?>(null) }

    // Check the database itself, not the Flow's initial empty list, so restarts don't add duplicates.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            repository.ensureDefaultAccount(System.currentTimeMillis())
        }
    }

    val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = colors) {
        Scaffold(topBar = { TopAppBar(title = { Text("Flying Colors") }) }) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text("Local-first ledger", style = MaterialTheme.typography.titleLarge)
                    Text("Encrypted local data. Currency rates and backup come next.")
                }
                items(accountList, key = { it.id }) { account ->
                    AccountCard(account, onRecordTransaction = { transactionAccount = account })
                }
                item {
                    Button(
                        onClick = { showAddAccount = true },
                        modifier = Modifier.testTag("add_account"),
                    ) {
                        Text("Add account")
                    }
                }
            }
        }

        if (showAddAccount) {
            AddAccountDialog(
                existingNames = accountList.map { it.name.lowercase() }.toSet(),
                onDismiss = { showAddAccount = false },
                onCreate = { name, currency ->
                    withContext(Dispatchers.IO) {
                        repository.createAccount(name, currency, System.currentTimeMillis())
                    }
                    showAddAccount = false
                },
            )
        }

        transactionAccount?.let { account ->
            RecordTransactionDialog(
                account = account,
                onDismiss = { transactionAccount = null },
                onSave = { amountMinor, note ->
                    withContext(Dispatchers.IO) {
                        repository.recordEntry(
                            accountId = account.id,
                            amountMinor = amountMinor,
                            currencyCode = account.currencyCode,
                            note = note,
                            nowEpochMs = System.currentTimeMillis(),
                        )
                    }
                    transactionAccount = null
                },
            )
        }
    }
}

@Composable
private fun AddAccountDialog(
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onCreate: suspend (name: String, currencyCode: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("USD") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val trimmedName = name.trim()
    val nameError = when {
        trimmedName.isEmpty() -> null // don't nag before the user types
        trimmedName.lowercase() in existingNames -> "You already have an account with this name."
        else -> null
    }
    val currencyError = when {
        currency.length < 3 -> null
        !isValidCurrencyCode(currency) -> "Unknown currency code."
        else -> null
    }
    val canSave = !saving && trimmedName.isNotEmpty() && nameError == null &&
        currency.length == 3 && currencyError == null

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("New account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_ACCOUNT_NAME_LENGTH); saveError = null },
                    label = { Text("Name") },
                    placeholder = { Text("e.g. Bank, Wallet, Savings") },
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = nameError?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth().testTag("account_name"),
                )
                OutlinedTextField(
                    value = currency,
                    onValueChange = { input ->
                        currency = input.filter { it.isLetter() }.uppercase().take(3)
                        saveError = null
                    },
                    label = { Text("Currency") },
                    singleLine = true,
                    isError = currencyError != null,
                    supportingText = {
                        Text(currencyError ?: "3-letter code, e.g. USD, EUR, EGP, SAR")
                    },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.fillMaxWidth().testTag("account_currency"),
                )
                saveError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            onCreate(trimmedName, currency)
                        } catch (e: Exception) {
                            saveError = e.message ?: "Couldn't save the account."
                            saving = false
                        }
                    }
                },
                modifier = Modifier.testTag("account_save"),
            ) { Text("Add") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun AccountCard(account: AccountEntity, onRecordTransaction: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(account.name, style = MaterialTheme.typography.titleMedium)
            Text(formatMoney(account.balanceMinor, account.currencyCode))
            Button(
                onClick = onRecordTransaction,
                modifier = Modifier.padding(top = 12.dp).testTag("record_transaction_${account.id}"),
            ) { Text("Record transaction") }
        }
    }
}

@Composable
private fun RecordTransactionDialog(
    account: AccountEntity,
    onDismiss: () -> Unit,
    onSave: suspend (amountMinor: Long, note: String) -> Unit,
) {
    var amount by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var isIncome by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val parsedMinor = amountToMinor(amount, account.currencyCode)
    val canSave = !saving && parsedMinor != null && parsedMinor > 0

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Record transaction") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(account.name + " · " + account.currencyCode)
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it; saveError = null },
                    label = { Text("Amount") },
                    placeholder = { Text("0.00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    isError = amount.isNotEmpty() && parsedMinor == null,
                    supportingText = {
                        if (amount.isNotEmpty() && parsedMinor == null) Text("Enter a positive amount.")
                    },
                    modifier = Modifier.fillMaxWidth().testTag("transaction_amount"),
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(MAX_NOTE_LENGTH); saveError = null },
                    label = { Text("Note") },
                    placeholder = { Text("Optional") },
                    modifier = Modifier.fillMaxWidth().testTag("transaction_note"),
                )
                Button(
                    onClick = { isIncome = !isIncome },
                    modifier = Modifier.testTag("transaction_type"),
                ) { Text(if (isIncome) "Income" else "Expense") }
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            val signedAmount = checkNotNull(parsedMinor).let { if (isIncome) it else -it }
                            onSave(signedAmount, note)
                        } catch (e: Exception) {
                            saveError = e.message ?: "Couldn't save the transaction."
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
}

/** Turns stored minor units into display money, e.g. 1050 + USD -> "$10.50", 1050 + JPY -> "¥1,050". */
private fun formatMoney(amountMinor: Long, currencyCode: String): String {
    val currency = runCatching { Currency.getInstance(currencyCode) }.getOrNull()
        ?: return "$amountMinor $currencyCode"
    val digits = currency.defaultFractionDigits.coerceAtLeast(0)
    val format = NumberFormat.getCurrencyInstance().apply {
        this.currency = currency
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }
    return format.format(BigDecimal.valueOf(amountMinor, digits))
}

private fun amountToMinor(input: String, currencyCode: String): Long? = runCatching {
    val currency = Currency.getInstance(currencyCode)
    val fractionDigits = currency.defaultFractionDigits.coerceAtLeast(0)
    // Many keyboards/locales type "10,50"; accept a comma as the decimal separator.
    BigDecimal(input.trim().replace(',', '.'))
        .movePointRight(fractionDigits)
        .longValueExact()
        .takeIf { it > 0L }
}.getOrNull()
