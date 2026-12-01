package com.alihg.flyingcolors.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Everything in the ledger, as plain data. What goes inside an encrypted backup file. */
data class LedgerSnapshot(
    val schemaVersion: Int,
    val createdAtEpochMs: Long,
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val entries: List<LedgerEntryEntity>,
    val auditEvents: List<AuditEventEntity>,
    /** Added in schema v5; older backups have none. */
    val manualRates: List<ManualRateEntity> = emptyList(),
    /** The undo history, added in schema v7; older backups have none. */
    val changeLog: List<ChangeLogEntity> = emptyList(),
    /** Account-list dividers, added in schema v8; older backups have none. */
    val dividers: List<DividerEntity> = emptyList(),
)

class InvalidBackupException(message: String) : Exception(message)

/** Oldest backup schema that can still be restored into the current database. */
const val OLDEST_RESTORABLE_SCHEMA = 3

/**
 * Checks a snapshot before anything is replaced: references resolve, kinds and signs agree,
 * currencies match, reversals are well-formed, and every account's balance equals its entries.
 * A backup that fails any of these is refused, so a damaged or hand-edited file can't corrupt the ledger.
 */
fun LedgerSnapshot.validate() {
    fun fail(message: String): Nothing = throw InvalidBackupException("This backup can't be restored: $message")

    if (schemaVersion > LEDGER_SCHEMA_VERSION) {
        throw InvalidBackupException("This backup was made by a newer version of Flying Colors. Update the app first.")
    }
    // v3 backups are still accepted: v4 only added an account display option (defaults to off).
    if (schemaVersion < OLDEST_RESTORABLE_SCHEMA) fail("it uses an older data format ($schemaVersion) that isn't supported.")

    val accountsById = accounts.associateBy { it.id }
    if (accountsById.size != accounts.size) fail("duplicate accounts.")
    val categoriesById = categories.associateBy { it.id }
    if (categoriesById.size != categories.size) fail("duplicate categories.")
    if (categories.map { it.kind to it.name }.toSet().size != categories.size) fail("duplicate category names.")
    val entriesById = entries.associateBy { it.id }
    if (entriesById.size != entries.size) fail("duplicate entries.")

    val reversed = mutableSetOf<String>()
    for (entry in entries) {
        val account = accountsById[entry.accountId] ?: fail("an entry belongs to a missing account.")
        if (entry.currencyCode != account.currencyCode) fail("an entry's currency doesn't match its account.")
        entry.categoryId?.let { id ->
            val category = categoriesById[id] ?: fail("an entry uses a missing category.")
            if (category.kind != entry.kind) fail("an entry's category is the wrong type.")
        }
        if (entry.amountMinor == 0L) fail("an entry has a zero amount.")
        val reversesId = entry.reversesEntryId
        if (reversesId == null) {
            val signOk = entry.kind.isInflow == (entry.amountMinor > 0)
            if (!signOk) fail("an entry's amount doesn't match its type.")
        } else {
            val original = entriesById[reversesId] ?: fail("a reversal points to a missing entry.")
            if (original.reversesEntryId != null) fail("a reversal reverses another reversal.")
            if (original.amountMinor != -entry.amountMinor || original.accountId != entry.accountId ||
                original.kind != entry.kind
            ) {
                fail("a reversal doesn't match its original entry.")
            }
            if (!reversed.add(reversesId)) fail("an entry is reversed twice.")
        }
    }

    // Transfers: each id links exactly two entries, one out and one in, in different accounts, uncategorized.
    for ((_, sides) in entries.filter { it.transferGroupId != null }.groupBy { it.transferGroupId }) {
        if (sides.size != 2) fail("a transfer is missing one of its sides.")
        if (sides.map { it.kind }.toSet() != setOf(EntryKind.TRANSFER_OUT, EntryKind.TRANSFER_IN)) fail("a transfer's sides don't match.")
        if (sides[0].accountId == sides[1].accountId) fail("a transfer moves money within one account.")
        if (sides.any { it.categoryId != null }) fail("a transfer has a category.")
    }
    if (entries.any { it.kind.isTransfer && it.transferGroupId == null }) fail("a transfer entry isn't linked to its other side.")

    val ratePairs = mutableSetOf<Set<String>>()
    for (rate in manualRates) {
        if (!isValidCurrencyCode(rate.baseCode) || !isValidCurrencyCode(rate.quoteCode) || rate.baseCode == rate.quoteCode) {
            fail("a manual exchange rate has invalid currencies.")
        }
        runCatching { parseManualRate(rate.rate) }.getOrElse { fail("a manual exchange rate isn't a valid number.") }
        if (!ratePairs.add(setOf(rate.baseCode, rate.quoteCode))) fail("a currency pair has two manual rates.")
    }

    if (dividers.map { it.id }.toSet().size != dividers.size) fail("duplicate dividers.")
    for (divider in dividers) {
        if (divider.id in accountsById) fail("a divider and an account share an id.")
        if (!isValidCurrencyCode(divider.sumCurrency)) fail("a divider's total has an unknown currency.")
    }

    if (changeLog.map { it.id }.toSet().size != changeLog.size) fail("duplicate history records.")
    for (change in changeLog) {
        if (change.action != CHANGE_DELETED && change.action != CHANGE_EDITED) fail("an unknown kind of history record.")
        val readable = runCatching { change.before.isNotEmpty() && change.after.size >= 0 }.getOrDefault(false)
        if (!readable) fail("a history record can't be read.")
    }

    val sums = entries.groupBy { it.accountId }.mapValues { (_, list) -> list.sumOf { it.amountMinor } }
    for (account in accounts) {
        if (account.balanceMinor != (sums[account.id] ?: 0L)) fail("the balance of \"${account.name}\" doesn't match its entries.")
    }
}

/** Gzipped JSON encoding of a [LedgerSnapshot]. Field names mirror the database columns. */
object LedgerSnapshotJson {
    private const val FORMAT = "flying-colors-ledger"

    fun encode(snapshot: LedgerSnapshot): ByteArray {
        val root = JSONObject()
            .put("format", FORMAT)
            .put("schemaVersion", snapshot.schemaVersion)
            .put("createdAtEpochMs", snapshot.createdAtEpochMs)
            .put("accounts", JSONArray(snapshot.accounts.map { a ->
                JSONObject().put("id", a.id).put("name", a.name).put("currencyCode", a.currencyCode)
                    .put("balanceMinor", a.balanceMinor).put("createdAtEpochMs", a.createdAtEpochMs)
                    .put("updatedAtEpochMs", a.updatedAtEpochMs)
                    .put("showInDefaultCurrency", a.showInDefaultCurrency)
                    .put("sortOrder", a.sortOrder).put("iconKey", a.iconKey).put("colorKey", a.colorKey)
            }))
            .put("dividers", JSONArray(snapshot.dividers.map { d ->
                JSONObject().put("id", d.id).put("name", d.name).put("showSum", d.showSum)
                    .put("sumCurrency", d.sumCurrency).put("sortOrder", d.sortOrder)
                    .put("createdAtEpochMs", d.createdAtEpochMs).put("updatedAtEpochMs", d.updatedAtEpochMs)
            }))
            .put("categories", JSONArray(snapshot.categories.map { c ->
                JSONObject().put("id", c.id).put("name", c.name).put("kind", c.kind.name)
                    .put("createdAtEpochMs", c.createdAtEpochMs)
            }))
            .put("entries", JSONArray(snapshot.entries.map(::entryToJson)))
            .put("changeLog", JSONArray(snapshot.changeLog.map { c ->
                JSONObject().put("id", c.id).put("action", c.action).put("beforeJson", c.beforeJson)
                    .put("afterJson", c.afterJson).put("createdAtEpochMs", c.createdAtEpochMs)
                    .put("undoneAtEpochMs", c.undoneAtEpochMs ?: JSONObject.NULL)
            }))
            .put("auditEvents", JSONArray(snapshot.auditEvents.map { a ->
                JSONObject().put("id", a.id).put("aggregateId", a.aggregateId).put("eventType", a.eventType)
                    .put("payloadVersion", a.payloadVersion).put("createdAtEpochMs", a.createdAtEpochMs)
            }))
            .put("manualRates", JSONArray(snapshot.manualRates.map { r ->
                JSONObject().put("baseCode", r.baseCode).put("quoteCode", r.quoteCode).put("rate", r.rate)
                    .put("updatedAtEpochMs", r.updatedAtEpochMs)
            }))
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(root.toString().toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): LedgerSnapshot = try {
        val text = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }.toString(Charsets.UTF_8)
        val root = JSONObject(text)
        if (root.getString("format") != FORMAT) throw InvalidBackupException("This file isn't a Flying Colors backup.")
        // Before v8 accounts had no position: they were listed by name, so keep that order.
        val nameOrder: Map<String, Int> = root.getJSONArray("accounts").objects()
            .sortedWith(compareBy({ it.getString("name") }, { it.getString("id") }))
            .mapIndexed { index, o -> o.getString("id") to index }.toMap()
        LedgerSnapshot(
            schemaVersion = root.getInt("schemaVersion"),
            createdAtEpochMs = root.getLong("createdAtEpochMs"),
            accounts = root.getJSONArray("accounts").objects().map { o ->
                AccountEntity(
                    id = o.getString("id"), name = o.getString("name"), currencyCode = o.getString("currencyCode"),
                    balanceMinor = o.getLong("balanceMinor"), createdAtEpochMs = o.getLong("createdAtEpochMs"),
                    updatedAtEpochMs = o.getLong("updatedAtEpochMs"),
                    showInDefaultCurrency = o.optBoolean("showInDefaultCurrency", false), // absent in v3 backups
                    sortOrder = if (o.has("sortOrder")) o.getInt("sortOrder") else nameOrder.getValue(o.getString("id")),
                    iconKey = o.optString("iconKey", DEFAULT_ICON_KEY),
                    colorKey = o.optString("colorKey", DEFAULT_COLOR_KEY),
                )
            },
            categories = root.getJSONArray("categories").objects().map { o ->
                CategoryEntity(
                    id = o.getString("id"), name = o.getString("name"), kind = EntryKind.valueOf(o.getString("kind")),
                    createdAtEpochMs = o.getLong("createdAtEpochMs"),
                )
            },
            entries = root.getJSONArray("entries").objects().map(::entryFromJson),
            dividers = root.optJSONArray("dividers")?.objects()?.map { o ->
                DividerEntity(
                    id = o.getString("id"), name = o.getString("name"), showSum = o.getBoolean("showSum"),
                    sumCurrency = o.getString("sumCurrency"), sortOrder = o.getInt("sortOrder"),
                    createdAtEpochMs = o.getLong("createdAtEpochMs"), updatedAtEpochMs = o.getLong("updatedAtEpochMs"),
                )
            } ?: emptyList(),
            // Absent before schema v7.
            changeLog = root.optJSONArray("changeLog")?.objects()?.map { o ->
                ChangeLogEntity(
                    id = o.getLong("id"), action = o.getString("action"), beforeJson = o.getString("beforeJson"),
                    afterJson = o.getString("afterJson"), createdAtEpochMs = o.getLong("createdAtEpochMs"),
                    undoneAtEpochMs = if (o.isNull("undoneAtEpochMs")) null else o.getLong("undoneAtEpochMs"),
                )
            } ?: emptyList(),
            auditEvents = root.getJSONArray("auditEvents").objects().map { o ->
                AuditEventEntity(
                    id = o.getString("id"), aggregateId = o.getString("aggregateId"), eventType = o.getString("eventType"),
                    payloadVersion = o.getInt("payloadVersion"), createdAtEpochMs = o.getLong("createdAtEpochMs"),
                )
            },
            // Absent before schema v5.
            manualRates = root.optJSONArray("manualRates")?.objects()?.map { o ->
                ManualRateEntity(
                    baseCode = o.getString("baseCode"), quoteCode = o.getString("quoteCode"),
                    rate = o.getString("rate"), updatedAtEpochMs = o.getLong("updatedAtEpochMs"),
                )
            } ?: emptyList(),
        )
    } catch (e: InvalidBackupException) {
        throw e
    } catch (e: Exception) {
        throw InvalidBackupException("This backup file is damaged and can't be read.")
    }

    fun entryToJson(e: LedgerEntryEntity): JSONObject =
        JSONObject().put("id", e.id).put("accountId", e.accountId).put("kind", e.kind.name)
            .put("amountMinor", e.amountMinor).put("currencyCode", e.currencyCode)
            .put("categoryId", e.categoryId ?: JSONObject.NULL).put("note", e.note)
            .put("occurredAtEpochMs", e.occurredAtEpochMs).put("createdAtEpochMs", e.createdAtEpochMs)
            .put("reversesEntryId", e.reversesEntryId ?: JSONObject.NULL)
            .put("transferGroupId", e.transferGroupId ?: JSONObject.NULL)

    fun entryFromJson(o: JSONObject): LedgerEntryEntity = LedgerEntryEntity(
        id = o.getString("id"), accountId = o.getString("accountId"),
        kind = EntryKind.valueOf(o.getString("kind")), amountMinor = o.getLong("amountMinor"),
        currencyCode = o.getString("currencyCode"), categoryId = o.nullableString("categoryId"),
        note = o.getString("note"), occurredAtEpochMs = o.getLong("occurredAtEpochMs"),
        createdAtEpochMs = o.getLong("createdAtEpochMs"), reversesEntryId = o.nullableString("reversesEntryId"),
        transferGroupId = if (o.has("transferGroupId")) o.nullableString("transferGroupId") else null, // v6+
    )

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun JSONObject.nullableString(key: String): String? = if (isNull(key)) null else getString(key)
}
