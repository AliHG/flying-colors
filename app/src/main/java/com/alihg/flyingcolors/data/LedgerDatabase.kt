package com.alihg.flyingcolors.data

import androidx.room.Database
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase

/** Current schema version. Backups record it so a restore can check compatibility. */
const val LEDGER_SCHEMA_VERSION = 5

@Database(
    entities = [
        AccountEntity::class, CategoryEntity::class, LedgerEntryEntity::class, AuditEventEntity::class,
        ManualRateEntity::class,
    ],
    version = LEDGER_SCHEMA_VERSION,
    exportSchema = true,
)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao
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

    @Query("UPDATE accounts SET showInDefaultCurrency = :show, updatedAtEpochMs = :nowEpochMs WHERE id = :accountId")
    suspend fun setShowInDefaultCurrency(accountId: String, show: Boolean, nowEpochMs: Long): Int

    @Query("UPDATE accounts SET balanceMinor = balanceMinor + :deltaMinor, updatedAtEpochMs = :updatedAtEpochMs WHERE id = :accountId")
    suspend fun applyBalanceDelta(accountId: String, deltaMinor: Long, updatedAtEpochMs: Long): Int

    // --- Backup export / restore (whole-ledger operations, always called inside one transaction) ---

    @Query("SELECT * FROM manual_rates ORDER BY baseCode, quoteCode")
    fun observeManualRates(): kotlinx.coroutines.flow.Flow<List<ManualRateEntity>>

    @Query("SELECT * FROM manual_rates ORDER BY baseCode, quoteCode")
    suspend fun allManualRates(): List<ManualRateEntity>

    /** Setting a pair again replaces its rate (it's a setting, not ledger history). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putManualRate(rate: ManualRateEntity)

    @Query("DELETE FROM manual_rates WHERE (baseCode = :a AND quoteCode = :b) OR (baseCode = :b AND quoteCode = :a)")
    suspend fun deleteManualRatePair(a: String, b: String): Int

    @Query("DELETE FROM manual_rates")
    suspend fun deleteAllManualRates()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertManualRates(rates: List<ManualRateEntity>)

    @Query("SELECT * FROM categories ORDER BY id")
    suspend fun allCategories(): List<CategoryEntity>

    @Query("SELECT * FROM ledger_entries ORDER BY createdAtEpochMs, id")
    suspend fun allEntries(): List<LedgerEntryEntity>

    @Query("SELECT * FROM audit_events ORDER BY createdAtEpochMs, id")
    suspend fun allAuditEvents(): List<AuditEventEntity>

    @Query("DELETE FROM audit_events")
    suspend fun deleteAllAuditEvents()

    /** Reversals first: they reference other entries (ON DELETE RESTRICT). */
    @Query("DELETE FROM ledger_entries WHERE reversesEntryId IS NOT NULL")
    suspend fun deleteAllReversals()

    @Query("DELETE FROM ledger_entries")
    suspend fun deleteAllEntries()

    @Query("DELETE FROM categories")
    suspend fun deleteAllCategories()

    @Query("DELETE FROM accounts")
    suspend fun deleteAllAccounts()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccounts(accounts: List<AccountEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategories(categories: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntries(entries: List<LedgerEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditEvents(events: List<AuditEventEntity>)
}
