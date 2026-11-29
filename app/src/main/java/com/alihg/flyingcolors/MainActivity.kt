package com.alihg.flyingcolors

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.LedgerDatabaseFactory
import com.alihg.flyingcolors.data.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = LedgerDatabaseFactory(applicationContext).create()
        val repository = LedgerRepository(database)
        setContent { FlyingColorsApp(repository, database.ledgerDao().observeAccounts()) }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@androidx.compose.runtime.Composable
private fun FlyingColorsApp(
    repository: LedgerRepository,
    accounts: kotlinx.coroutines.flow.Flow<List<AccountEntity>>,
) {
    val accountList by accounts.collectAsState(initial = emptyList())
    // Check the database itself, not the Flow's initial empty list, so restarts don't add duplicates.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            repository.ensureDefaultAccount(System.currentTimeMillis())
        }
    }

    MaterialTheme {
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
                items(accountList, key = { it.id }) { account -> AccountCard(account) }
                item {
                    Button(onClick = { /* Account editor is the next UI slice. */ }) {
                        Text("Add account")
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun AccountCard(account: AccountEntity) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(account.name, style = MaterialTheme.typography.titleMedium)
            Text("${account.balanceMinor} minor units · ${account.currencyCode}")
        }
    }
}
