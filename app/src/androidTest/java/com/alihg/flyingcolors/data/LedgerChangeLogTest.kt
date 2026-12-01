package com.alihg.flyingcolors.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Delete, edit and undo, on a throwaway in-memory ledger. Balances must always equal their entries. */
@RunWith(AndroidJUnit4::class)
class LedgerChangeLogTest {
    private lateinit var db: LedgerDatabase
    private lateinit var repo: LedgerRepository
    private lateinit var cash: String
    private lateinit var wallet: String
    private lateinit var bank: String

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LedgerDatabase::class.java).build()
        repo = LedgerRepository(db)
        runBlocking {
            repo.createAccount("Cash", "USD", 1L)
            repo.createAccount("Wallet", "USD", 1L)
            repo.createAccount("Bank", "EUR", 1L)
            repo.ensureDefaultCategories(1L)
            cash = accountId("Cash"); wallet = accountId("Wallet"); bank = accountId("Bank")
            repo.recordEntry(cash, EntryKind.INCOME, 10_000, "USD", null, "Salary", 10L)
        }
    }

    @After fun tearDown() = db.close()

    private suspend fun accountId(name: String) = db.ledgerDao().accounts().first { it.name == name }.id
    private suspend fun entries() = db.ledgerDao().allEntries().sortedBy { it.id }
    private suspend fun entry(note: String) = db.ledgerDao().allEntries().first { it.note == note }

    private suspend fun balances(): List<Long> = listOf(cash, wallet, bank).map { id ->
        val check = repo.checkBalance(id)
        assertTrue("balance differs from entries", check.isConsistent)
        check.storedMinor
    }

    private suspend fun assertRefused(block: suspend () -> Unit) {
        val entriesBefore = entries()
        val balancesBefore = balances()
        val historyBefore = db.ledgerDao().allChanges()
        try {
            block()
            fail("should have been refused")
        } catch (expected: IllegalStateException) {
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(entriesBefore, entries())
        assertEquals(balancesBefore, balances())
        assertEquals(historyBefore, db.ledgerDao().allChanges())
    }

    private fun editOf(e: LedgerEntryEntity, amount: Long, note: String = e.note, categoryId: String? = e.categoryId) =
        EntryEdit(amount, categoryId, note, e.occurredAtEpochMs)

    @Test fun deleteThenUndoRestoresTheExactEntry() = runBlocking {
        repo.recordEntry(cash, EntryKind.EXPENSE, 1_000, "USD", null, "Food", 20L)
        val before = entries()
        val change = repo.deleteEntry(entry("Food").id, 30L)
        assertEquals(listOf(10_000L, 0L, 0L), balances())
        assertEquals(1, entries().size)
        repo.undoChange(change, 40L)
        assertEquals(before, entries())
        assertEquals(listOf(9_000L, 0L, 0L), balances())
    }

    @Test fun deletingEitherSideOfATransferTakesBoth() = runBlocking {
        repo.recordTransfer(cash, bank, 1_000, 900, "move", 20L)
        val before = entries()
        val incoming = entries().first { it.kind == EntryKind.TRANSFER_IN }
        val change = repo.deleteEntry(incoming.id, 30L)
        assertEquals(listOf(10_000L, 0L, 0L), balances())
        assertEquals(1, entries().size)
        repo.undoChange(change, 40L)
        assertEquals(before, entries())
        assertEquals(listOf(9_000L, 0L, 900L), balances())
    }

    @Test fun anEntryAndItsReversalGoTogetherFromEitherOne() = runBlocking {
        repo.recordTransfer(cash, wallet, 500, 500, "move", 20L)
        val reversal = repo.reverseEntry(entries().first { it.kind == EntryKind.TRANSFER_OUT }.id, 30L)
        val before = entries()
        val change = repo.deleteEntry(reversal.id, 40L)
        assertEquals(1, entries().size) // only the salary is left
        assertEquals(listOf(10_000L, 0L, 0L), balances())
        repo.undoChange(change, 50L)
        assertEquals(before, entries())
        balances()
        Unit
    }

    @Test fun editKeepsTheIdMovesTheBalanceAndCanBeUndone() = runBlocking {
        val food = db.ledgerDao().allCategories().first { it.name == "Food & groceries" }.id
        repo.recordEntry(cash, EntryKind.EXPENSE, 1_000, "USD", null, "Food", 20L)
        val original = entry("Food")
        val change = repo.updateEntry(original.id, editOf(original, 2_500, "Dinner", food), 30L)!!
        val edited = entry("Dinner")
        assertEquals(original.id, edited.id)
        assertEquals(original.createdAtEpochMs, edited.createdAtEpochMs)
        assertEquals(-2_500L, edited.amountMinor)
        assertEquals(listOf(7_500L, 0L, 0L), balances())
        repo.undoChange(change, 40L)
        assertEquals(original, entry("Food"))
        assertEquals(listOf(9_000L, 0L, 0L), balances())
    }

    @Test fun editingATransferCanMoveItsDestinationAcrossCurrencies() = runBlocking {
        repo.recordTransfer(cash, wallet, 1_000, 1_000, "move", 20L)
        val before = entries()
        val out = entries().first { it.kind == EntryKind.TRANSFER_OUT }
        val incoming = entries().first { it.kind == EntryKind.TRANSFER_IN }
        // Edited from the incoming side: still treated as one transfer.
        val change = repo.updateEntry(incoming.id, EntryEdit(2_000, null, "move", out.occurredAtEpochMs, bank, 1_800), 30L)!!
        assertEquals(listOf(8_000L, 0L, 1_800L), balances())
        assertEquals("EUR", entries().first { it.id == incoming.id }.currencyCode)
        repo.undoChange(change, 40L)
        assertEquals(before, entries())
        assertEquals(listOf(9_000L, 1_000L, 0L), balances())
    }

    @Test fun invalidEditsChangeNothing() = runBlocking {
        repo.recordEntry(cash, EntryKind.EXPENSE, 1_000, "USD", null, "Food", 20L)
        repo.recordTransfer(cash, wallet, 500, 500, "move", 21L)
        val expense = entry("Food")
        val out = entries().first { it.kind == EntryKind.TRANSFER_OUT }
        val salaryCategory = db.ledgerDao().allCategories().first { it.name == "Salary" }.id
        assertRefused { repo.updateEntry(expense.id, editOf(expense, 0), 30L) }
        assertRefused { repo.updateEntry(expense.id, editOf(expense, 100, categoryId = salaryCategory), 30L) }
        assertRefused { repo.updateEntry(out.id, EntryEdit(500, null, "move", 1L, wallet, 400), 30L) } // same currency
        assertRefused { repo.updateEntry(out.id, EntryEdit(500, null, "move", 1L, cash, 500), 30L) } // into itself
        assertRefused { repo.updateEntry(out.id, EntryEdit(500, null, "move", 1L, "missing", 500), 30L) }
    }

    @Test fun anEditThatChangesNothingIsNotRecorded() = runBlocking {
        val salary = entry("Salary")
        assertNull(repo.updateEntry(salary.id, editOf(salary, 10_000), 20L))
        assertEquals(0, db.ledgerDao().allChanges().size)
    }

    @Test fun reversedEntriesAndReversalsCannotBeEdited() = runBlocking {
        val salary = entry("Salary")
        val reversal = repo.reverseEntry(salary.id, 20L)
        assertRefused { repo.updateEntry(salary.id, editOf(salary, 1), 30L) }
        assertRefused { repo.updateEntry(reversal.id, editOf(reversal, 1), 30L) }
    }

    @Test fun newerChangesMustBeUndoneFirstAndNothingUndoesTwice() = runBlocking {
        val salary = entry("Salary")
        val first = repo.updateEntry(salary.id, editOf(salary, 20_000), 20L)!!
        val second = repo.deleteEntry(salary.id, 30L)
        assertRefused { repo.undoChange(first, 40L) }
        repo.undoChange(second, 41L)
        repo.undoChange(first, 42L)
        assertEquals(salary, entry("Salary"))
        assertRefused { repo.undoChange(first, 43L) }
        assertRefused { repo.undoChange(second, 44L) }
    }

    @Test fun anAccountThatUndoStillNeedsCannotBeDeletedOrChangeCurrency() = runBlocking {
        repo.recordEntry(wallet, EntryKind.INCOME, 100, "USD", null, "tip", 20L)
        val change = repo.deleteEntry(entry("tip").id, 30L)
        assertTrue(repo.deleteBlocker(wallet) != null)
        assertRefused { repo.updateAccount(wallet, "Wallet", "EUR", 40L) }
        repo.undoChange(change, 50L)
        assertEquals(listOf(10_000L, 100L, 0L), balances())
    }

    @Test fun historySurvivesBackupAndStillUndoes() = runBlocking {
        val salary = entry("Salary")
        val change = repo.deleteEntry(salary.id, 20L)
        val bytes = LedgerSnapshotJson.encode(repo.exportSnapshot(30L))
        repo.replaceWith(LedgerSnapshotJson.decode(bytes), 40L)
        repo.undoChange(change, 50L)
        assertEquals(salary, entry("Salary"))
        assertEquals(listOf(10_000L, 0L, 0L), balances())
        // A change recorded after a restore still gets a newer id.
        assertTrue(repo.deleteEntry(salary.id, 60L) > change)
    }

    @Test fun aTransferIsOneLineAcrossAllAccountsAndFoundByEitherAccount() = runBlocking {
        repo.recordTransfer(cash, bank, 1_000, 900, "move", 20L)
        suspend fun kinds(filter: TransactionFilter) = repo.observeTransactions(filter).first().map { it.entry.kind }

        assertEquals(listOf(EntryKind.TRANSFER_OUT, EntryKind.INCOME), kinds(TransactionFilter()))
        assertEquals(listOf(EntryKind.TRANSFER_OUT), kinds(TransactionFilter(search = "bank")))
        assertEquals(listOf(EntryKind.TRANSFER_OUT), kinds(TransactionFilter(kind = EntryKind.TRANSFER_OUT)))
        // Filtered to the receiving account, its own side is the line.
        assertEquals(listOf(EntryKind.TRANSFER_IN), kinds(TransactionFilter(accountId = bank)))
        assertEquals(
            listOf(EntryKind.TRANSFER_IN),
            kinds(TransactionFilter(accountId = bank, kind = EntryKind.TRANSFER_OUT)),
        )
        assertEquals(2, repo.observeTransactionTotals(TransactionFilter()).first().sumOf { it.entryCount })
    }
}
