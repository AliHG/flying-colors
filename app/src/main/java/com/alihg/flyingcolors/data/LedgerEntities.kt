package com.alihg.flyingcolors.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

const val DEFAULT_ICON_KEY = "card"
const val DEFAULT_COLOR_KEY = "blue"

/** A named line in the account list; the accounts after it, up to the next divider, are its group. */
@Entity(tableName = "account_dividers")
data class DividerEntity(
    @PrimaryKey val id: String,
    /** May be blank. */
    val name: String,
    val showSum: Boolean,
    /** The currency the group's total is shown in. */
    val sumCurrency: String,
    val sortOrder: Int,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val currencyCode: String,
    val balanceMinor: Long = 0,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    /**
     * For an account in a foreign currency: also show its balance converted to the app's default currency
     * ("the account appears in both currencies"). Display-only; amounts stay in [currencyCode].
     */
    @ColumnInfo(defaultValue = "0")
    val showInDefaultCurrency: Boolean = false,
    /** Position in the one list shared with dividers. */
    @ColumnInfo(defaultValue = "0")
    val sortOrder: Int = 0,
    /** Names of the icon and colour. Unknown names show the default, so newer backups still restore. */
    @ColumnInfo(defaultValue = "card")
    val iconKey: String = DEFAULT_ICON_KEY,
    @ColumnInfo(defaultValue = "blue")
    val colorKey: String = DEFAULT_COLOR_KEY,
)

/**
 * What an entry is. Stored as its name (TEXT). The sign of [LedgerEntryEntity.amountMinor] must agree:
 * INCOME > 0, EXPENSE < 0. Future kinds (transfers, reversals) get their own values rather than
 * being inferred from the sign.
 */
enum class EntryKind { EXPENSE, INCOME, TRANSFER_OUT, TRANSFER_IN } // stored by name; order = UI order

/** True for kinds whose amount is positive (money coming into the account). */
val EntryKind.isInflow: Boolean get() = this == EntryKind.INCOME || this == EntryKind.TRANSFER_IN

val EntryKind.isTransfer: Boolean get() = this == EntryKind.TRANSFER_OUT || this == EntryKind.TRANSFER_IN

/** A user-visible grouping for entries. Each category belongs to exactly one [kind]. */
@Entity(
    tableName = "categories",
    indices = [Index(value = ["kind", "name"], unique = true)],
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: EntryKind,
    val createdAtEpochMs: Long,
)

@Entity(
    tableName = "ledger_entries",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.CASCADE,
        ),
        // A category in use can't be deleted out from under its entries.
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        // A reversal points at the entry it cancels.
        ForeignKey(
            entity = LedgerEntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["reversesEntryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index("accountId"),
        Index("occurredAtEpochMs"),
        Index("categoryId"),
        // Unique: an entry can be reversed at most once (enforced by the database, not just the UI).
        Index(value = ["reversesEntryId"], unique = true),
        Index("transferGroupId"),
    ],
)
data class LedgerEntryEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val kind: EntryKind,
    /** Signed: positive for INCOME, negative for EXPENSE. */
    val amountMinor: Long,
    val currencyCode: String,
    /** Null = uncategorized (all entries recorded before categories existed). */
    val categoryId: String?,
    val note: String,
    val occurredAtEpochMs: Long,
    val createdAtEpochMs: Long,
    /**
     * Set only on a reversal: the id of the entry it cancels. A reversal has the same kind and
     * category as its original and the opposite amount, so the pair nets to zero everywhere.
     */
    val reversesEntryId: String? = null,
    /**
     * Set on both sides of a transfer (one TRANSFER_OUT, one TRANSFER_IN) to the same id, so they're
     * always shown, validated and reversed together. A reversed transfer's two reversals share a new id.
     */
    val transferGroupId: String? = null,
)

/** Query result (not a table): an entry plus what the history list needs to describe it. */
data class EntryWithCategory(
    @androidx.room.Embedded val entry: LedgerEntryEntity,
    val categoryName: String?,
    /** Id of the reversal that cancels this entry, if it has been reversed. */
    val reversedByEntryId: String?,
    /** For a reversal: the note of the entry it cancels. */
    val originalNote: String?,
    /** For a transfer side: the other account's name. */
    val transferAccountName: String? = null,
) {
    val isReversal: Boolean get() = entry.reversesEntryId != null
    val isReversed: Boolean get() = reversedByEntryId != null
}

@Entity(tableName = "audit_events", indices = [Index("aggregateId"), Index("createdAtEpochMs")])
data class AuditEventEntity(
    @PrimaryKey val id: String,
    val aggregateId: String,
    val eventType: String,
    val payloadVersion: Int,
    val createdAtEpochMs: Long,
)

/** Query result (not a table): income and expense totals for a period, both as positive minor units. */
data class PeriodTotals(
    val incomeMinor: Long,
    val expenseMinor: Long,
) {
    val netMinor: Long get() = incomeMinor - expenseMinor
}

/**
 * A rate the user typed in: 1 [baseCode] = [rate] [quoteCode]. Used instead of the downloaded rate for
 * that pair (either direction). [rate] is a decimal string so it's stored exactly, never as a float.
 */
@Entity(tableName = "manual_rates", primaryKeys = ["baseCode", "quoteCode"])
data class ManualRateEntity(
    val baseCode: String,
    val quoteCode: String,
    val rate: String,
    val updatedAtEpochMs: Long,
)

/** One row of the all-transactions list: an entry plus the names the list shows and searches. */
data class TransactionRow(
    @androidx.room.Embedded val entry: LedgerEntryEntity,
    val accountName: String,
    val categoryName: String?,
    val reversedByEntryId: String?,
    val originalNote: String?,
    val transferAccountName: String? = null,
) {
    fun asEntryWithCategory() = EntryWithCategory(entry, categoryName, reversedByEntryId, originalNote, transferAccountName)
}

/** Query result (not a table): when, in what currency, what kind and how much. */
data class MoneyMove(
    val occurredAtEpochMs: Long,
    val currencyCode: String,
    val kind: EntryKind,
    val amountMinor: Long,
)

/** Income/expense totals for one currency within a filtered set of entries (reversals net out by kind). */
data class CurrencyTotals(
    val currencyCode: String,
    val incomeMinor: Long,
    val expenseMinor: Long,
    val entryCount: Int,
)
