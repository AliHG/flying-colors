package com.alihg.flyingcolors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.LedgerRepository

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    repository: LedgerRepository,
    lockEnabled: Boolean,
    lockAvailable: Boolean,
    lockMessage: String?,
    onToggleLock: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("App lock", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Ask for your fingerprint, face or screen lock when opening Flying Colors " +
                                    "and after it's been in the background for 30 seconds. Also hides the app " +
                                    "in Recent apps and blocks screenshots.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = lockEnabled,
                            enabled = lockAvailable || lockEnabled,
                            onCheckedChange = onToggleLock,
                            modifier = Modifier.testTag("app_lock_switch"),
                        )
                    }
                    if (!lockAvailable && !lockEnabled) {
                        Text(
                            "Set up a screen lock (PIN, pattern or password) in your phone's settings to use this.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    lockMessage?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            CurrencySettingsCard(repository)

            BackupSection(repository)

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your data", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Everything is stored only on this phone, in an encrypted database. Its key is held by " +
                            "Android's secure key storage and never leaves the device.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "If you uninstall the app, clear its data or lose this phone, only a backup file can " +
                            "bring your ledger back.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
