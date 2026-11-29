package com.alihg.flyingcolors.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
        repo.recordEntry(id, 2550, "USD", "Salary", 10L)
        repo.recordEntry(id, -1025, "USD", "Groceries", 20L)

        val check = repo.checkBalance(id)
        assertEquals(1525L, check.storedMinor)
        assertEquals(1525L, check.entriesMinor)
        assertTrue(check.isConsistent)
    }

    @Test fun rejectedEntryChangesNothing() = runBlocking {
        repo.createAccount("Bank", "EUR", 1L)
        val id = onlyAccount().id
        try {
            repo.recordEntry(id, 500, "USD", "wrong currency", 10L)
            fail("Currency mismatch should be rejected")
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(0L, repo.checkBalance(id).storedMinor)
        assertEquals(0, repo.observeEntries(id).first().size)
    }

    @Test fun historyIsNewestFirst() = runBlocking {
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        repo.recordEntry(id, 100, "USD", "first", 10L)
        repo.recordEntry(id, -50, "USD", "second", 20L)
        assertEquals(listOf("second", "first"), repo.observeEntries(id).first().map { it.note })
    }

    @Test fun monthTotalsOnlyCountThatMonth() = runBlocking {
        val utc = ZoneOffset.UTC
        fun ms(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(utc).toInstant().toEpochMilli()
        repo.createAccount("Cash", "USD", 1L)
        val id = onlyAccount().id
        repo.recordEntry(id, 9999, "USD", "last month", ms(2026, 10, 31))
        repo.recordEntry(id, 2550, "USD", "income", ms(2026, 11, 1))
        repo.recordEntry(id, -1025, "USD", "expense", ms(2026, 11, 29))

        val totals = repo.observeMonthTotals(id, ms(2026, 11, 15), utc).first()
        assertEquals(2550L, totals.incomeMinor)
        assertEquals(1025L, totals.expenseMinor)
        assertEquals(1525L, totals.netMinor)
    }
}
