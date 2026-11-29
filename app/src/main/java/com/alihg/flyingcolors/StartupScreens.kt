package com.alihg.flyingcolors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.OpenResult

@Composable
fun OpeningScreen() {
    Surface(modifier = Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

/** Shown when the app lock is on and the user hasn't unlocked yet. No ledger data is composed behind it. */
@Composable
fun LockedScreen(message: String?, onUnlock: () -> Unit) {
    // Ask straight away; the button is there if the prompt was dismissed.
    LaunchedEffect(Unit) { onUnlock() }
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.safeDrawingPadding().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(48.dp))
            Text("Flying Colors is locked", style = MaterialTheme.typography.headlineSmall)
            message?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
            Button(onClick = onUnlock, modifier = Modifier.testTag("unlock")) { Text("Unlock") }
        }
    }
}

/**
 * The database couldn't be opened. Explains why in plain words and offers a retry. "Start over" is a
 * deliberate, confirmed last resort that keeps the old files (renamed) rather than deleting them.
 */
@Composable
fun UnlockProblemScreen(problem: OpenResult, onRetry: () -> Unit, onStartOver: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    val (headline, detail) = when (problem) {
        OpenResult.KeyMissing ->
            "The key for your data is missing" to
                "Your ledger file is still on this phone, but the key that unlocks it is gone. " +
                "This can happen if app data was partly cleared or restored from another phone."
        is OpenResult.KeyUnreadable ->
            "Android couldn't read the key for your data" to
                "The phone's secure key storage didn't release the key. This is sometimes temporary, " +
                "for example right after a system update. Restart the phone, then try again."
        is OpenResult.CannotDecrypt ->
            "Your data couldn't be unlocked" to
                "The key didn't open your ledger file, or the file is damaged."
        is OpenResult.Ready -> "" to ""
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(40.dp),
            )
            Text(headline, style = MaterialTheme.typography.headlineSmall)
            Text(detail)
            Text(
                "Nothing has been deleted. Your ledger file stays on this phone, still encrypted.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().testTag("retry_open")) { Text("Try again") }
            Text(
                "If trying again doesn't help, you can start a new, empty ledger. Your current data can't be " +
                    "recovered without its key. Its files are kept aside on the phone, not deleted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = { confirming = true },
                modifier = Modifier.fillMaxWidth().testTag("start_over"),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Start over with an empty ledger") }
        }
    }

    if (confirming) {
        var understood by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Start over?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Flying Colors will open with no accounts or history. Your current ledger file is " +
                            "renamed and kept on the phone, but the app won't be able to read it.",
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = understood,
                            onCheckedChange = { understood = it },
                            modifier = Modifier.testTag("start_over_ack"),
                        )
                        Text("I understand my current data won't be readable in the app")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = understood,
                    onClick = { confirming = false; onStartOver() },
                    modifier = Modifier.testTag("start_over_confirm"),
                ) { Text("Start over", color = if (understood) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}
