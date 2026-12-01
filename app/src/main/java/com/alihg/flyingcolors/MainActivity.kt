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
import androidx.compose.runtime.key
import androidx.activity.compose.BackHandler
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.platform.LocalContext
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
import com.alihg.flyingcolors.data.EntryDraft
import com.alihg.flyingcolors.data.EntryEdit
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
    var copyDraft by remember { mutableStateOf<EntryDraft?>(null) }
    val appScope = rememberCoroutineScope()
    // "Copy" from any entry: load a prefilled draft, then open the record dialog on that entry's account.
    val startCopy: (String) -> Unit = { entryId ->
        appScope.launch {
            val draft = withContext(Dispatchers.IO) { repository.draftFromEntry(entryId) }
            copyDraft = draft
            transactionAccount = accountList.firstOrNull { it.id == draft.accountId }
        }
    }
    // One saved value says which page is showing, so it survives rotation and can't contradict itself.
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var openAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailFrom by rememberSaveable { mutableStateOf(Screen.HOME) }
    var changeLogFrom by rememberSaveable { mutableStateOf(Screen.HOME) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("app_settings", android.content.Context.MODE_PRIVATE) }
    // The + button starts from the account last saved to.
    val newTransaction: () -> Unit = {
        val last = settings.getString("last_account", null)
        copyDraft = null
        transactionAccount = accountList.firstOrNull { it.id == last } ?: accountList.firstOrNull()
    }
    // "Edit" from any entry: the same form, filled in, saving over that entry.
    val startEdit: (String) -> Unit = { entryId ->
        appScope.launch {
            val draft = runCatching { withContext(Dispatchers.IO) { repository.draftForEdit(entryId) } }.getOrNull()
            if (draft != null) {
                copyDraft = draft
                transactionAccount = accountList.firstOrNull { it.id == draft.accountId }
            }
        }
    }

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
        AppDrawer(
            state = drawer,
            current = if (screen == Screen.DETAIL) detailFrom else screen,
            onSelect = { chosen ->
                if (chosen == Screen.CHANGE_LOG) changeLogFrom = Screen.HOME
                screen = chosen
            },
        ) {
            val toHome = { screen = Screen.HOME }
            val detailId = openAccountId
            when {
                screen == Screen.CHANGE_LOG ->
                    ChangeLogScreen(repository = repository, onBack = { screen = changeLogFrom })
                screen == Screen.TRANSACTIONS -> TransactionsScreen(
                    repository = repository,
                    onBack = toHome,
                    onCopy = startCopy,
                    onEdit = startEdit,
                    onOpenChangeLog = {
                        changeLogFrom = Screen.TRANSACTIONS
                        screen = Screen.CHANGE_LOG
                    },
                )
                screen == Screen.SETTINGS -> SettingsScreen(
                    repository = repository,
                    lockEnabled = lockEnabled,
                    lockAvailable = lockAvailable,
                    lockMessage = lockMessage,
                    onToggleLock = onToggleLock,
                    onBack = toHome,
                )
                screen == Screen.DETAIL && detailId != null -> AccountDetailScreen(
                    accountId = detailId,
                    repository = repository,
                    onBack = { screen = detailFrom },
                    onRecordTransaction = { copyDraft = null; transactionAccount = it },
                    onCopy = startCopy,
                    onEdit = startEdit,
                )
                else -> {
                    val accountsOnly = screen == Screen.ACCOUNTS
                    if (accountsOnly) BackHandler(onBack = toHome)
                    key(accountsOnly) {
                        HomeScreen(
                            repository = repository,
                            accounts = accountList,
                            accountsOnly = accountsOnly,
                            onMenu = { appScope.launch { drawer.open() } },
                            onOpenAccount = {
                                openAccountId = it
                                detailFrom = if (accountsOnly) Screen.ACCOUNTS else Screen.HOME
                                screen = Screen.DETAIL
                            },
                            onAddAccount = { showAddAccount = true },
                            onNewTransaction = newTransaction,
                            onCopy = startCopy,
                            onEdit = startEdit,
                        )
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
            NewTransactionScreen(
                initialAccount = account,
                allAccounts = accountList,
                draft = copyDraft,
                categoriesFor = { kind -> repository.observeCategories(kind) },
                onCreateCategory = { name, kind ->
                    withContext(Dispatchers.IO) { repository.createCategory(name, kind, System.currentTimeMillis()) }
                },
                onDismiss = { transactionAccount = null; copyDraft = null },
                onSave = { request ->
                    withContext(Dispatchers.IO) {
                        val now = System.currentTimeMillis()
                        val editingId = copyDraft?.editingEntryId
                        if (editingId != null) {
                            val change = when (request) {
                                is RecordRequest.Entry -> EntryEdit(
                                    request.amountMinor, request.categoryId, request.note, request.occurredAtEpochMs,
                                )
                                is RecordRequest.Transfer -> EntryEdit(
                                    request.sentMinor, null, request.note, request.occurredAtEpochMs,
                                    request.toAccountId, request.receivedMinor,
                                )
                            }
                            repository.updateEntry(editingId, change, now)
                        } else when (request) {
                            is RecordRequest.Entry -> repository.recordEntry(
                                accountId = request.accountId,
                                kind = request.kind,
                                amountMinor = request.amountMinor,
                                currencyCode = accountList.first { it.id == request.accountId }.currencyCode,
                                categoryId = request.categoryId,
                                note = request.note,
                                nowEpochMs = now,
                                occurredAtEpochMs = request.occurredAtEpochMs,
                            )
                            is RecordRequest.Transfer -> repository.recordTransfer(
                                fromAccountId = request.accountId,
                                toAccountId = request.toAccountId,
                                sentMinor = request.sentMinor,
                                receivedMinor = request.receivedMinor,
                                note = request.note,
                                nowEpochMs = now,
                                occurredAtEpochMs = request.occurredAtEpochMs,
                            )
                        }
                    }
                    settings.edit().putString("last_account", request.accountId).apply()
                    transactionAccount = null
                    copyDraft = null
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
fun EntryKind.label(): String = when (this) {
    EntryKind.INCOME -> "Income"
    EntryKind.EXPENSE -> "Expense"
    EntryKind.TRANSFER_OUT -> "Transfer out"
    EntryKind.TRANSFER_IN -> "Transfer in"
}
