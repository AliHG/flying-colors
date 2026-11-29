package com.alihg.flyingcolors

import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.fragment.app.FragmentActivity
import androidx.compose.runtime.CompositionLocalProvider
import com.alihg.flyingcolors.rates.ManualRate
import com.alihg.flyingcolors.rates.RateSources
import com.alihg.flyingcolors.rates.RatesSession
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.Alignment
import com.alihg.flyingcolors.data.CategoryEntity
import com.alihg.flyingcolors.data.EntryKind
import com.alihg.flyingcolors.data.MAX_CATEGORY_NAME_LENGTH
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.MAX_ACCOUNT_NAME_LENGTH
import com.alihg.flyingcolors.data.MAX_NOTE_LENGTH
import com.alihg.flyingcolors.data.isValidCurrencyCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    private lateinit var lockSettings: AppLockSettings
    private var lockEnabled by mutableStateOf(false)
    private var locked by mutableStateOf(false)
    private var lockMessage by mutableStateOf<String?>(null)
    private var settingsMessage by mutableStateOf<String?>(null)

    /** True while the system unlock prompt is up; its PIN screen stops this activity, which isn't "leaving". */
    private var prompting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Draws behind the system bars and picks status-bar icon colors that match the theme.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        lockSettings = AppLockSettings(this)
        lockEnabled = lockSettings.enabled
        if (!lockEnabled) AppLockSession.unlocked = true
        locked = !AppLockSession.unlocked
        applySecureFlag()
        LedgerSession.start(this)
        RatesSession.start(this) // display-only exchange rates; the ledger never waits for these
        setContent { Root() }
    }

    override fun onStart() {
        super.onStart()
        val now = SystemClock.elapsedRealtime()
        if (AppLockPolicy.shouldLockOnReturn(lockEnabled, AppLockSession.backgroundedAtMs, now)) {
            AppLockSession.unlocked = false
            locked = true
        }
        AppLockSession.backgroundedAtMs = null
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !prompting && !AppLockSession.inSystemPicker) {
            AppLockSession.backgroundedAtMs = SystemClock.elapsedRealtime()
        }
    }

    private fun unlock() {
        if (prompting) return
        prompting = true
        promptForUnlock("Unlock Flying Colors") { error ->
            prompting = false
            if (error == null) {
                AppLockSession.unlocked = true
                locked = false
                lockMessage = null
            } else {
                lockMessage = error
            }
        }
    }

    /** Turning the lock on or off both require unlocking, so nobody else can switch it off. */
    private fun changeAppLock(enable: Boolean) {
        if (prompting) return
        if (enable && !canUseAppLock(this)) {
            settingsMessage = "Set up a screen lock on your phone first."
            return
        }
        prompting = true
        promptForUnlock(if (enable) "Turn on app lock" else "Turn off app lock") { error ->
            prompting = false
            if (error == null) {
                lockSettings.enabled = enable
                lockEnabled = enable
                AppLockSession.unlocked = true
                settingsMessage = null
                applySecureFlag()
            } else {
                settingsMessage = error.ifBlank { null }
            }
        }
    }

    /** With the lock on, hide content from Recent apps and block screenshots. */
    private fun applySecureFlag() {
        if (lockEnabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    @Composable
    private fun Root() {
        val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
        MaterialTheme(colorScheme = colors) {
            if (locked) {
                LockedScreen(lockMessage, onUnlock = ::unlock)
            } else {
                val state by LedgerSession.state.collectAsState()
                when (val current = state) {
                    StartupState.Opening -> OpeningScreen()
                    is StartupState.Problem -> UnlockProblemScreen(
                        problem = current.result,
                        onRetry = { LedgerSession.retry(this) },
                        onStartOver = { LedgerSession.startOver(this) },
                    )
                    is StartupState.Ready -> FlyingColorsApp(
                        repository = current.repository,
                        lockEnabled = lockEnabled,
                        lockAvailable = canUseAppLock(this),
                        lockMessage = settingsMessage,
                        onToggleLock = ::changeAppLock,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FlyingColorsApp(
    repository: LedgerRepository,
    lockEnabled: Boolean,
    lockAvailable: Boolean,
    lockMessage: String?,
    onToggleLock: (Boolean) -> Unit,
) {
    val accountList by remember { repository.observeAccounts() }.collectAsState(initial = emptyList())
    var showAddAccount by remember { mutableStateOf(false) }
    var transactionAccount by remember { mutableStateOf<AccountEntity?>(null) }
    // Survive rotation/process recreation so the user stays where they were.
    var openAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showTransactions by rememberSaveable { mutableStateOf(false) }

    // Manual rates (user data, in the ledger DB) + downloaded rates (public cache) for every converted amount.
    val manualRates by remember { repository.observeManualRates() }.collectAsState(initial = emptyList())
    val ratesState by RatesSession.state.collectAsState()
    val rateSources = remember(manualRates, ratesState.table) {
        RateSources(
            manual = manualRates.mapNotNull { r ->
                r.rate.toBigDecimalOrNull()?.let { ManualRate(r.baseCode, r.quoteCode, it) }
            },
            table = ratesState.table,
        )
    }

    CompositionLocalProvider(LocalRateSources provides rateSources) {
        val detailId = openAccountId
        if (showTransactions) {
            TransactionsScreen(repository = repository, onBack = { showTransactions = false })
        } else if (showSettings) {
            SettingsScreen(
                repository = repository,
                lockEnabled = lockEnabled,
                lockAvailable = lockAvailable,
                lockMessage = lockMessage,
                onToggleLock = onToggleLock,
                onBack = { showSettings = false },
            )
        } else if (detailId != null) {
            AccountDetailScreen(
                accountId = detailId,
                repository = repository,
                onBack = { openAccountId = null },
                onRecordTransaction = { transactionAccount = it },
            )
        } else Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Flying Colors") },
                    actions = {
                        IconButton(onClick = { showTransactions = true }, modifier = Modifier.testTag("open_transactions")) {
                            Icon(Icons.AutoMirrored.Filled.List, contentDescription = "All transactions")
                        }
                        IconButton(onClick = { showSettings = true }, modifier = Modifier.testTag("open_settings")) {
                            Icon(Icons.Filled.Settings, contentDescription = "Settings")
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
                item { TotalCard(accountList) }
                items(accountList, key = { it.id }) { account ->
                    AccountCard(
                        account,
                        onOpen = { openAccountId = account.id },
                        onRecordTransaction = { transactionAccount = account },
                    )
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
                defaultCurrency = RatesSession.state.value.mainCurrency,
                onCreate = { name, currency, showInDefault ->
                    withContext(Dispatchers.IO) {
                        repository.createAccount(name, currency, System.currentTimeMillis(), showInDefault)
                    }
                    showAddAccount = false
                },
            )
        }

        transactionAccount?.let { account ->
            RecordTransactionDialog(
                account = account,
                categoriesFor = { kind -> repository.observeCategories(kind) },
                onCreateCategory = { name, kind ->
                    withContext(Dispatchers.IO) { repository.createCategory(name, kind, System.currentTimeMillis()) }
                },
                onDismiss = { transactionAccount = null },
                onSave = { kind, amountMinor, categoryId, note ->
                    withContext(Dispatchers.IO) {
                        repository.recordEntry(
                            accountId = account.id,
                            kind = kind,
                            amountMinor = amountMinor,
                            currencyCode = account.currencyCode,
                            categoryId = categoryId,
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
    defaultCurrency: String,
    onCreate: suspend (name: String, currencyCode: String, showInDefault: Boolean) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf(defaultCurrency) }
    var showInDefault by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val trimmedName = name.trim()
    val nameError = when {
        trimmedName.isEmpty() -> null // don't nag before the user types
        trimmedName.lowercase() in existingNames -> "You already have an account with this name."
        else -> null
    }
    val canSave = !saving && trimmedName.isNotEmpty() && nameError == null && isValidCurrencyCode(currency)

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
                CurrencyPicker(
                    selected = currency,
                    onSelected = { currency = it; saveError = null },
                    label = "Currency",
                    tag = "account_currency",
                )
                ShowInDefaultCurrencyRow(currency, showInDefault) { showInDefault = it }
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
                            onCreate(trimmedName, currency, showInDefault && currency != defaultCurrency)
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
private fun AccountCard(account: AccountEntity, onOpen: () -> Unit, onRecordTransaction: () -> Unit) {
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth().testTag("account_card_${account.id}")) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(account.name, style = MaterialTheme.typography.titleMedium)
            Text(formatMoney(account.balanceMinor, account.currencyCode))
            if (account.showInDefaultCurrency) MainEquivalent(account.balanceMinor, account.currencyCode)
            Button(
                onClick = onRecordTransaction,
                modifier = Modifier.padding(top = 12.dp).testTag("record_transaction_${account.id}"),
            ) { Text("Record transaction") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RecordTransactionDialog(
    account: AccountEntity,
    categoriesFor: (EntryKind) -> Flow<List<CategoryEntity>>,
    onCreateCategory: suspend (name: String, kind: EntryKind) -> CategoryEntity,
    onDismiss: () -> Unit,
    onSave: suspend (kind: EntryKind, amountMinor: Long, categoryId: String?, note: String) -> Unit,
) {
    var amount by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(EntryKind.EXPENSE) }
    var categoryId by remember { mutableStateOf<String?>(null) }
    var addingCategory by remember { mutableStateOf(false) }
    var newCategoryName by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val categories by remember(kind) { categoriesFor(kind) }.collectAsState(initial = emptyList())
    val parsed = parseAmount(amount, account.currencyCode)
    val parsedMinor = parsed.minor
    val canSave = !saving && parsedMinor != null

    val trimmedNewName = newCategoryName.trim()
    val newNameError = when {
        trimmedNewName.isNotEmpty() && categories.any { it.name.equals(trimmedNewName, ignoreCase = true) } ->
            "That category already exists."
        else -> null
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Record transaction") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(account.name + " · " + account.currencyCode)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().testTag("transaction_kind")) {
                    EntryKind.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = kind == option,
                            onClick = {
                                if (kind != option) {
                                    kind = option
                                    categoryId = null // categories belong to one kind
                                    addingCategory = false
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, EntryKind.entries.size),
                        ) { Text(option.label()) }
                    }
                }
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it; saveError = null },
                    label = { Text("Amount") },
                    placeholder = { Text("0.00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    isError = parsed.error != null,
                    supportingText = { parsed.error?.let { Text(it) } },
                    modifier = Modifier.fillMaxWidth().testTag("transaction_amount"),
                )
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
                            label = { Text("New ${kind.label().lowercase()} category") },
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
                                        val created = onCreateCategory(trimmedNewName, kind)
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
                    scope.launch {
                        try {
                            onSave(kind, checkNotNull(parsedMinor), categoryId, note)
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

fun EntryKind.label(): String = when (this) {
    EntryKind.INCOME -> "Income"
    EntryKind.EXPENSE -> "Expense"
}
