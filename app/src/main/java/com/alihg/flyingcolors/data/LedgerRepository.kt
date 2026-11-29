package com.alihg.flyingcolors.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class LedgerRepository(private val database: LedgerDatabase) {
    private val dao = database.ledgerDao()

    fun observeAccount(accountId: String): Flow<AccountEntity?> = dao.observeAccount(accountId)

    fun observeEntries(accountId: String, limit: Int = HISTORY_LIMIT): Flow<List<LedgerEntryEntity>> =
        dao.observeEntries(accountId, limit)

    /** Income/expense totals for the calendar month containing [nowEpochMs], in [zone]. */
    fun observeMonthTotals(
        accountId: String,
        nowEpochMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Flow<PeriodTotals> {
        val monthStart = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate().withDayOfMonth(1)
        val from = monthStart.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = monthStart.plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return dao.observePeriodTotals(accountId, from, to)
    }

    /**
     * Ledger invariant: an account's stored balance must equal the sum of its entries.
     * (Accounts start at zero; any future opening balance must be posted as an entry.)
     * Read in one transaction so a concurrent write can't produce a false mismatch.
     */
    suspend fun checkBalance(accountId: String): BalanceCheck = database.withTransaction {
        val stored = checkNotNull(dao.accountBalance(accountId)) { "Account does not exist." }
        BalanceCheck(storedMinor = stored, entriesMinor = dao.entrySum(accountId))
    }

    /** Creates the starter account only when the database really has no accounts. */
    suspend fun ensureDefaultAccount(nowEpochMs: Long) {
        database.withTransaction {
            if (dao.accountCount() == 0) {
                createAccount("Cash", "USD", nowEpochMs)
            }
        }
    }

    suspend fun createAccount(name: String, currencyCode: String, nowEpochMs: Long) {
        val cleanName = name.trim()
        val cleanCurrency = currencyCode.trim().uppercase()
        require(cleanName.isNotEmpty()) { "Account name is required." }
        require(cleanName.length <= MAX_ACCOUNT_NAME_LENGTH) { "Account name is too long." }
        require(isValidCurrencyCode(cleanCurrency)) { "Unknown currency code: $cleanCurrency" }
        database.withTransaction {
            val account = AccountEntity(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                currencyCode = cleanCurrency,
                createdAtEpochMs = nowEpochMs,
                updatedAtEpochMs = nowEpochMs,
            )
            dao.insertAccount(account)
            dao.insertAuditEvent(
                AuditEventEntity(
                    id = UUID.randomUUID().toString(),
                    aggregateId = account.id,
                    eventType = "account_created",
                    payloadVersion = 1,
                    createdAtEpochMs = nowEpochMs,
                ),
            )
        }
    }

    /** Ledger entry, balance mutation, and audit event succeed or fail together. */
    suspend fun recordEntry(
        accountId: String,
        amountMinor: Long,
        currencyCode: String,
        note: String,
        nowEpochMs: Long,
    ) {
        require(amountMinor != 0L) { "An entry must change the balance." }
        require(note.trim().length <= MAX_NOTE_LENGTH) { "Note is too long." }
        database.withTransaction {
            val accountCurrency = checkNotNull(dao.accountCurrency(accountId)) { "Account does not exist." }
            require(currencyCode.trim().uppercase() == accountCurrency) {
                "Entry currency $currencyCode doesn't match account currency $accountCurrency."
            }
            check(dao.applyBalanceDelta(accountId, amountMinor, nowEpochMs) == 1) {
                "Account does not exist."
            }
            val entry = LedgerEntryEntity(
                id = UUID.randomUUID().toString(),
                accountId = accountId,
                amountMinor = amountMinor,
                currencyCode = currencyCode.uppercase(),
                note = note.trim(),
                occurredAtEpochMs = nowEpochMs,
                createdAtEpochMs = nowEpochMs,
            )
            dao.insertEntry(entry)
            dao.insertAuditEvent(
                AuditEventEntity(
                    id = UUID.randomUUID().toString(),
                    aggregateId = entry.id,
                    eventType = "ledger_entry_recorded",
                    payloadVersion = 1,
                    createdAtEpochMs = nowEpochMs,
                ),
            )
        }
    }
}

const val MAX_ACCOUNT_NAME_LENGTH = 40
const val MAX_NOTE_LENGTH = 250

/**
 * Real ISO 4217 codes known to the platform, minus the testing/"no currency" codes.
 * Android's Currency.getInstance() accepts ANY 3-letter string, so we check this list instead.
 */
private val knownCurrencyCodes: Set<String> by lazy {
    java.util.Currency.getAvailableCurrencies()
        .map { it.currencyCode }
        .toSet() - setOf("XXX", "XTS", "XYZ")
}

/** True when [code] is a real ISO 4217 currency code, e.g. USD, EUR, EGP. */
fun isValidCurrencyCode(code: String): Boolean = code in knownCurrencyCodes

const val HISTORY_LIMIT = 200

data class BalanceCheck(val storedMinor: Long, val entriesMinor: Long) {
    val isConsistent: Boolean get() = storedMinor == entriesMinor
}
