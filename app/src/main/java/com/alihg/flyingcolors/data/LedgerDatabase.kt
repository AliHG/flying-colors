package com.alihg.flyingcolors.data

import android.content.Context
import androidx.room.Database
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.SecureRandom
import java.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

@Database(
    entities = [AccountEntity::class, CategoryEntity::class, LedgerEntryEntity::class, AuditEventEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao
}

class LedgerDatabaseFactory(private val context: Context) {
    fun create(): LedgerDatabase {
        System.loadLibrary("sqlcipher")
        val passphrase = databasePassphrase()
        // Explicit migrations only. Never add fallbackToDestructiveMigration(): this is ledger data.
        return Room.databaseBuilder(context, LedgerDatabase::class.java, "flying-colors-ledger.db")
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .addMigrations(*LEDGER_MIGRATIONS)
            .build()
    }

    private fun databasePassphrase(): ByteArray {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        val preferences = EncryptedSharedPreferences.create(
            context,
            "ledger_key_material",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        val existing = preferences.getString("database_passphrase", null)
        if (existing != null) return Base64.getDecoder().decode(existing)

        return ByteArray(32).also { bytes ->
            SecureRandom().nextBytes(bytes)
            preferences.edit().putString("database_passphrase", Base64.getEncoder().encodeToString(bytes)).commit()
        }
    }
}

@Dao
interface LedgerDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccount(account: AccountEntity)

    @Query("SELECT * FROM accounts ORDER BY name")
    suspend fun accounts(): List<AccountEntity>

    @Query("SELECT currencyCode FROM accounts WHERE id = :accountId")
    suspend fun accountCurrency(accountId: String): String?

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun accountCount(): Int

    @Query("SELECT * FROM accounts ORDER BY name")
    fun observeAccounts(): kotlinx.coroutines.flow.Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE id = :accountId")
    fun observeAccount(accountId: String): kotlinx.coroutines.flow.Flow<AccountEntity?>

    @Query("SELECT balanceMinor FROM accounts WHERE id = :accountId")
    suspend fun accountBalance(accountId: String): Long?

    /** Newest first; ties broken by insertion time so same-millisecond entries stay in order. */
    @Query(
        """
        SELECT ledger_entries.*,
               categories.name AS categoryName,
               reversal.id AS reversedByEntryId,
               original.note AS originalNote
        FROM ledger_entries
        LEFT JOIN categories ON categories.id = ledger_entries.categoryId
        LEFT JOIN ledger_entries AS reversal ON reversal.reversesEntryId = ledger_entries.id
        LEFT JOIN ledger_entries AS original ON original.id = ledger_entries.reversesEntryId
        WHERE ledger_entries.accountId = :accountId
        ORDER BY ledger_entries.occurredAtEpochMs DESC, ledger_entries.createdAtEpochMs DESC
        LIMIT :limit
        """,
    )
    fun observeEntries(accountId: String, limit: Int): kotlinx.coroutines.flow.Flow<List<EntryWithCategory>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(category: CategoryEntity)

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun categoryCount(): Int

    @Query("SELECT kind FROM categories WHERE id = :categoryId")
    suspend fun categoryKind(categoryId: String): EntryKind?

    /** Alphabetical, with the catch-all "Other" last. */
    @Query(
        "SELECT * FROM categories WHERE kind = :kind " +
            "ORDER BY CASE WHEN name = 'Other' THEN 1 ELSE 0 END, name COLLATE NOCASE",
    )
    fun observeCategories(kind: EntryKind): kotlinx.coroutines.flow.Flow<List<CategoryEntity>>

    /**
     * Totals are always computed from entries, never stored, so they can't drift.
     * Grouped by kind (not sign) so a reversal nets against its own kind: reversing a $10 expense
     * lowers expenses by $10 rather than showing up as $10 of income.
     */
    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN kind = 'INCOME' THEN amountMinor ELSE 0 END), 0) AS incomeMinor,
            COALESCE(SUM(CASE WHEN kind = 'EXPENSE' THEN -amountMinor ELSE 0 END), 0) AS expenseMinor
        FROM ledger_entries
        WHERE accountId = :accountId
          AND occurredAtEpochMs >= :fromEpochMs
          AND occurredAtEpochMs < :toEpochMs
        """,
    )
    fun observePeriodTotals(accountId: String, fromEpochMs: Long, toEpochMs: Long): kotlinx.coroutines.flow.Flow<PeriodTotals>

    @Query("SELECT COALESCE(SUM(amountMinor), 0) FROM ledger_entries WHERE accountId = :accountId")
    suspend fun entrySum(accountId: String): Long

    @Query("SELECT * FROM ledger_entries WHERE id = :entryId")
    suspend fun entry(entryId: String): LedgerEntryEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM ledger_entries WHERE reversesEntryId = :entryId)")
    suspend fun isReversed(entryId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntry(entry: LedgerEntryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditEvent(event: AuditEventEntity)

    @Query("UPDATE accounts SET balanceMinor = balanceMinor + :deltaMinor, updatedAtEpochMs = :updatedAtEpochMs WHERE id = :accountId")
    suspend fun applyBalanceDelta(accountId: String, deltaMinor: Long, updatedAtEpochMs: Long): Int
}
