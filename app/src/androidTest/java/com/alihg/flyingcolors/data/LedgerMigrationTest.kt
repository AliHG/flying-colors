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
}
