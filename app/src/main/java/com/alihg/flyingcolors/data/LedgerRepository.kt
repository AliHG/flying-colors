package com.alihg.flyingcolors.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class LedgerRepository(private val database: LedgerDatabase) {
    private val dao = database.ledgerDao()

    fun observeAccounts(): Flow<List<AccountEntity>> = dao.observeAccounts()

    fun observeAccount(accountId: String): Flow<AccountEntity?> = dao.observeAccount(accountId)

    fun observeEntries(accountId: String, limit: Int = HISTORY_LIMIT): Flow<List<EntryWithCategory>> =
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

    fun observeManualRates(): Flow<List<ManualRateEntity>> = dao.observeManualRates()

    /**
     * A prefilled form for "Copy": same account, type, amount, category and note (for a transfer: both
     * accounts and both amounts, always starting from the sending side). The date is left for the user.
     */
    suspend fun draftFromEntry(entryId: String): EntryDraft = database.withTransaction {
        val entry = checkNotNull(dao.entry(entryId)) { "Entry does not exist." }
        require(entry.reversesEntryId == null) { "Reversals can't be copied." }
        val group = entry.transferGroupId
        if (group == null) {
            EntryDraft(entry.accountId, entry.kind, kotlin.math.abs(entry.amountMinor), entry.categoryId, entry.note)
        } else {
            val partner = checkNotNull(dao.transferPartner(group, entry.id)) { "The other side of this transfer is missing." }
            val out = if (entry.kind == EntryKind.TRANSFER_OUT) entry else partner
            val into = if (out === entry) partner else entry
            EntryDraft(out.accountId, EntryKind.TRANSFER_OUT, -out.amountMinor, null, out.note, into.accountId, into.amountMinor)
        }
    }

    /** Entries across all accounts matching [filter], newest first (capped at [limit]). */
    fun observeTransactions(filter: TransactionFilter, limit: Int = TRANSACTIONS_LIMIT): Flow<List<TransactionRow>> =
        dao.observeTransactions(
            filter.fromEpochMs, filter.toEpochMs, filter.accountId, filter.category.mode, filter.category.id,
            filter.kind, searchPattern(filter.search), limit,
        )

    /** Totals per currency for everything matching [filter] (not limited to the rows shown). */
    fun observeTransactionTotals(filter: TransactionFilter): Flow<List<CurrencyTotals>> =
        dao.observeTransactionTotals(
            filter.fromEpochMs, filter.toEpochMs, filter.accountId, filter.category.mode, filter.category.id,
            filter.kind, searchPattern(filter.search),
        )

    /**
     * Saves "1 [base] = [rate] [quote]", replacing any earlier rate for this pair in either direction.
     * Display-only: used instead of downloaded rates, never to change ledger amounts.
     */
    suspend fun setManualRate(base: String, quote: String, rate: String, nowEpochMs: Long) {
        val b = base.trim().uppercase()
        val q = quote.trim().uppercase()
        val value = parseManualRate(rate)
        require(isValidCurrencyCode(b) && isValidCurrencyCode(q)) { "Unknown currency code." }
        require(b != q) { "Pick two different currencies." }
        database.withTransaction {
            dao.deleteManualRatePair(b, q)
            dao.putManualRate(ManualRateEntity(b, q, value.toPlainString(), nowEpochMs))
            dao.insertAuditEvent(AuditEventEntity(UUID.randomUUID().toString(), "$b/$q", "manual_rate_set", 1, nowEpochMs))
        }
    }

    suspend fun removeManualRate(base: String, quote: String, nowEpochMs: Long) {
        database.withTransaction {
            if (dao.deleteManualRatePair(base, quote) > 0) {
                dao.insertAuditEvent(
                    AuditEventEntity(UUID.randomUUID().toString(), "$base/$quote", "manual_rate_removed", 1, nowEpochMs),
                )
            }
        }
    }

    /**
     * Renames an account and/or changes its currency. The currency can only change while the account
     * has no entries, so existing history is never reinterpreted in another currency.
     */
    suspend fun updateAccount(accountId: String, name: String, currencyCode: String, nowEpochMs: Long) {
        val cleanName = name.trim()
        val cleanCurrency = currencyCode.trim().uppercase()
        require(cleanName.isNotEmpty()) { "Account name is required." }
        require(cleanName.length <= MAX_ACCOUNT_NAME_LENGTH) { "Account name is too long." }
        require(isValidCurrencyCode(cleanCurrency)) { "Unknown currency code: $cleanCurrency" }
        database.withTransaction {
            val current = checkNotNull(dao.accounts().firstOrNull { it.id == accountId }) { "Account does not exist." }
            require(dao.countAccountsNamed(cleanName, excludeId = accountId) == 0) { "You already have an account with this name." }
            if (cleanCurrency != current.currencyCode) {
                require(dao.entryCount(accountId) == 0) {
                    "This account already has entries, so its currency can't change. Create a new account instead."
                }
            }
            if (cleanName == current.name && cleanCurrency == current.currencyCode) return@withTransaction
            dao.updateAccountDetails(accountId, cleanName, cleanCurrency, nowEpochMs)
            dao.insertAuditEvent(AuditEventEntity(UUID.randomUUID().toString(), accountId, "account_updated", 1, nowEpochMs))
        }
    }

    /** Why an account can't be deleted right now, or null if it can. */
    suspend fun deleteBlocker(accountId: String): String? = database.withTransaction {
        when {
            dao.entryCount(accountId) > 0 -> "Accounts with entries can't be deleted, so their history is kept."
            dao.accountCount() <= 1 -> "You need at least one account."
            else -> null
        }
    }

    /** Deletes an account that has never had an entry (and isn't the last one). */
    suspend fun deleteAccount(accountId: String, nowEpochMs: Long) {
        database.withTransaction {
            deleteBlocker(accountId)?.let { throw IllegalArgumentException(it) }
            check(dao.deleteAccount(accountId) == 1) { "Account does not exist." }
            dao.insertAuditEvent(AuditEventEntity(UUID.randomUUID().toString(), accountId, "account_deleted", 1, nowEpochMs))
        }
    }

    /** Turns "also show this account in the default currency" on or off. Display-only. */
    suspend fun setShowInDefaultCurrency(accountId: String, show: Boolean, nowEpochMs: Long) {
        database.withTransaction {
            check(dao.setShowInDefaultCurrency(accountId, show, nowEpochMs) == 1) { "Account does not exist." }
            dao.insertAuditEvent(
                AuditEventEntity(UUID.randomUUID().toString(), accountId, "account_display_changed", 1, nowEpochMs),
            )
        }
    }

    suspend fun createAccount(
        name: String,
        currencyCode: String,
        nowEpochMs: Long,
        showInDefaultCurrency: Boolean = false,
    ) {
        val cleanName = name.trim()
        val cleanCurrency = currencyCode.trim().uppercase()
        require(cleanName.isNotEmpty()) { "Account name is required." }
        require(cleanName.length <= MAX_ACCOUNT_NAME_LENGTH) { "Account name is too long." }
        require(isValidCurrencyCode(cleanCurrency)) { "Unknown currency code: $cleanCurrency" }
        database.withTransaction {
            require(dao.countAccountsNamed(cleanName, excludeId = "") == 0) { "You already have an account with this name." }
            val account = AccountEntity(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                currencyCode = cleanCurrency,
                createdAtEpochMs = nowEpochMs,
                updatedAtEpochMs = nowEpochMs,
                showInDefaultCurrency = showInDefaultCurrency,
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

    fun observeCategories(kind: EntryKind): Flow<List<CategoryEntity>> = dao.observeCategories(kind)

    /** A consistent copy of the whole ledger (read in one transaction), for backups. */
    suspend fun exportSnapshot(nowEpochMs: Long): LedgerSnapshot = database.withTransaction {
        LedgerSnapshot(
            schemaVersion = LEDGER_SCHEMA_VERSION,
            createdAtEpochMs = nowEpochMs,
            accounts = dao.accounts(),
            categories = dao.allCategories(),
            entries = dao.allEntries(),
            auditEvents = dao.allAuditEvents(),
            manualRates = dao.allManualRates(),
        )
    }

    /**
     * Replaces the entire ledger with [snapshot], all or nothing. The snapshot is validated first;
     * if anything fails, the transaction rolls back and the current ledger is untouched.
     */
    suspend fun replaceWith(snapshot: LedgerSnapshot, nowEpochMs: Long) {
        snapshot.validate()
        database.withTransaction {
            dao.deleteAllAuditEvents()
            dao.deleteAllManualRates()
            dao.deleteAllReversals()
            dao.deleteAllEntries()
            dao.deleteAllCategories()
            dao.deleteAllAccounts()

            dao.insertAccounts(snapshot.accounts)
            dao.insertCategories(snapshot.categories)
            // Originals before reversals, which reference them.
            val (reversals, originals) = snapshot.entries.partition { it.reversesEntryId != null }
            dao.insertEntries(originals)
            dao.insertEntries(reversals)
            dao.insertAuditEvents(snapshot.auditEvents)
            dao.insertManualRates(snapshot.manualRates)
            dao.insertAuditEvent(
                AuditEventEntity(UUID.randomUUID().toString(), "ledger", "ledger_restored", 1, nowEpochMs),
            )
        }
    }

    /** Seeds a starter set of categories only when there are none at all (fresh install or just migrated). */
    suspend fun ensureDefaultCategories(nowEpochMs: Long) {
        database.withTransaction {
            if (dao.categoryCount() == 0) {
                DEFAULT_CATEGORIES.forEach { (kind, name) -> insertCategory(name, kind, nowEpochMs) }
            }
        }
    }

    suspend fun createCategory(name: String, kind: EntryKind, nowEpochMs: Long): CategoryEntity =
        database.withTransaction { insertCategory(name, kind, nowEpochMs) }

    private suspend fun insertCategory(name: String, kind: EntryKind, nowEpochMs: Long): CategoryEntity {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Category name is required." }
        require(cleanName.length <= MAX_CATEGORY_NAME_LENGTH) { "Category name is too long." }
        val category = CategoryEntity(UUID.randomUUID().toString(), cleanName, kind, nowEpochMs)
        dao.insertCategory(category)
        dao.insertAuditEvent(
            AuditEventEntity(UUID.randomUUID().toString(), category.id, "category_created", 1, nowEpochMs),
        )
        return category
    }

    /**
     * Cancels a posted entry without editing or deleting it: posts a new entry with the same kind,
     * category, account and date, the opposite amount, and a link back to the original.
     * For a transfer, both sides are reversed together (the reversals share a new transfer id),
     * so money never ends up "half moved". Everything succeeds or fails together.
     * Dated like the original so the pair nets to zero in that period's totals.
     * Returns the reversal of [entryId].
     */
    suspend fun reverseEntry(entryId: String, nowEpochMs: Long): LedgerEntryEntity = database.withTransaction {
        val original = checkNotNull(dao.entry(entryId)) { "Entry does not exist." }
        require(original.reversesEntryId == null) { "A reversal can't be reversed. Record a new entry instead." }
        require(!dao.isReversed(entryId)) { "This entry has already been reversed." }

        val sides = if (original.transferGroupId == null) {
            listOf(original)
        } else {
            val partner = checkNotNull(dao.transferPartner(original.transferGroupId, original.id)) {
                "The other side of this transfer is missing."
            }
            require(!dao.isReversed(partner.id)) { "This transfer has already been reversed." }
            listOf(original, partner)
        }
        val reversalGroup = original.transferGroupId?.let { UUID.randomUUID().toString() }
        val reversals = sides.map { side ->
            check(dao.applyBalanceDelta(side.accountId, -side.amountMinor, nowEpochMs) == 1) { "Account does not exist." }
            val reversal = side.copy(
                id = UUID.randomUUID().toString(),
                amountMinor = -side.amountMinor,
                note = "",
                createdAtEpochMs = nowEpochMs,
                reversesEntryId = side.id,
                transferGroupId = reversalGroup,
            )
            // The unique index on reversesEntryId also stops a second reversal if two ever race.
            dao.insertEntry(reversal)
            dao.insertAuditEvent(
                AuditEventEntity(UUID.randomUUID().toString(), reversal.id, "ledger_entry_reversed", 1, nowEpochMs),
            )
            reversal
        }
        reversals.first()
    }

    /**
     * Ledger entry, balance mutation, and audit event succeed or fail together.
     * [amountMinor] is the positive size of the entry; its sign comes from [kind].
     * [occurredAtEpochMs] is the date the user chose (any date); [nowEpochMs] is when it was recorded.
     * Transfers use [recordTransfer] instead.
     */
    suspend fun recordEntry(
        accountId: String,
        kind: EntryKind,
        amountMinor: Long,
        currencyCode: String,
        categoryId: String?,
        note: String,
        nowEpochMs: Long,
        occurredAtEpochMs: Long = nowEpochMs,
    ) {
        require(amountMinor > 0L) { "Amount must be above zero." }
        require(note.trim().length <= MAX_NOTE_LENGTH) { "Note is too long." }
        require(!kind.isTransfer) { "Use a transfer to move money between accounts." }
        val signedAmount = if (kind.isInflow) amountMinor else -amountMinor
        database.withTransaction {
            val accountCurrency = checkNotNull(dao.accountCurrency(accountId)) { "Account does not exist." }
            require(currencyCode.trim().uppercase() == accountCurrency) {
                "Entry currency $currencyCode doesn't match account currency $accountCurrency."
            }
            if (categoryId != null) {
                val categoryKind = checkNotNull(dao.categoryKind(categoryId)) { "Category does not exist." }
                require(categoryKind == kind) { "A ${categoryKind.name.lowercase()} category can't be used for ${kind.name.lowercase()}." }
            }
            check(dao.applyBalanceDelta(accountId, signedAmount, nowEpochMs) == 1) {
                "Account does not exist."
            }
            val entry = LedgerEntryEntity(
                id = UUID.randomUUID().toString(),
                accountId = accountId,
                kind = kind,
                amountMinor = signedAmount,
                currencyCode = currencyCode.uppercase(),
                categoryId = categoryId,
                note = note.trim(),
                occurredAtEpochMs = occurredAtEpochMs,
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

    /**
     * Moves money between two accounts as one operation: a TRANSFER_OUT of [sentMinor] from
     * [fromAccountId] and a TRANSFER_IN of [receivedMinor] to [toAccountId], both balance changes and
     * the audit event, all in one transaction. Same currency: sent and received must be equal.
     * Different currencies: both amounts are stored exactly as entered (what actually left and arrived).
     * Transfers have no category and never count as income or expenses. Returns the transfer id.
     */
    suspend fun recordTransfer(
        fromAccountId: String,
        toAccountId: String,
        sentMinor: Long,
        receivedMinor: Long,
        note: String,
        nowEpochMs: Long,
        occurredAtEpochMs: Long = nowEpochMs,
    ): String {
        require(fromAccountId != toAccountId) { "Pick two different accounts." }
        require(sentMinor > 0L && receivedMinor > 0L) { "Amounts must be above zero." }
        require(note.trim().length <= MAX_NOTE_LENGTH) { "Note is too long." }
        return database.withTransaction {
            val fromCurrency = checkNotNull(dao.accountCurrency(fromAccountId)) { "Account does not exist." }
            val toCurrency = checkNotNull(dao.accountCurrency(toAccountId)) { "Account does not exist." }
            if (fromCurrency == toCurrency) {
                require(sentMinor == receivedMinor) { "Both accounts use $fromCurrency, so the amounts must match." }
            }
            val group = UUID.randomUUID().toString()
            val out = LedgerEntryEntity(
                id = UUID.randomUUID().toString(), accountId = fromAccountId, kind = EntryKind.TRANSFER_OUT,
                amountMinor = -sentMinor, currencyCode = fromCurrency, categoryId = null, note = note.trim(),
                occurredAtEpochMs = occurredAtEpochMs, createdAtEpochMs = nowEpochMs, transferGroupId = group,
            )
            val into = out.copy(
                id = UUID.randomUUID().toString(), accountId = toAccountId, kind = EntryKind.TRANSFER_IN,
                amountMinor = receivedMinor, currencyCode = toCurrency,
            )
            check(dao.applyBalanceDelta(fromAccountId, -sentMinor, nowEpochMs) == 1) { "Account does not exist." }
            check(dao.applyBalanceDelta(toAccountId, receivedMinor, nowEpochMs) == 1) { "Account does not exist." }
            dao.insertEntry(out)
            dao.insertEntry(into)
            dao.insertAuditEvent(AuditEventEntity(UUID.randomUUID().toString(), group, "transfer_recorded", 1, nowEpochMs))
            group
        }
    }
}

const val MAX_ACCOUNT_NAME_LENGTH = 40
const val MAX_NOTE_LENGTH = 250
const val MAX_CATEGORY_NAME_LENGTH = 30

/** Starter categories; users can add their own. Names are plain and generic on purpose. */
val DEFAULT_CATEGORIES: List<Pair<EntryKind, String>> = listOf(
    EntryKind.EXPENSE to "Food & groceries",
    EntryKind.EXPENSE to "Transport",
    EntryKind.EXPENSE to "Housing",
    EntryKind.EXPENSE to "Bills & utilities",
    EntryKind.EXPENSE to "Shopping",
    EntryKind.EXPENSE to "Health",
    EntryKind.EXPENSE to "Entertainment",
    EntryKind.EXPENSE to "Other",
    EntryKind.INCOME to "Salary",
    EntryKind.INCOME to "Gifts",
    EntryKind.INCOME to "Refunds",
    EntryKind.INCOME to "Other",
)

/**
 * Real ISO 4217 codes known to the platform, minus the testing/"no currency" codes.
 * Android's Currency.getInstance() accepts ANY 3-letter string, so we check this list instead.
 */
private val knownCurrencyCodes: Set<String> by lazy {
    java.util.Currency.getAvailableCurrencies()
        .map { it.currencyCode }
        .toSet() - setOf("XXX", "XTS", "XYZ")
}

/**
 * Reads a typed rate such as "48.50" or "48,50". Must be positive, at most 8 decimal places and
 * below one billion, so a typo can't produce an absurd total. Throws with a readable message.
 */
fun parseManualRate(text: String): java.math.BigDecimal {
    val value = text.trim().replace(',', '.').toBigDecimalOrNull()
        ?: throw IllegalArgumentException("Enter a number, e.g. 48.50")
    require(value.signum() > 0) { "The rate must be above zero." }
    require(value.stripTrailingZeros().scale() <= 8) { "Use at most 8 decimal places." }
    require(value < java.math.BigDecimal("1000000000")) { "That rate is too large." }
    return value.stripTrailingZeros()
}

/** All real ISO 4217 codes, sorted. */
fun allCurrencyCodes(): List<String> = knownCurrencyCodes.sorted()

/** True when [code] is a real ISO 4217 currency code, e.g. USD, EUR, EGP. */
fun isValidCurrencyCode(code: String): Boolean = code in knownCurrencyCodes

const val HISTORY_LIMIT = 200

data class BalanceCheck(val storedMinor: Long, val entriesMinor: Long) {
    val isConsistent: Boolean get() = storedMinor == entriesMinor
}

const val TRANSACTIONS_LIMIT = 500

/** Which category entries must have: any, none, or one specific category. */
sealed class CategoryFilter(val mode: Int, val id: String) {
    data object Any : CategoryFilter(0, "")
    data object Uncategorized : CategoryFilter(1, "")
    class Is(categoryId: String) : CategoryFilter(2, categoryId) {
        override fun equals(other: kotlin.Any?) = other is Is && other.id == id
        override fun hashCode() = id.hashCode()
    }
}

/** Everything the all-transactions screen can filter by. Dates are epoch ms; [toEpochMs] is exclusive. */
data class TransactionFilter(
    val fromEpochMs: Long = Long.MIN_VALUE,
    val toEpochMs: Long = Long.MAX_VALUE,
    val accountId: String? = null,
    val category: CategoryFilter = CategoryFilter.Any,
    val kind: EntryKind? = null,
    val search: String = "",
)

/** Turns typed text into a LIKE pattern: "%text%", with the wildcards % and _ (and the escape !) made literal. */
fun searchPattern(search: String): String {
    val text = search.trim()
    if (text.isEmpty()) return ""
    val escaped = buildString {
        for (ch in text) {
            if (ch == '!' || ch == '%' || ch == '_') append('!')
            append(ch)
        }
    }
    return "%$escaped%"
}

/**
 * What the record dialog starts with when copying an entry. [kind] is EXPENSE, INCOME or TRANSFER_OUT
 * (meaning "a transfer from [accountId] to [toAccountId]"). Amounts are positive minor units.
 */
data class EntryDraft(
    val accountId: String,
    val kind: EntryKind,
    val amountMinor: Long,
    val categoryId: String?,
    val note: String,
    val toAccountId: String? = null,
    val receivedMinor: Long? = null,
)
