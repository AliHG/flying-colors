package com.alihg.flyingcolors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.DEFAULT_COLOR_KEY
import com.alihg.flyingcolors.data.DEFAULT_ICON_KEY
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.MAX_ACCOUNT_NAME_LENGTH
import com.alihg.flyingcolors.data.isValidCurrencyCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The full-screen form for a new account, or for editing [account]: icon, colour, name, currency and
 * "also show in the default currency". It covers the current screen. The balance isn't edited here.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
fun AccountFormScreen(
    repository: LedgerRepository,
    account: AccountEntity?,
    accounts: List<AccountEntity>,
    defaultCurrency: String,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit,
    /** Moves the account one place up (-1) or down (+1) in the list; for those who can't drag. */
    onMove: suspend (accountId: String, step: Int) -> Unit,
) {
    var name by remember { mutableStateOf(account?.name ?: "") }
    var currency by remember { mutableStateOf(account?.currencyCode ?: defaultCurrency) }
    var iconKey by remember { mutableStateOf(account?.iconKey ?: DEFAULT_ICON_KEY) }
    var colorKey by remember { mutableStateOf(account?.colorKey ?: DEFAULT_COLOR_KEY) }
    var showInDefault by remember { mutableStateOf(account?.showInDefaultCurrency ?: false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var currencyLocked by remember { mutableStateOf(account != null) }
    var deleteBlocker by remember { mutableStateOf<String?>("…") }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(account?.id) {
        if (account != null) {
            withContext(Dispatchers.IO) {
                currencyLocked = repository.currencyLocked(account.id)
                deleteBlocker = repository.deleteBlocker(account.id)
            }
        }
    }

    val trimmed = name.trim()
    val nameTaken = accounts.any { it.id != account?.id && it.name.equals(trimmed, ignoreCase = true) }
    val canSave = !saving && trimmed.isNotEmpty() && !nameTaken && isValidCurrencyCode(currency)

    fun run(failure: String, block: suspend () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                error = e.message ?: failure
                saving = false
            }
        }
    }

    fun save() {
        if (!canSave) return
        val show = showInDefault && currency != defaultCurrency
        run("Couldn't save the account.") {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                if (account == null) {
                    repository.createAccount(trimmed, currency, now, show, iconKey, colorKey)
                } else {
                    repository.updateAccount(account.id, trimmed, currency, now, iconKey, colorKey, show)
                }
            }
            onDismiss()
        }
    }

    BackHandler { if (!saving) onDismiss() }

    Surface(modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (account == null) "New account" else "Edit account") },
                    navigationIcon = {
                        IconButton(enabled = !saving, onClick = onDismiss, modifier = Modifier.testTag("account_close")) {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    },
                    actions = {
                        IconButton(enabled = canSave, onClick = { save() }, modifier = Modifier.testTag("account_save")) {
                            Icon(Icons.Filled.Check, contentDescription = "Save account")
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AccountBadge(iconKey, colorKey, modifier = Modifier.padding(top = 12.dp), size = 44.dp)
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(MAX_ACCOUNT_NAME_LENGTH); error = null },
                        label = { Text("Name") },
                        singleLine = true,
                        isError = nameTaken,
                        supportingText = if (nameTaken) {
                            { Text("You already have an account with this name.") }
                        } else {
                            null
                        },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        modifier = Modifier.weight(1f).testTag("account_name"),
                    )
                }
                if (currencyLocked) {
                    Text("Currency: $currency")
                    Text(
                        "The currency can't change once an account has entries, or while the Change log can restore some.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    CurrencyPicker(
                        selected = currency,
                        onSelected = { currency = it; error = null },
                        label = "Currency",
                        tag = "account_currency",
                    )
                }
                ShowInDefaultCurrencyRow(currency, showInDefault) { showInDefault = it }

                Text("Colour", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ACCOUNT_COLORS.forEach { (key, color) ->
                        Choice(selected = key == colorKey, name = "Colour $key", onClick = { colorKey = key }) {
                            Box(modifier = Modifier.size(32.dp)) { Surface(color = color, shape = CircleShape, modifier = Modifier.fillMaxSize()) {} }
                        }
                    }
                }
                Text("Icon", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ACCOUNT_ICONS.keys.forEach { key ->
                        Choice(selected = key == iconKey, name = "Icon $key", onClick = { iconKey = key }) {
                            AccountBadge(key, colorKey)
                        }
                    }
                }

                if (account != null) {
                    Text("Position in the list", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = !saving,
                            onClick = { scope.launch { onMove(account.id, -1) } },
                            modifier = Modifier.testTag("move_up"),
                        ) { Text("Move up") }
                        OutlinedButton(
                            enabled = !saving,
                            onClick = { scope.launch { onMove(account.id, 1) } },
                            modifier = Modifier.testTag("move_down"),
                        ) { Text("Move down") }
                    }
                    val blocker = deleteBlocker
                    if (blocker == null) {
                        TextButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("delete_account")) {
                            Text("Delete account", color = MaterialTheme.colorScheme.error)
                        }
                    } else if (blocker != "…") {
                        Text(blocker, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    if (confirmDelete && account != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete \"${account.name}\"?") },
            text = { Text("This account has no entries. Deleting it can't be undone, but you can add it again any time.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        run("Couldn't delete the account.") {
                            withContext(Dispatchers.IO) { repository.deleteAccount(account.id, System.currentTimeMillis()) }
                            onDeleted()
                        }
                    },
                    modifier = Modifier.testTag("confirm_delete_account"),
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** A tappable picture with a ring around the chosen one. */
@Composable
private fun Choice(selected: Boolean, name: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = name + if (selected) " selected" else "" }
            .padding(4.dp),
    ) { content() }
}
