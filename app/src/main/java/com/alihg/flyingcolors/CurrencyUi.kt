package com.alihg.flyingcolors

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.allCurrencyCodes
import com.alihg.flyingcolors.rates.ExchangeRates
import com.alihg.flyingcolors.rates.OpenErApiFetcher
import com.alihg.flyingcolors.rates.RatesSession
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Approximate total of all accounts in the main currency. Approximate because rates are daily averages. */
@Composable
fun TotalCard(accounts: List<AccountEntity>) {
    val rates by RatesSession.state.collectAsState()
    val main = rates.mainCurrency
    val total = ExchangeRates.total(accounts.map { it.balanceMinor to it.currencyCode }, main, rates.table)
    val needsRates = accounts.any { it.currencyCode != main }

    Card(modifier = Modifier.fillMaxWidth().testTag("total_card")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Total in $main", style = MaterialTheme.typography.labelLarge)
            Text(
                (if (needsRates) "≈ " else "") + formatMoney(total.amountMinor, main),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.testTag("total_amount"),
            )
            if (total.missingCurrencies.isNotEmpty()) {
                Text(
                    "Not included: ${total.missingCurrencies.joinToString()} " +
                        if (rates.table == null) "(waiting for exchange rates)" else "(no rate available)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            rates.table?.takeIf { needsRates }?.let {
                Text(
                    "Rates from ${formatRatesDate(it.providerUpdatedAtEpochMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** "≈ EGP 836.04" under an amount in another currency; nothing if it's already the main currency or no rate. */
@Composable
fun MainEquivalent(amountMinor: Long, currencyCode: String, modifier: Modifier = Modifier) {
    val rates by RatesSession.state.collectAsState()
    val main = rates.mainCurrency
    if (currencyCode == main) return
    val table = rates.table ?: return
    val converted = ExchangeRates.convertMinor(amountMinor, currencyCode, main, table) ?: return
    Text(
        "≈ " + formatMoney(converted, main),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** Currency name in the phone's language, e.g. "Egyptian Pound". */
fun currencyName(code: String): String =
    runCatching { java.util.Currency.getInstance(code).getDisplayName(java.util.Locale.getDefault()) }.getOrDefault(code)

private val POPULAR_CURRENCIES = listOf("EGP", "USD", "EUR", "SAR", "AED", "GBP", "KWD", "QAR")

/**
 * Pick a currency from the full ISO list. Type to search by code or name ("eg", "pound").
 * The default currency and a few common ones are listed first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurrencyPicker(
    selected: String,
    onSelected: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    tag: String = "currency_picker",
) {
    val rates by RatesSession.state.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val ordered = remember(rates.mainCurrency) {
        val all = allCurrencyCodes()
        val top = (listOf(rates.mainCurrency) + POPULAR_CURRENCIES).distinct().filter { it in all }
        top + (all - top.toSet())
    }
    val options = remember(query, ordered) {
        val q = query.trim()
        if (q.isEmpty()) ordered
        else ordered.filter { it.contains(q, ignoreCase = true) || currencyName(it).contains(q, ignoreCase = true) }
    }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it; query = "" },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = if (expanded) query else "$selected · ${currencyName(selected)}",
            onValueChange = { query = it; expanded = true },
            label = { Text(label) },
            placeholder = { Text("Search, e.g. EGP or pound") },
            singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryEditable).fillMaxWidth().testTag(tag),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (options.isEmpty()) {
                DropdownMenuItem(text = { Text("No matching currency") }, onClick = {}, enabled = false)
            }
            options.take(80).forEach { code ->
                DropdownMenuItem(
                    text = { Text("$code · ${currencyName(code)}") },
                    onClick = { onSelected(code); expanded = false; query = "" },
                )
            }
        }
    }
}

/**
 * The per-account option for foreign-currency accounts: "Also show in EGP".
 * Shows nothing when the account is already in the default currency.
 */
@Composable
fun ShowInDefaultCurrencyRow(currencyCode: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val rates by RatesSession.state.collectAsState()
    if (currencyCode == rates.mainCurrency) return
    // The whole row is the tap target, not just the small box.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .testTag("show_in_default_currency"),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Column {
            Text("Also show in ${rates.mainCurrency}")
            Text(
                "The account will appear in both currencies.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Settings card: default currency, rate freshness, manual refresh, and the provider attribution. */
@Composable
fun CurrencySettingsCard() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val rates by RatesSession.state.collectAsState()

    Card(modifier = Modifier.fillMaxWidth().testTag("currency_card")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Currency", style = MaterialTheme.typography.titleMedium)
            Text(
                "The total of all your accounts is always shown in your default currency. Each account keeps " +
                    "its own currency; exchange rates are only used for display.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            CurrencyPicker(
                selected = rates.mainCurrency,
                onSelected = { RatesSession.setMainCurrency(context, it) },
                label = "Default currency",
                tag = "default_currency",
            )

            val table = rates.table
            Text(
                if (table == null) "No exchange rates downloaded yet."
                else "Exchange rates from ${formatRatesDate(table.providerUpdatedAtEpochMs)} " +
                    "(checked ${formatRatesDate(table.fetchedAtEpochMs)}).",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("rates_status"),
            )
            rates.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = !rates.refreshing,
                    onClick = { RatesSession.refresh() },
                    modifier = Modifier.testTag("refresh_rates"),
                ) { Text("Refresh rates") }
                if (rates.refreshing) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Text(
                "Rates are downloaded from open.er-api.com about twice a day when the app is open. " +
                    "Only a public rate table is requested; nothing about you or your ledger is sent.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                OpenErApiFetcher.ATTRIBUTION_TEXT,
                style = MaterialTheme.typography.bodySmall.copy(textDecoration = TextDecoration.Underline),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .testTag("rates_attribution")
                    .clickable { uriHandler.openUri(OpenErApiFetcher.ATTRIBUTION_URL) }
                    .padding(vertical = 4.dp),
            )
        }
    }
}

private val ratesDateFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

fun formatRatesDate(epochMs: Long): String =
    ratesDateFormat.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
