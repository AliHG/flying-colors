package com.alihg.flyingcolors.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Runs on a device against a throwaway in-memory database (no SQLCipher, no real user data).
 * Guards the ledger invariant: stored balance == sum of entries, and failed writes change nothing.
 */
@RunWith(AndroidJUnit4::class)
class LedgerRepositoryTest {
    private lateinit var db: LedgerDatabase
    private lateinit var repo: LedgerRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LedgerDatabase::class.java).build()
        repo = LedgerRepository(db)
    }

    @After fun tearDown() = db.close()

    private suspend fun onlyAccount(): AccountEntity = db.ledgerDao().accounts().single()

    @Test fun defaultAccountIsCreatedOnce() = runBlocking {
        repo.ensureDefaultAccount(1L)
        repo.ensureDefaultAccount(2L)
        assertEquals(1, db.ledgerDao().accountCount())
    }

    @Test fun balanceEqualsSumOfEntries() = runBlocking {
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        repo.recordEntry(id, EntryKind.INCOME, 2550, "USD", null, "Salary", 10L)
        repo.recordEntry(id, EntryKind.EXPENSE, 1025, "USD", null, "Groceries", 20L)

        val check = repo.checkBalance(id)
        assertEquals(1525L, check.storedMinor)
        assertEquals(1525L, check.entriesMinor)
        assertTrue(check.isConsistent)
    }

    @Test fun rejectedEntryChangesNothing() = runBlocking {
        repo.createAccount("Bank", "EUR", 1L)
        val id = onlyAccount().id
        try {
            repo.recordEntry(id, EntryKind.INCOME, 500, "USD", null, "wrong currency", 10L)
            fail("Currency mismatch should be rejected")
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(0L, repo.checkBalance(id).storedMinor)
        assertEquals(0, repo.observeEntries(id).first().size)
    }

    @Test fun historyIsNewestFirst() = runBlocking {
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        repo.recordEntry(id, EntryKind.INCOME, 100, "USD", null, "first", 10L)
        repo.recordEntry(id, EntryKind.EXPENSE, 50, "USD", null, "second", 20L)
        assertEquals(listOf("second", "first"), repo.observeEntries(id).first().map { it.entry.note })
    }

    @Test fun monthTotalsOnlyCountThatMonth() = runBlocking {
        val utc = ZoneOffset.UTC
        fun ms(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(utc).toInstant().toEpochMilli()
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        repo.recordEntry(id, EntryKind.INCOME, 9999, "USD", null, "last month", ms(2026, 10, 31))
        repo.recordEntry(id, EntryKind.INCOME, 2550, "USD", null, "income", ms(2026, 11, 1))
        repo.recordEntry(id, EntryKind.EXPENSE, 1025, "USD", null, "expense", ms(2026, 11, 29))

        val totals = repo.observeMonthTotals(id, ms(2026, 11, 15), utc).first()
        assertEquals(2550L, totals.incomeMinor)
        assertEquals(1025L, totals.expenseMinor)
        assertEquals(1525L, totals.netMinor)
    }

    @Test fun defaultCategoriesSeededOnce() = runBlocking {
        repo.ensureDefaultCategories(1L)
        repo.ensureDefaultCategories(2L)
        assertEquals(DEFAULT_CATEGORIES.size, db.ledgerDao().categoryCount())
        assertTrue(repo.observeCategories(EntryKind.INCOME).first().any { it.name == "Salary" })
    }

    @Test fun categoryShowsInHistoryAndKindIsStored() = runBlocking {
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        val food = repo.createCategory("Food", EntryKind.EXPENSE, 1L)
        repo.recordEntry(id, EntryKind.EXPENSE, 1025, "USD", food.id, "Groceries", 10L)
        val row = repo.observeEntries(id).first().single()
        assertEquals("Food", row.categoryName)
        assertEquals(EntryKind.EXPENSE, row.entry.kind)
        assertEquals(-1025L, row.entry.amountMinor)
    }

    @Test fun categoryOfWrongKindIsRejectedAndChangesNothing() = runBlocking {
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        val salary = repo.createCategory("Salary", EntryKind.INCOME, 1L)
        try {
            repo.recordEntry(id, EntryKind.EXPENSE, 500, "USD", salary.id, "", 10L)
            fail("Income category on an expense should be rejected")
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(0L, repo.checkBalance(id).storedMinor)
        assertEquals(0, repo.observeEntries(id).first().size)
    }

    @Test fun nonPositiveAmountIsRejected() = runBlocking {
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        try {
            repo.recordEntry(id, EntryKind.INCOME, -5, "USD", null, "", 10L)
            fail("Negative amount should be rejected; the kind carries the sign")
        } catch (expected: IllegalArgumentException) {
        }
    }

    private suspend fun cashWithGroceries(): Pair<String, String> {
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        val food = repo.createCategory("Food", EntryKind.EXPENSE, 1L)
        repo.recordEntry(id, EntryKind.INCOME, 2550, "USD", null, "Salary", 10L)
        repo.recordEntry(id, EntryKind.EXPENSE, 1025, "USD", food.id, "Groceries", 20L)
        val groceries = repo.observeEntries(id).first().first { it.entry.note == "Groceries" }.entry.id
        return id to groceries
    }

    @Test fun reversalRestoresBalanceAndKeepsBothEntries() = runBlocking {
        val (id, groceries) = cashWithGroceries()
        val reversal = repo.reverseEntry(groceries, 30L)

        assertEquals(1025L, reversal.amountMinor)
        assertEquals(EntryKind.EXPENSE, reversal.kind)
        assertEquals(20L, reversal.occurredAtEpochMs) // dated like the original
        val check = repo.checkBalance(id)
        assertEquals(2550L, check.storedMinor)
        assertTrue(check.isConsistent)

        val history = repo.observeEntries(id).first()
        assertEquals(3, history.size)
        val original = history.single { it.entry.id == groceries }
        assertTrue(original.isReversed)
        val rev = history.single { it.isReversal }
        assertEquals("Groceries", rev.originalNote)
        assertEquals("Food", rev.categoryName)
    }

    @Test fun reversedExpenseLowersExpensesNotRaisesIncome() = runBlocking {
        val (id, groceries) = cashWithGroceries()
        repo.reverseEntry(groceries, 30L)
        val totals = repo.observeMonthTotals(id, 20L, java.time.ZoneOffset.UTC).first()
        assertEquals(2550L, totals.incomeMinor)
        assertEquals(0L, totals.expenseMinor)
    }

    @Test fun cannotReverseTwiceOrReverseAReversal() = runBlocking {
        val (id, groceries) = cashWithGroceries()
        val reversal = repo.reverseEntry(groceries, 30L)
        try {
            repo.reverseEntry(groceries, 40L)
            fail("Second reversal should be rejected")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            repo.reverseEntry(reversal.id, 40L)
            fail("Reversing a reversal should be rejected")
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(2550L, repo.checkBalance(id).storedMinor)
        assertEquals(3, repo.observeEntries(id).first().size)
    }

    @Test fun showInDefaultCurrencyIsStoredAndToggled() = runBlocking {
        repo.createAccount("Bank", "EUR", 1L, showInDefaultCurrency = true)
        val bank = onlyAccount()
        assertTrue(bank.showInDefaultCurrency)
        repo.setShowInDefaultCurrency(bank.id, false, 2L)
        assertFalse(onlyAccount().showInDefaultCurrency)
        assertEquals(0L, repo.checkBalance(bank.id).storedMinor) // display option never touches money
    }

    @Test fun manualRateIsSavedReplacedAndRemoved() = runBlocking {
        repo.setManualRate("usd", "EGP", "48,50", 1L)
        assertEquals(listOf(Triple("USD", "EGP", "48.5")), repo.observeManualRates().first().map { Triple(it.baseCode, it.quoteCode, it.rate) })

        // Setting the reverse direction replaces it: only one rate per pair.
        repo.setManualRate("EGP", "USD", "0.02", 2L)
        assertEquals(listOf(Triple("EGP", "USD", "0.02")), repo.observeManualRates().first().map { Triple(it.baseCode, it.quoteCode, it.rate) })

        repo.removeManualRate("USD", "EGP", 3L) // either direction removes the pair
        assertEquals(0, repo.observeManualRates().first().size)
    }

    @Test fun badManualRatesAreRejected() = runBlocking {
        for ((base, quote, rate) in listOf(
            Triple("USD", "USD", "1"), Triple("USD", "QQQ", "1"), Triple("USD", "EGP", "0"),
            Triple("USD", "EGP", "-3"), Triple("USD", "EGP", "abc"), Triple("USD", "EGP", "1.123456789"),
        )) {
            try {
                repo.setManualRate(base, quote, rate, 1L)
                fail("Should reject $base/$quote = $rate")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertEquals(0, repo.observeManualRates().first().size)
    }
}
