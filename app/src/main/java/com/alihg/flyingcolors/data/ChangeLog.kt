package com.alihg.flyingcolors.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import org.json.JSONArray

/** Kinds of change that can be undone. Stored as text in [ChangeLogEntity.action]. */
const val CHANGE_DELETED = "DELETED"
const val CHANGE_EDITED = "EDITED"

/**
 * One delete or edit, kept so it can be undone. [beforeJson] holds exactly the entry rows as they were,
 * [afterJson] as they became ("[]" for a delete). The ledger tables only ever hold what's current, so
 * totals and balance checks never have to filter anything out. [id] increases, giving the order of changes.
 */
@Entity(tableName = "change_log")
data class ChangeLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val action: String,
    val beforeJson: String,
    val afterJson: String,
    val createdAtEpochMs: Long,
    val undoneAtEpochMs: Long? = null,
) {
    val before: List<LedgerEntryEntity> get() = entriesFromJson(beforeJson)
    val after: List<LedgerEntryEntity> get() = entriesFromJson(afterJson)

    /** Every entry this change touched. */
    val entryIds: Set<String> get() = (before + after).map { it.id }.toSet()
}

fun entriesToJson(entries: List<LedgerEntryEntity>): String =
    JSONArray(entries.map { LedgerSnapshotJson.entryToJson(it) }).toString()

fun entriesFromJson(json: String): List<LedgerEntryEntity> {
    val array = JSONArray(json)
    return (0 until array.length()).map { LedgerSnapshotJson.entryFromJson(array.getJSONObject(it)) }
}

/**
 * New values for an edited entry. The entry's account and type stay as they are. For a transfer,
 * [amountMinor] is what was sent, and [toAccountId] and [receivedMinor] are required. Amounts are positive.
 */
data class EntryEdit(
    val amountMinor: Long,
    val categoryId: String?,
    val note: String,
    val occurredAtEpochMs: Long,
    val toAccountId: String? = null,
    val receivedMinor: Long? = null,
)
