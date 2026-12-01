package com.alihg.flyingcolors.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Backup -> restore round trips between two throwaway in-memory ledgers.
 * Safety copies go to a temporary folder, never the app's real storage.
 */
@RunWith(AndroidJUnit4::class)
class LedgerBackupTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val tempDir = File(target.cacheDir, "backup-test")
    private val context: Context = object : ContextWrapper(target) {
        override fun getFilesDir(): File = tempDir
    }
    private val password = "correct horse battery".toCharArray()

    private lateinit var sourceDb: LedgerDatabase
    private lateinit var targetDb: LedgerDatabase
    private lateinit var source: LedgerRepository
    private lateinit var restoreInto: LedgerRepository

    private fun memoryDb() = Room.inMemoryDatabaseBuilder(target, LedgerDatabase::class.java).build()

    @Before fun setUp() {
        tempDir.deleteRecursively()
        sourceDb = memoryDb(); targetDb = memoryDb()
        source = LedgerRepository(sourceDb); restoreInto = LedgerRepository(targetDb)
    }

    @After fun tearDown() {
        sourceDb.close(); targetDb.close()
        tempDir.deleteRecursively()
    }

    /** Mirrors the phone: Cash with salary, groceries, a reversed expense; an empty EUR account. */
    private fun buildSourceLedger(): Unit = runBlocking {
        source.createAccount("Cash", "USD", 1L)
        source.createAccount("Bank", "EUR", 1L)
        source.ensureDefaultCategories(1L)
        val cash = sourceDb.ledgerDao().accounts().first { it.name == "Cash" }.id
        val food = sourceDb.ledgerDao().allCategories().first { it.name == "Food & groceries" }.id
        source.recordEntry(cash, EntryKind.INCOME, 2550, "USD", null, "Salary", 10L)
        source.recordEntry(cash, EntryKind.EXPENSE, 1025, "USD", food, "Groceries", 20L)
        source.recordEntry(cash, EntryKind.EXPENSE, 100, "USD", null, "hh", 30L)
        val hh = sourceDb.ledgerDao().allEntries().first { it.note == "hh" }.id
        source.reverseEntry(hh, 40L)
    }

    private fun normalized(s: LedgerSnapshot) = s.copy(createdAtEpochMs = 0)

    @Test fun backupRestoresExactlyOnAnotherLedger() = runBlocking {
        buildSourceLedger()
        val file = LedgerBackupManager(context, source).createBackup(password, 100L)

        val snapshot = LedgerBackupManager(context, restoreInto).readBackup(file, password)
        restoreInto.replaceWith(snapshot, 200L)

        val original = source.exportSnapshot(0)
        val restored = restoreInto.exportSnapshot(0)
        assertEquals(normalized(original).accounts, normalized(restored).accounts)
        assertEquals(original.categories, restored.categories)
        assertEquals(original.entries.sortedBy { it.id }, restored.entries.sortedBy { it.id })
        // All original audit events, plus one "ledger_restored".
        assertEquals(original.auditEvents.size + 1, restored.auditEvents.size)
        for (account in restored.accounts) assertTrue(restoreInto.checkBalance(account.id).isConsistent)
        val cash = restored.accounts.first { it.name == "Cash" }
        assertEquals(1525L, cash.balanceMinor)
    }

    @Test fun restoreReplacesExistingDataAndKeepsSafetyCopy() = runBlocking {
        buildSourceLedger()
        val file = LedgerBackupManager(context, source).createBackup(password, 100L)

        restoreInto.createAccount("Old wallet", "GBP", 1L)
        val manager = LedgerBackupManager(context, restoreInto)
        val safety = manager.restore(manager.readBackup(file, password), password, 300L)

        assertEquals(setOf("Cash", "Bank"), targetDb.ledgerDao().accounts().map { it.name }.toSet())
        assertTrue(safety.exists())
        // The safety copy holds the replaced ledger and opens with the same password.
        val previous = manager.readBackup(safety.readBytes(), password)
        assertEquals(listOf("Old wallet"), previous.accounts.map { it.name })
    }

    @Test fun wrongPasswordLeavesLedgerUntouched() = runBlocking {
        buildSourceLedger()
        val file = LedgerBackupManager(context, source).createBackup(password, 100L)
        restoreInto.createAccount("Keep me", "USD", 1L)
        try {
            LedgerBackupManager(context, restoreInto).readBackup(file, "not the password".toCharArray())
            fail("Wrong password should be rejected")
        } catch (expected: BackupCrypto.WrongPasswordException) {
        }
        assertEquals(listOf("Keep me"), targetDb.ledgerDao().accounts().map { it.name })
    }

    @Test fun inconsistentBackupIsRefusedAndNothingChanges() = runBlocking {
        buildSourceLedger()
        val good = source.exportSnapshot(100L)
        val badBalance = good.copy(accounts = good.accounts.map { it.copy(balanceMinor = it.balanceMinor + 1) })
        val missingOriginal = good.copy(entries = good.entries.filter { it.note != "hh" })

        restoreInto.createAccount("Keep me", "USD", 1L)
        for (bad in listOf(badBalance, missingOriginal)) {
            try {
                restoreInto.replaceWith(bad, 200L)
                fail("Inconsistent backup should be refused")
            } catch (expected: InvalidBackupException) {
            }
        }
        assertEquals(listOf("Keep me"), targetDb.ledgerDao().accounts().map { it.name })
    }

    @Test fun jsonRoundTripKeepsEveryField() = runBlocking {
        buildSourceLedger()
        val snapshot = source.exportSnapshot(123L)
        assertEquals(snapshot, LedgerSnapshotJson.decode(LedgerSnapshotJson.encode(snapshot)))
    }

    @Test fun v3BackupStillRestores() = runBlocking {
        buildSourceLedger()
        sourceDb.ledgerDao().accounts().first { it.name == "Bank" }.let {
            source.setShowInDefaultCurrency(it.id, true, 50L)
        }
        // Rewrite today's JSON as a v3 backup: schemaVersion 3 and no showInDefaultCurrency field.
        val json = org.json.JSONObject(
            java.util.zip.GZIPInputStream(LedgerSnapshotJson.encode(source.exportSnapshot(100L)).inputStream())
                .use { it.readBytes() }.toString(Charsets.UTF_8),
        )
        json.put("schemaVersion", 3)
        val accounts = json.getJSONArray("accounts")
        for (i in 0 until accounts.length()) accounts.getJSONObject(i).remove("showInDefaultCurrency")
        val v3Bytes = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(json.toString().toByteArray()) }
        }.toByteArray()

        val snapshot = LedgerSnapshotJson.decode(v3Bytes)
        assertEquals(3, snapshot.schemaVersion)
        restoreInto.replaceWith(snapshot, 200L)
        val restored = targetDb.ledgerDao().accounts()
        assertEquals(setOf("Cash", "Bank"), restored.map { it.name }.toSet())
        assertTrue(restored.none { it.showInDefaultCurrency }) // option absent in v3 -> off
        for (account in restored) assertTrue(restoreInto.checkBalance(account.id).isConsistent)
    }

    @Test fun displayOptionSurvivesBackup() = runBlocking {
        buildSourceLedger()
        val bank = sourceDb.ledgerDao().accounts().first { it.name == "Bank" }
        source.setShowInDefaultCurrency(bank.id, true, 50L)
        val file = LedgerBackupManager(context, source).createBackup(password, 100L)
        restoreInto.replaceWith(LedgerBackupManager(context, restoreInto).readBackup(file, password), 200L)
        assertTrue(targetDb.ledgerDao().accounts().first { it.name == "Bank" }.showInDefaultCurrency)
    }

    @Test fun manualRatesSurviveBackupAndOldBackupsRestoreWithout() = runBlocking {
        buildSourceLedger()
        source.setManualRate("USD", "EGP", "48.50", 60L)
        val file = LedgerBackupManager(context, source).createBackup(password, 100L)

        restoreInto.setManualRate("EUR", "EGP", "55", 1L) // replaced by the restore
        restoreInto.replaceWith(LedgerBackupManager(context, restoreInto).readBackup(file, password), 200L)
        assertEquals(listOf("USD/EGP=48.5"), targetDb.ledgerDao().allManualRates().map { "${it.baseCode}/${it.quoteCode}=${it.rate}" })

        // A backup without the manualRates field (schema <= 4) restores with none.
        val json = org.json.JSONObject(
            java.util.zip.GZIPInputStream(LedgerSnapshotJson.encode(source.exportSnapshot(300L)).inputStream())
                .use { it.readBytes() }.toString(Charsets.UTF_8),
        )
        json.remove("manualRates"); json.put("schemaVersion", 4)
        val old = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(json.toString().toByteArray()) }
        }.toByteArray()
        restoreInto.replaceWith(LedgerSnapshotJson.decode(old), 400L)
        assertEquals(0, targetDb.ledgerDao().allManualRates().size)
    }

    @Test fun transfersSurviveBackupAndBrokenTransfersAreRefused() = runBlocking {
        buildSourceLedger()
        val ids = sourceDb.ledgerDao().accounts().associate { it.name to it.id }
        source.recordTransfer(ids.getValue("Cash"), ids.getValue("Bank"), 500, 460, "fx", 70L)
        val file = LedgerBackupManager(context, source).createBackup(password, 100L)
        restoreInto.replaceWith(LedgerBackupManager(context, restoreInto).readBackup(file, password), 200L)
        val legs = targetDb.ledgerDao().allEntries().filter { it.transferGroupId != null }
        assertEquals(2, legs.size)
        for (account in targetDb.ledgerDao().accounts()) assertTrue(restoreInto.checkBalance(account.id).isConsistent)

        val good = source.exportSnapshot(300L)
        val oneSided = good.copy(
            entries = good.entries.filterNot { it.kind == EntryKind.TRANSFER_IN },
            accounts = good.accounts.map { if (it.name == "Bank") it.copy(balanceMinor = it.balanceMinor - 460) else it },
        )
        try {
            oneSided.validate()
            fail("A transfer with one side missing should be refused")
        } catch (expected: InvalidBackupException) {
        }
    }
}
