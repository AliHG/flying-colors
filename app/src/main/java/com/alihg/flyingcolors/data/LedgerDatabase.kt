package com.alihg.flyingcolors.data

import androidx.room.Database
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase

/**
 * Shared joins + filter for the all-transactions screen. Parameters:
 * :fromEpochMs/:toEpochMs date range (to is exclusive); :accountId null = all;
 * :categoryMode 0 = any, 1 = uncategorized only, 2 = exactly :categoryId; :kind null = both;
 * :pattern '' = no search, else a LIKE pattern (with % _ ! escaped by '!') matched against the note,
 * category, account, and (for reversals) the original entry's note. LIKE is case-insensitive for ASCII.
 */
// Across all accounts (accountId null) a transfer is one line: the sending side stands for both.
private const val TRANSACTION_FILTER = """
    FROM ledger_entries AS e
    JOIN accounts AS a ON a.id = e.accountId
    LEFT JOIN categories AS c ON c.id = e.categoryId
    LEFT JOIN ledger_entries AS original ON original.id = e.reversesEntryId
    WHERE e.occurredAtEpochMs >= :fromEpochMs AND e.occurredAtEpochMs < :toEpochMs
      AND (:accountId IS NULL OR e.accountId = :accountId)
      AND (:categoryMode = 0
           OR (:categoryMode = 1 AND e.categoryId IS NULL)
           OR (:categoryMode = 2 AND e.categoryId = :categoryId))
      AND (:kind IS NULL OR e.kind = :kind OR (:kind = 'TRANSFER_OUT' AND e.kind = 'TRANSFER_IN'))
      AND NOT (:accountId IS NULL AND e.kind = 'TRANSFER_IN')
      AND (:pattern = ''
           OR e.note LIKE :pattern ESCAPE '!'
           OR c.name LIKE :pattern ESCAPE '!'
           OR a.name LIKE :pattern ESCAPE '!'
           OR original.note LIKE :pattern ESCAPE '!'
           OR EXISTS (SELECT 1 FROM ledger_entries AS p JOIN accounts AS pa ON pa.id = p.accountId
                      WHERE p.transferGroupId = e.transferGroupId AND p.id != e.id
                        AND pa.name LIKE :pattern ESCAPE '!'))
"""

/** Current schema version. Backups record it so a restore can check compatibility. */
const val LEDGER_SCHEMA_VERSION = 8

@Database(
    entities = [
        AccountEntity::class, CategoryEntity::class, LedgerEntryEntity::class, AuditEventEntity::class,
        ManualRateEntity::class, ChangeLogEntity::class, DividerEntity::class,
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

    @Query("SELECT * FROM accounts ORDER BY sortOrder, name")
    suspend fun accounts(): List<AccountEntity>

    @Query("SELECT currencyCode FROM accounts WHERE id = :accountId")
    suspend fun accountCurrency(accountId: String): String?

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun accountCount(): Int

    @Query("SELECT * FROM accounts ORDER BY sortOrder, name")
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
               original.note AS originalNote,
               (SELECT pa.name FROM ledger_entries AS p JOIN accounts AS pa ON pa.id = p.accountId
                 WHERE p.transferGroupId = ledger_entries.transferGroupId AND p.id != ledger_entries.id) AS transferAccountName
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

    /** The other side of a transfer. */
    @Query("SELECT * FROM ledger_entries WHERE transferGroupId = :groupId AND id != :excludeId LIMIT 1")
    suspend fun transferPartner(groupId: String, excludeId: String): LedgerEntryEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM ledger_entries WHERE reversesEntryId = :entryId)")
    suspend fun isReversed(entryId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntry(entry: LedgerEntryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditEvent(event: AuditEventEntity)

    @Query("SELECT COUNT(*) FROM accounts WHERE name = :name COLLATE NOCASE AND id != :excludeId")
    suspend fun countAccountsNamed(name: String, excludeId: String): Int

    @Query("SELECT COUNT(*) FROM ledger_entries WHERE accountId = :accountId")
    suspend fun entryCount(accountId: String): Int

    @Query("UPDATE accounts SET name = :name, currencyCode = :currencyCode, updatedAtEpochMs = :nowEpochMs WHERE id = :accountId")
    suspend fun updateAccountDetails(accountId: String, name: String, currencyCode: String, nowEpochMs: Long): Int

    @Query("DELETE FROM accounts WHERE id = :accountId")
    suspend fun deleteAccount(accountId: String): Int

    @Query("UPDATE accounts SET showInDefaultCurrency = :show, updatedAtEpochMs = :nowEpochMs WHERE id = :accountId")
    suspend fun setShowInDefaultCurrency(accountId: String, show: Boolean, nowEpochMs: Long): Int

    @Query("UPDATE accounts SET balanceMinor = balanceMinor + :deltaMinor, updatedAtEpochMs = :updatedAtEpochMs WHERE id = :accountId")
    suspend fun applyBalanceDelta(accountId: String, deltaMinor: Long, updatedAtEpochMs: Long): Int

    /** The bare facts of every entry, for the month headers (which must cover all months, however many rows). */
    @Query("SELECT occurredAtEpochMs, currencyCode, kind, amountMinor FROM ledger_entries")
    fun observeMoneyMoves(): kotlinx.coroutines.flow.Flow<List<MoneyMove>>

    // --- The account list: dividers and order ---

    @Query("SELECT * FROM account_dividers ORDER BY sortOrder, name")
    fun observeDividers(): kotlinx.coroutines.flow.Flow<List<DividerEntity>>

    @Query("SELECT * FROM account_dividers ORDER BY sortOrder, name")
    suspend fun dividers(): List<DividerEntity>

    @Query("SELECT * FROM account_dividers WHERE id = :id")
    suspend fun divider(id: String): DividerEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDivider(divider: DividerEntity)

    @androidx.room.Update
    suspend fun updateDivider(divider: DividerEntity): Int

    @Query("DELETE FROM account_dividers WHERE id = :id")
    suspend fun deleteDivider(id: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDividers(dividers: List<DividerEntity>)

    @Query("DELETE FROM account_dividers")
    suspend fun deleteAllDividers()

    @Query("UPDATE accounts SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun setAccountSortOrder(id: String, sortOrder: Int)

    @Query("UPDATE account_dividers SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun setDividerSortOrder(id: String, sortOrder: Int)

    @Query("UPDATE accounts SET iconKey = :iconKey, colorKey = :colorKey, updatedAtEpochMs = :nowEpochMs WHERE id = :id")
    suspend fun setAccountLook(id: String, iconKey: String, colorKey: String, nowEpochMs: Long): Int

    // --- Delete, edit and undo ---

    @androidx.room.Update
    suspend fun updateEntry(entry: LedgerEntryEntity): Int

    @Query("DELETE FROM ledger_entries WHERE id = :entryId")
    suspend fun deleteEntry(entryId: String): Int

    @Query("SELECT * FROM ledger_entries WHERE reversesEntryId = :entryId")
    suspend fun reversalOf(entryId: String): LedgerEntryEntity?

    @Query("SELECT * FROM ledger_entries WHERE transferGroupId = :groupId")
    suspend fun transferSides(groupId: String): List<LedgerEntryEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertChange(change: ChangeLogEntity): Long

    @Query("SELECT * FROM change_log WHERE id = :id")
    suspend fun change(id: Long): ChangeLogEntity?

    @Query("SELECT * FROM change_log WHERE undoneAtEpochMs IS NULL ORDER BY id DESC")
    suspend fun activeChanges(): List<ChangeLogEntity>

    @Query("SELECT * FROM change_log ORDER BY id DESC LIMIT :limit")
    fun observeChanges(limit: Int): kotlinx.coroutines.flow.Flow<List<ChangeLogEntity>>

    @Query("UPDATE change_log SET undoneAtEpochMs = :nowEpochMs WHERE id = :id AND undoneAtEpochMs IS NULL")
    suspend fun markUndone(id: Long, nowEpochMs: Long): Int

    @Query("SELECT * FROM change_log ORDER BY id")
    suspend fun allChanges(): List<ChangeLogEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertChanges(changes: List<ChangeLogEntity>)

    @Query("DELETE FROM change_log")
    suspend fun deleteAllChanges()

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

    @Query(
        "SELECT e.*, a.name AS accountName, c.name AS categoryName, " +
            "(SELECT r.id FROM ledger_entries AS r WHERE r.reversesEntryId = e.id) AS reversedByEntryId, " +
            "original.note AS originalNote, " +
            "(SELECT pa.name FROM ledger_entries AS p JOIN accounts AS pa ON pa.id = p.accountId " +
            "WHERE p.transferGroupId = e.transferGroupId AND p.id != e.id) AS transferAccountName " + TRANSACTION_FILTER +
            " ORDER BY e.occurredAtEpochMs DESC, e.createdAtEpochMs DESC LIMIT :limit",
    )
    fun observeTransactions(
        fromEpochMs: Long, toEpochMs: Long, accountId: String?, categoryMode: Int, categoryId: String,
        kind: EntryKind?, pattern: String, limit: Int,
    ): kotlinx.coroutines.flow.Flow<List<TransactionRow>>

    @Query(
        "SELECT e.currencyCode AS currencyCode, " +
            "COALESCE(SUM(CASE WHEN e.kind = 'INCOME' THEN e.amountMinor ELSE 0 END), 0) AS incomeMinor, " +
            "COALESCE(SUM(CASE WHEN e.kind = 'EXPENSE' THEN -e.amountMinor ELSE 0 END), 0) AS expenseMinor, " +
            "COUNT(*) AS entryCount " + TRANSACTION_FILTER +
            " GROUP BY e.currencyCode ORDER BY e.currencyCode",
    )
    fun observeTransactionTotals(
        fromEpochMs: Long, toEpochMs: Long, accountId: String?, categoryMode: Int, categoryId: String,
        kind: EntryKind?, pattern: String,
    ): kotlinx.coroutines.flow.Flow<List<CurrencyTotals>>
}
