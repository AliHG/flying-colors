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

@Entity(
    tableName = "ledger_entries",
    foreignKeys = [ForeignKey(
        entity = AccountEntity::class,
        parentColumns = ["id"],
        childColumns = ["accountId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("accountId"), Index("occurredAtEpochMs")],
)
data class LedgerEntryEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val amountMinor: Long,
    val currencyCode: String,
    val note: String,
    val occurredAtEpochMs: Long,
    val createdAtEpochMs: Long,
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
