package com.alihg.flyingcolors.data

import android.content.Context
import java.io.File

/** What the restore confirmation shows, so the user can see what they're about to replace and with what. */
data class BackupSummary(val createdAtEpochMs: Long, val accounts: Int, val entries: Int)

fun LedgerSnapshot.summary() = BackupSummary(createdAtEpochMs, accounts.size, entries.size)

/**
 * Turns the ledger into a password-protected backup file and back.
 * File = BackupCrypto( gzip( JSON( LedgerSnapshot ) ) ). Restores are validated before anything is replaced.
 *
 * TODO(google-drive): built-in Google Drive upload (sign-in + Drive API) is deferred by the owner.
 *   Today users can already pick Google Drive as the destination in the system file picker.
 */
class LedgerBackupManager(private val context: Context, private val repository: LedgerRepository) {

    /** Builds an encrypted backup of the current ledger. Slow (key derivation): call off the main thread. */
    suspend fun createBackup(password: CharArray, nowEpochMs: Long): ByteArray {
        val snapshot = repository.exportSnapshot(nowEpochMs)
        snapshot.validate() // never write out a backup that couldn't be restored
        return BackupCrypto.encrypt(LedgerSnapshotJson.encode(snapshot), password)
    }

    /** Decrypts, decodes and validates a backup file. Throws a user-readable exception on any problem. */
    fun readBackup(file: ByteArray, password: CharArray): LedgerSnapshot {
        val snapshot = LedgerSnapshotJson.decode(BackupCrypto.decrypt(file, password))
        snapshot.validate()
        return snapshot
    }

    /**
     * Replaces the ledger with [snapshot]. First saves the current ledger, encrypted with the same
     * password, to app-private storage (files/pre-restore/), so a mistaken restore isn't a total loss.
     */
    suspend fun restore(snapshot: LedgerSnapshot, password: CharArray, nowEpochMs: Long): File {
        val safetyDir = File(context.filesDir, "pre-restore").apply { mkdirs() }
        val safetyCopy = File(safetyDir, "before-restore-$nowEpochMs.fcbackup")
        // Not validated on purpose: if the current ledger is damaged, that's exactly when a restore is needed.
        val current = repository.exportSnapshot(nowEpochMs)
        safetyCopy.writeBytes(BackupCrypto.encrypt(LedgerSnapshotJson.encode(current), password))
        repository.replaceWith(snapshot, nowEpochMs)
        // Keep the three most recent safety copies.
        safetyDir.listFiles()?.sortedByDescending { it.name }?.drop(3)?.forEach { it.delete() }
        return safetyCopy
    }

    companion object {
        const val MIME_TYPE = "application/octet-stream"
        fun suggestedFileName(date: java.time.LocalDate) = "flying-colors-$date.fcbackup"
    }
}
