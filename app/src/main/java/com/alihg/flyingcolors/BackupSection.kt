package com.alihg.flyingcolors

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.alihg.flyingcolors.data.BackupCrypto
import com.alihg.flyingcolors.data.BackupSummary
import com.alihg.flyingcolors.data.LedgerBackupManager
import com.alihg.flyingcolors.data.LedgerRepository
import com.alihg.flyingcolors.data.LedgerSnapshot
import com.alihg.flyingcolors.data.summary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** When the last backup was saved. Not secret. */
private class BackupPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
    var lastBackupAtEpochMs: Long
        get() = prefs.getLong("last_backup_at", 0L)
        set(value) { prefs.edit().putLong("last_backup_at", value).apply() }
}

private const val MAX_BACKUP_BYTES = 50L * 1024 * 1024

/**
 * Back up to / restore from a file the user picks with Android's file picker (Downloads, a USB drive,
 * or Google Drive if its app is installed). The file is encrypted with a password the user chooses,
 * so it can be restored on a new phone.
 */
@Composable
fun BackupSection(repository: LedgerRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember(repository) { LedgerBackupManager(context.applicationContext, repository) }
    val prefs = remember { BackupPrefs(context.applicationContext) }
    var lastBackupAt by remember { mutableLongStateOf(prefs.lastBackupAtEpochMs) }

    var working by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    // Create flow: password dialog -> file picker -> encrypt + write.
    var askNewPassword by remember { mutableStateOf(false) }
    var pendingPassword by remember { mutableStateOf<CharArray?>(null) }

    // Restore flow: file picker -> password dialog -> preview/confirm -> restore.
    var restoreFile by remember { mutableStateOf<ByteArray?>(null) }
    var restoreError by remember { mutableStateOf<String?>(null) }
    var restorePreview by remember { mutableStateOf<Triple<LedgerSnapshot, CharArray, BackupSummary>?>(null) }

    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(LedgerBackupManager.MIME_TYPE),
    ) { uri: Uri? ->
        AppLockSession.inSystemPicker = false
        val password = pendingPassword
        pendingPassword = null
        if (uri == null || password == null) {
            password?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        working = "Encrypting backup…"
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                withContext(Dispatchers.IO) {
                    val bytes = manager.createBackup(password, now)
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Couldn't open the file.")
                    out.use { it.write(bytes) }
                }
                prefs.lastBackupAtEpochMs = now
                lastBackupAt = now
                message = "Backup saved. Keep your backup password somewhere safe."
                error = null
            } catch (e: Exception) {
                error = e.message ?: "Couldn't save the backup."
            } finally {
                password.fill('\u0000')
                working = null
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        AppLockSession.inSystemPicker = false
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                restoreFile = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readBytes()
                        if (bytes.size > MAX_BACKUP_BYTES) error("That file is too large to be a Flying Colors backup.")
                        bytes
                    } ?: error("Couldn't open the file.")
                }
                restoreError = null
                error = null
            } catch (e: Exception) {
                error = e.message ?: "Couldn't read the file."
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth().testTag("backup_card")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Backup & restore", style = MaterialTheme.typography.titleMedium)
            Text(
                "Save an encrypted copy of your ledger to a place you choose, such as Downloads, a USB drive, " +
                    "or Google Drive (pick it in the save screen). You'll need the backup password to restore it, " +
                    "on this phone or a new one.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (lastBackupAt > 0) "Last backup: ${formatDateTime(lastBackupAt)}" else "No backup yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = if (lastBackupAt > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("last_backup"),
            )
            working?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(it)
                }
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                enabled = working == null,
                onClick = { message = null; error = null; askNewPassword = true },
                modifier = Modifier.fillMaxWidth().testTag("create_backup"),
            ) { Text("Back up now") }
            OutlinedButton(
                enabled = working == null,
                onClick = {
                    message = null; error = null
                    AppLockSession.inSystemPicker = true
                    openLauncher.launch(arrayOf("*/*")) // .fcbackup has no registered MIME type
                },
                modifier = Modifier.fillMaxWidth().testTag("restore_backup"),
            ) { Text("Restore from backup") }
        }
    }

    if (askNewPassword) {
        NewBackupPasswordDialog(
            onDismiss = { askNewPassword = false },
            onConfirm = { password ->
                askNewPassword = false
                pendingPassword = password
                AppLockSession.inSystemPicker = true
                createLauncher.launch(LedgerBackupManager.suggestedFileName(LocalDate.now()))
            },
        )
    }

    restoreFile?.let { file ->
        RestorePasswordDialog(
            error = restoreError,
            busy = working != null,
            onDismiss = { restoreFile = null; restoreError = null },
            onConfirm = { password ->
                working = "Checking backup…"
                scope.launch {
                    try {
                        val snapshot = withContext(Dispatchers.IO) { manager.readBackup(file, password) }
                        restorePreview = Triple(snapshot, password, snapshot.summary())
                        restoreFile = null
                        restoreError = null
                    } catch (e: Exception) {
                        password.fill('\u0000')
                        restoreError = e.message ?: "Couldn't open the backup."
                    } finally {
                        working = null
                    }
                }
            },
        )
    }

    restorePreview?.let { (snapshot, password, summary) ->
        var current by remember { mutableStateOf<BackupSummary?>(null) }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            current = withContext(Dispatchers.IO) { repository.exportSnapshot(System.currentTimeMillis()).summary() }
        }
        AlertDialog(
            onDismissRequest = { if (working == null) { password.fill('\u0000'); restorePreview = null } },
            title = { Text("Replace your ledger?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Backup from ${formatDateTime(summary.createdAtEpochMs)}: ${summary.accounts} accounts, ${summary.entries} entries.")
                    current?.let {
                        Text("This replaces everything currently in the app (${it.accounts} accounts, ${it.entries} entries).")
                    }
                    Text(
                        "Your current ledger is saved first as a safety copy on this phone, encrypted with the same password.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = working == null,
                    onClick = {
                        working = "Restoring…"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { manager.restore(snapshot, password, System.currentTimeMillis()) }
                                message = "Restored the backup from ${formatDateTime(summary.createdAtEpochMs)}."
                                error = null
                            } catch (e: Exception) {
                                error = e.message ?: "Couldn't restore the backup. Your current ledger was not changed."
                            } finally {
                                password.fill('\u0000')
                                restorePreview = null
                                working = null
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_restore"),
                ) { Text("Replace", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(enabled = working == null, onClick = { password.fill('\u0000'); restorePreview = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun NewBackupPasswordDialog(onDismiss: () -> Unit, onConfirm: (CharArray) -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val tooShort = password.isNotEmpty() && password.length < BackupCrypto.MIN_PASSWORD_LENGTH
    val mismatch = confirm.isNotEmpty() && confirm != password
    val ok = password.length >= BackupCrypto.MIN_PASSWORD_LENGTH && confirm == password

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Backup password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose a password for this backup. You'll need it to restore.")
                Text(
                    "If you forget it, the backup can't be opened. Nobody, including the app, can reset it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                PasswordField(password, { password = it }, "Password", tooShort,
                    if (tooShort) "At least ${BackupCrypto.MIN_PASSWORD_LENGTH} characters" else null, "backup_password")
                PasswordField(confirm, { confirm = it }, "Repeat password", mismatch,
                    if (mismatch) "Passwords don't match" else null, "backup_password_confirm")
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = { onConfirm(password.toCharArray()) }, modifier = Modifier.testTag("backup_password_ok")) {
                Text("Choose where to save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RestorePasswordDialog(error: String?, busy: Boolean, onDismiss: () -> Unit, onConfirm: (CharArray) -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Open backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter the password you chose when this backup was made.")
                PasswordField(password, { password = it }, "Backup password", error != null, error, "restore_password")
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Checking…")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = password.isNotEmpty() && !busy, onClick = { onConfirm(password.toCharArray()) },
                modifier = Modifier.testTag("restore_password_ok")) { Text("Open") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PasswordField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    isError: Boolean,
    supporting: String?,
    tag: String,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        supportingText = supporting?.let { { Text(it) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

private val backupDateFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun formatDateTime(epochMs: Long): String =
    backupDateFormat.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
