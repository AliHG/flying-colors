package com.alihg.flyingcolors.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Ordering, dividers and account looks, on a throwaway in-memory ledger. */
@RunWith(AndroidJUnit4::class)
class AccountListDataTest {
    private lateinit var db: LedgerDatabase
    private lateinit var repo: LedgerRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LedgerDatabase::class.java).build()
        repo = LedgerRepository(db)
        runBlocking {
            repo.createAccount("Zed", "USD", 1L)
            repo.createAccount("Alpha", "EUR", 2L)
            repo.createAccount("Mid", "SAR", 3L)
        }
    }

    @After fun tearDown() = db.close()

    private suspend fun id(name: String) = db.ledgerDao().accounts().first { it.name == name }.id

    /** Names in list order; positions must always be exactly 0..n-1. */
    private suspend fun list(): List<String> {
        val rows = db.ledgerDao().accounts().map { it.sortOrder to it.name } +
            db.ledgerDao().dividers().map { it.sortOrder to "[" + it.name + "]" }
        val sorted = rows.sortedBy { it.first }
        assertEquals(sorted.indices.toList(), sorted.map { it.first })
        return sorted.map { it.second }
    }

    @Test fun newAccountsGoToTheEnd() = runBlocking {
        assertEquals(listOf("Zed", "Alpha", "Mid"), list())
    }

    @Test fun movingAndDividersKeepOneContiguousOrder() = runBlocking {
        val first = repo.createDivider(1, "SAR", 10L, "Banks")
        assertEquals(listOf("Zed", "[Banks]", "Alpha", "Mid"), list())
        repo.moveListItem(id("Mid"), 0, 11L)
        assertEquals(listOf("Mid", "Zed", "[Banks]", "Alpha"), list())
        repo.moveListItem(first.id, 99, 12L)
        assertEquals(listOf("Mid", "Zed", "Alpha", "[Banks]"), list())
    }

    @Test fun aNewDividerHasNoNameAndShowsItsTotal() = runBlocking {
        val divider = repo.createDivider(0, "SAR", 10L)
        assertEquals("", divider.name)
        assertEquals(true, divider.showSum)
        repo.updateDivider(divider.id, "  Home  ", false, "USD", 11L)
        val saved = db.ledgerDao().dividers().single()
        assertEquals(listOf("Home", false, "USD"), listOf(saved.name, saved.showSum, saved.sumCurrency))
    }

    @Test fun deletingADividerKeepsAccountsAndCanBeRestoredInPlace() = runBlocking {
        val divider = repo.createDivider(2, "SAR", 10L, "G")
        val before = list()
        val deleted = repo.deleteDivider(divider.id, 11L)
        assertEquals(listOf("Zed", "Alpha", "Mid"), list())
        repo.restoreDivider(deleted, 12L)
        repo.restoreDivider(deleted, 13L) // a second restore does nothing
        assertEquals(before, list())
    }

    @Test fun deletingAnEmptyAccountClosesTheGap() = runBlocking {
        repo.createDivider(1, "SAR", 10L, "G")
        repo.deleteAccount(id("Alpha"), 11L)
        assertEquals(listOf("Zed", "[G]", "Mid"), list())
    }

    @Test fun iconAndColourAreSavedAlone() = runBlocking {
        repo.updateAccount(id("Zed"), "Zed", "USD", 10L, iconKey = "wallet", colorKey = "red")
        val saved = db.ledgerDao().accounts().first { it.name == "Zed" }
        assertEquals(listOf("wallet", "red"), listOf(saved.iconKey, saved.colorKey))
    }

    @Test fun orderDividersAndLooksSurviveABackup() = runBlocking {
        repo.createDivider(1, "USD", 10L, "G")
        repo.moveListItem(id("Mid"), 0, 11L)
        repo.updateAccount(id("Zed"), "Zed", "USD", 12L, iconKey = "bank", colorKey = "teal")
        val before = repo.exportSnapshot(0)
        repo.replaceWith(LedgerSnapshotJson.decode(LedgerSnapshotJson.encode(before)), 20L)
        val after = repo.exportSnapshot(0)
        assertEquals(before.accounts, after.accounts)
        assertEquals(before.dividers, after.dividers)
        assertEquals(listOf("Mid", "Zed", "[G]", "Alpha"), list())
    }
}
