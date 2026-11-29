package com.alihg.flyingcolors.data

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

/**
 * Key-loss scenarios against real SQLCipher files, using a fake key store and test-only database names.
 * The app's real key and ledger are never touched.
 */
@RunWith(AndroidJUnit4::class)
class LedgerDatabaseOpenerTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "opener-test.db"

    private class FakeKeyStore(var current: KeyResult = KeyResult.Missing) : DatabaseKeyStore {
        var created = 0
        var newSlots = 0
        override fun read() = current
        override fun create(): ByteArray {
            created++
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            current = KeyResult.Found(bytes.copyOf())
            return bytes
        }
        override fun startNewKeySlot() {
            newSlots++
            current = KeyResult.Missing
        }
    }

    private fun opener(keys: DatabaseKeyStore) = LedgerDatabaseOpener(context, keys, dbName)

    private fun dbFile(): File = context.getDatabasePath(dbName)

    @Before @After fun cleanUp() {
        context.deleteDatabase(dbName)
        dbFile().parentFile?.listFiles { f -> f.name.startsWith("$dbName") }?.forEach { it.delete() }
    }

    /** Creates an encrypted ledger with one account, using [keys]. */
    private fun createLedger(keys: FakeKeyStore) {
        val ready = opener(keys).open() as OpenResult.Ready
        runBlocking { LedgerRepository(ready.database).createAccount("Cash", "USD", 1L) }
        ready.database.close()
    }

    @Test fun freshInstallCreatesKeyAndReopens() {
        val keys = FakeKeyStore()
        createLedger(keys)
        assertEquals(1, keys.created)

        val again = opener(keys).open()
        assertTrue(again is OpenResult.Ready)
        val accounts = runBlocking { (again as OpenResult.Ready).database.ledgerDao().accounts() }
        assertEquals(listOf("Cash"), accounts.map { it.name })
        (again as OpenResult.Ready).database.close()
        assertEquals(1, keys.created) // no second key
    }

    @Test fun missingKeyWithExistingDataNeverCreatesANewKey() {
        createLedger(FakeKeyStore())
        val lost = FakeKeyStore(KeyResult.Missing)

        val result = opener(lost).open()
        assertTrue(result is OpenResult.KeyMissing)
        assertEquals(0, lost.created)
        assertTrue(dbFile().exists())
    }

    @Test fun unreadableKeyIsReportedNotThrown() {
        createLedger(FakeKeyStore())
        val broken = FakeKeyStore(KeyResult.Unreadable(java.security.KeyStoreException("simulated")))
        assertTrue(opener(broken).open() is OpenResult.KeyUnreadable)
        assertTrue(dbFile().exists())
    }

    @Test fun wrongKeyIsReportedAndFileIsUntouched() {
        createLedger(FakeKeyStore())
        val sizeBefore = dbFile().length()
        val wrong = FakeKeyStore(KeyResult.Found(ByteArray(32) { 7 }))

        val result = opener(wrong).open()
        assertTrue("expected CannotDecrypt, got $result", result is OpenResult.CannotDecrypt)
        assertTrue(dbFile().exists())
        assertEquals(sizeBefore, dbFile().length())
    }

    @Test fun startOverKeepsOldFilesAsideAndOpensEmptyLedger() {
        createLedger(FakeKeyStore())
        val lost = FakeKeyStore(KeyResult.Missing)
        assertTrue(opener(lost).open() is OpenResult.KeyMissing)

        val moved = opener(lost).moveUnreadableDataAside(123L)
        assertTrue(moved.isNotEmpty())
        assertTrue(moved.all { it.exists() && it.name.endsWith(".unreadable-123") })
        assertFalse(dbFile().exists())
        assertEquals(1, lost.newSlots)

        val fresh = opener(lost).open()
        assertTrue(fresh is OpenResult.Ready)
        assertEquals(0, runBlocking { (fresh as OpenResult.Ready).database.ledgerDao().accountCount() })
        (fresh as OpenResult.Ready).database.close()
    }
}
