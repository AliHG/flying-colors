package com.alihg.flyingcolors.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val currencyCode: String,
    val balanceMinor: Long = 0,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

/**
 * What an entry is. Stored as its name (TEXT). The sign of [LedgerEntryEntity.amountMinor] must agree:
 * INCOME > 0, EXPENSE < 0. Future kinds (transfers, reversals) get their own values rather than
 * being inferred from the sign.
 */
enum class EntryKind { EXPENSE, INCOME } // declaration order = UI order; stored by name, so reordering is safe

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
    ],
    indices = [Index("accountId"), Index("occurredAtEpochMs"), Index("categoryId")],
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
)

/** Query result (not a table): an entry plus its category name for display. */
data class EntryWithCategory(
    @androidx.room.Embedded val entry: LedgerEntryEntity,
    val categoryName: String?,
)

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
