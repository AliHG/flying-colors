package com.alihg.flyingcolors.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upgrades a real v1 database (fixture mirrors the data on the test phone) and checks that
 * Room accepts the v2 schema and that no money or history is lost. Plain SQLite, no real user data.
 */
@RunWith(AndroidJUnit4::class)
class LedgerMigrationTest {
    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LedgerDatabase::class.java)

    @Test
    fun migrate1To2_keepsEntriesAndBalances() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1425, 1, 4)")
            execSQL("INSERT INTO accounts VALUES ('bank', 'Bank', 'EUR', 0, 1, 1)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 2550, 'USD', 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', -1025, 'USD', 'Groceries', 3, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e3', 'cash', -100, 'USD', 'hh', 4, 4)")
            execSQL("INSERT INTO audit_events VALUES ('a1', 'e1', 'ledger_entry_recorded', 1, 2)")
            close()
        }

        // Validates the migrated schema against app/schemas/.../2.json (tables, columns, FKs, indices).
        val migrated = helper.runMigrationsAndValidate(dbName, 2, true, MIGRATION_1_2)

        migrated.query("SELECT id, kind, amountMinor, categoryId, note FROM ledger_entries ORDER BY id").use { c ->
            assertEquals(3, c.count)
            val expected = listOf(
                listOf("e1", "INCOME", 2550L, "Salary"),
                listOf("e2", "EXPENSE", -1025L, "Groceries"),
                listOf("e3", "EXPENSE", -100L, "hh"),
            )
            expected.forEach { row ->
                c.moveToNext()
                assertEquals(row[0], c.getString(0))
                assertEquals(row[1], c.getString(1))
                assertEquals(row[2], c.getLong(2))
                assertTrue(c.isNull(3))
                assertEquals(row[3], c.getString(4))
            }
        }
        migrated.query("SELECT COUNT(*) FROM audit_events").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        migrated.query("PRAGMA foreign_key_check").use { c -> assertEquals(0, c.count) }
        migrated.close()

        // Open through Room with the app's real migration list and check the ledger invariant.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.databaseBuilder(context, LedgerDatabase::class.java, dbName)
            .addMigrations(*LEDGER_MIGRATIONS)
            .build()
        try {
            val repo = LedgerRepository(db)
            runBlocking {
                val check = repo.checkBalance("cash")
                assertEquals(1425L, check.storedMinor)
                assertTrue(check.isConsistent)
                val history = repo.observeEntries("cash").first()
                assertEquals(listOf("hh", "Groceries", "Salary"), history.map { it.entry.note })
                assertNull(history.first().categoryName)
            }
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate2To3_addsReversalLinkAndKeepsData() {
        helper.createDatabase(dbName, 2).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1425, 1, 4)")
            execSQL("INSERT INTO categories VALUES ('food', 'Food & groceries', 'EXPENSE', 1)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 'INCOME', 2550, 'USD', NULL, 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', 'EXPENSE', -1025, 'USD', 'food', 'Groceries', 3, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e3', 'cash', 'EXPENSE', -100, 'USD', NULL, 'hh', 4, 4)")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(dbName, 3, true, MIGRATION_2_3)
        migrated.query("SELECT COUNT(*), COUNT(reversesEntryId), SUM(amountMinor) FROM ledger_entries").use { c ->
            c.moveToFirst()
            assertEquals(3, c.getInt(0))
            assertEquals(0, c.getInt(1)) // no existing entry is a reversal
            assertEquals(1425L, c.getLong(2))
        }
        migrated.query("SELECT categoryId FROM ledger_entries WHERE id = 'e2'").use { c ->
            c.moveToFirst(); assertEquals("food", c.getString(0))
        }
        migrated.query("PRAGMA foreign_key_check").use { c -> assertEquals(0, c.count) }
        migrated.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate1To3_fullPathOpensAndReverses() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 2550, 'USD', 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', -1025, 'USD', 'Groceries', 3, 3)")
            close()
        }
        helper.runMigrationsAndValidate(dbName, 3, true, *LEDGER_MIGRATIONS).close()

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.databaseBuilder(context, LedgerDatabase::class.java, dbName)
            .addMigrations(*LEDGER_MIGRATIONS)
            .build()
        try {
            val repo = LedgerRepository(db)
            runBlocking {
                repo.reverseEntry("e2", 10L) // an entry created before reversals existed can be reversed
                val check = repo.checkBalance("cash")
                assertEquals(2550L, check.storedMinor)
                assertTrue(check.isConsistent)
            }
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrate3To4_addsDisplayOptionOffByDefault() {
        helper.createDatabase(dbName, 3).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 4)")
            execSQL("INSERT INTO accounts VALUES ('bank', 'Bank', 'EUR', 0, 1, 1)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 'INCOME', 2550, 'USD', NULL, 'Salary', 2, 2, NULL)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', 'EXPENSE', -1025, 'USD', NULL, 'Groceries', 3, 3, NULL)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4)
        migrated.query("SELECT COUNT(*), SUM(showInDefaultCurrency), SUM(balanceMinor) FROM accounts").use { c ->
            c.moveToFirst()
            assertEquals(2, c.getInt(0))
            assertEquals(0, c.getInt(1))
            assertEquals(1525L, c.getLong(2))
        }
        migrated.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate1To4_fullPathValidates() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 2550, 'USD', 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', -1025, 'USD', 'Groceries', 3, 3)")
            close()
        }
        helper.runMigrationsAndValidate(dbName, 4, true, *LEDGER_MIGRATIONS).close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate4To5_addsEmptyManualRates() {
        helper.createDatabase(dbName, 4).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 4, 1)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(dbName, 5, true, MIGRATION_4_5)
        migrated.query("SELECT COUNT(*) FROM manual_rates").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        migrated.query("SELECT showInDefaultCurrency, balanceMinor FROM accounts").use { c ->
            c.moveToFirst(); assertEquals(1, c.getInt(0)); assertEquals(1525L, c.getLong(1))
        }
        migrated.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate1To5_fullPathValidates() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 2550, 'USD', 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', -1025, 'USD', 'Groceries', 3, 3)")
            close()
        }
        helper.runMigrationsAndValidate(dbName, 5, true, *LEDGER_MIGRATIONS).close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate5To6_addsTransferLinkEmpty() {
        helper.createDatabase(dbName, 5).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 4, 0)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 'INCOME', 2550, 'USD', NULL, 'Salary', 2, 2, NULL)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', 'EXPENSE', -1025, 'USD', NULL, 'Groceries', 3, 3, NULL)")
            execSQL("INSERT INTO manual_rates VALUES ('USD', 'SAR', '3.8', 5)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(dbName, 6, true, MIGRATION_5_6)
        migrated.query("SELECT COUNT(*), COUNT(transferGroupId), SUM(amountMinor) FROM ledger_entries").use { c ->
            c.moveToFirst(); assertEquals(2, c.getInt(0)); assertEquals(0, c.getInt(1)); assertEquals(1525L, c.getLong(2))
        }
        migrated.query("SELECT COUNT(*) FROM manual_rates").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        migrated.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate1To6_fullPathValidates() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 2550, 'USD', 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', -1025, 'USD', 'Groceries', 3, 3)")
            close()
        }
        helper.runMigrationsAndValidate(dbName, 6, true, *LEDGER_MIGRATIONS).close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate6To7_addsEmptyHistoryAndKeepsData() {
        helper.createDatabase(dbName, 6).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 4, 0)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 'INCOME', 2550, 'USD', NULL, 'Salary', 2, 2, NULL, NULL)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', 'EXPENSE', -1025, 'USD', NULL, 'Groceries', 3, 3, NULL, NULL)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)
        migrated.query("SELECT COUNT(*), SUM(amountMinor) FROM ledger_entries").use { c ->
            c.moveToFirst(); assertEquals(2, c.getInt(0)); assertEquals(1525L, c.getLong(1))
        }
        migrated.query("SELECT COUNT(*) FROM change_log").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        migrated.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate1To7_fullPathValidates() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 2550, 'USD', 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', -1025, 'USD', 'Groceries', 3, 3)")
            close()
        }
        helper.runMigrationsAndValidate(dbName, 7, true, *LEDGER_MIGRATIONS).close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate7To8_numbersAccountsByNameAndKeepsEverything() {
        helper.createDatabase(dbName, 7).apply {
            execSQL("INSERT INTO accounts VALUES ('c', 'Cash', 'USD', 1525, 1, 4, 1)")
            execSQL("INSERT INTO accounts VALUES ('b', 'Bank', 'EUR', 0, 2, 2, 0)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'c', 'INCOME', 1525, 'USD', NULL, 'Salary', 2, 2, NULL, NULL)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate(dbName, 8, true, MIGRATION_7_8)
        migrated.query("SELECT id, sortOrder, iconKey, colorKey, balanceMinor, showInDefaultCurrency FROM accounts ORDER BY sortOrder").use { c ->
            c.moveToNext()
            assertEquals(listOf("b", 0, "card", "blue", 0L, 0), listOf(c.getString(0), c.getInt(1), c.getString(2), c.getString(3), c.getLong(4), c.getInt(5)))
            c.moveToNext()
            assertEquals(listOf("c", 1, "card", "blue", 1525L, 1), listOf(c.getString(0), c.getInt(1), c.getString(2), c.getString(3), c.getLong(4), c.getInt(5)))
        }
        migrated.query("SELECT COUNT(*) FROM account_dividers").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        migrated.query("SELECT COUNT(*) FROM ledger_entries").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        migrated.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate1To8_fullPathValidates() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('cash', 'Cash', 'USD', 1525, 1, 3)")
            execSQL("INSERT INTO ledger_entries VALUES ('e1', 'cash', 2550, 'USD', 'Salary', 2, 2)")
            execSQL("INSERT INTO ledger_entries VALUES ('e2', 'cash', -1025, 'USD', 'Groceries', 3, 3)")
            close()
        }
        helper.runMigrationsAndValidate(dbName, 8, true, *LEDGER_MIGRATIONS).close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }
}
