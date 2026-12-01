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

    /** The form for editing an entry: like a copy, but it keeps the entry's date. */
    suspend fun draftForEdit(entryId: String): EntryDraft = database.withTransaction {
        val entry = checkNotNull(dao.entry(entryId)) { "Entry does not exist." }
        val sides = entry.transferGroupId?.let { dao.transferSides(it) } ?: listOf(entry)
        require(sides.all { it.reversesEntryId == null && !dao.isReversed(it.id) }) {
            "A reversed entry can't be edited. You can delete it."
        }
        draftFromEntry(entryId).copy(occurredAtEpochMs = entry.occurredAtEpochMs, editingEntryId = entry.id)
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
    suspend fun updateAccount(
        accountId: String,
        name: String,
        currencyCode: String,
        nowEpochMs: Long,
        /** Null keeps the current value. */
        iconKey: String? = null,
        colorKey: String? = null,
        showInDefaultCurrency: Boolean? = null,
    ) {
        val cleanName = name.trim()
        val cleanCurrency = currencyCode.trim().uppercase()
        require(cleanName.isNotEmpty()) { "Account name is required." }
        require(cleanName.length <= MAX_ACCOUNT_NAME_LENGTH) { "Account name is too long." }
        require(isValidCurrencyCode(cleanCurrency)) { "Unknown currency code: $cleanCurrency" }
        database.withTransaction {
            val current = checkNotNull(dao.accounts().firstOrNull { it.id == accountId }) { "Account does not exist." }
            require(dao.countAccountsNamed(cleanName, excludeId = accountId) == 0) { "You already have an account with this name." }
            if (cleanCurrency != current.currencyCode) {
                require(!hasUndoHistory(accountId)) {
                    "The Change log can still restore entries to this account, so its currency can't change."
                }
                require(dao.entryCount(accountId) == 0) {
                    "This account already has entries, so its currency can't change. Create a new account instead."
                }
            }
            val icon = iconKey ?: current.iconKey
            val color = colorKey ?: current.colorKey
            val show = showInDefaultCurrency ?: current.showInDefaultCurrency
            if (cleanName == current.name && cleanCurrency == current.currencyCode && icon == current.iconKey &&
                color == current.colorKey && show == current.showInDefaultCurrency
            ) {
                return@withTransaction
            }
            dao.setAccountLook(accountId, icon, color, nowEpochMs)
            dao.setShowInDefaultCurrency(accountId, show, nowEpochMs)
            dao.updateAccountDetails(accountId, cleanName, cleanCurrency, nowEpochMs)
            dao.insertAuditEvent(AuditEventEntity(UUID.randomUUID().toString(), accountId, "account_updated", 1, nowEpochMs))
        }
    }

    fun observeDividers(): Flow<List<DividerEntity>> = dao.observeDividers()

    /** Accounts and dividers in their shared order. */
    private suspend fun listIds(): List<String> {
        val accounts = dao.accounts().map { Triple(it.sortOrder, 1, it.id) to it.name }
        val dividers = dao.dividers().map { Triple(it.sortOrder, 0, it.id) to it.name }
        return (accounts + dividers)
            .sortedWith(compareBy({ it.first.first }, { it.first.second }, { it.second }, { it.first.third }))
            .map { it.first.third }
    }

    /** Writes positions 0..n for [ids]; an id is either an account or a divider. */
    private suspend fun renumber(ids: List<String>) {
        ids.forEachIndexed { index, id ->
            dao.setAccountSortOrder(id, index)
            dao.setDividerSortOrder(id, index)
        }
    }

    private suspend fun audit(aggregateId: String, type: String, nowEpochMs: Long) =
        dao.insertAuditEvent(AuditEventEntity(UUID.randomUUID().toString(), aggregateId, type, 1, nowEpochMs))

    /** Moves an account or divider so it ends up at [toIndex] (counted without itself). */
    suspend fun moveListItem(itemId: String, toIndex: Int, nowEpochMs: Long) {
        database.withTransaction {
            val ids = listIds()
            require(itemId in ids) { "That item isn't in the list." }
            val moved = ids.filter { it != itemId }.toMutableList()
            moved.add(toIndex.coerceIn(0, moved.size), itemId)
            if (moved == ids) return@withTransaction
            renumber(moved)
            audit(itemId, "account_list_reordered", nowEpochMs)
        }
    }

    /** Moves an account or divider one place up (-1) or down (+1). */
    suspend fun moveListItemBy(itemId: String, step: Int, nowEpochMs: Long) {
        val index = database.withTransaction { listIds().indexOf(itemId) }
        if (index >= 0) moveListItem(itemId, index + step, nowEpochMs)
    }

    /** A new divider at [atIndex]; like the spare divider, it starts without a name. */
    suspend fun createDivider(atIndex: Int, sumCurrency: String, nowEpochMs: Long, name: String = ""): DividerEntity {
        require(isValidCurrencyCode(sumCurrency)) { "Unknown currency code: $sumCurrency" }
        return database.withTransaction {
            val divider = DividerEntity(
                id = UUID.randomUUID().toString(), name = cleanDividerName(name), showSum = true,
                sumCurrency = sumCurrency, sortOrder = atIndex, createdAtEpochMs = nowEpochMs,
                updatedAtEpochMs = nowEpochMs,
            )
            insertDividerAt(divider, atIndex)
            audit(divider.id, "divider_created", nowEpochMs)
            divider
        }
    }

    private suspend fun insertDividerAt(divider: DividerEntity, atIndex: Int) {
        val ids = listIds().toMutableList()
        ids.add(atIndex.coerceIn(0, ids.size), divider.id)
        dao.insertDivider(divider)
        renumber(ids)
    }

    private fun cleanDividerName(name: String): String {
        val clean = name.trim()
        require(clean.length <= MAX_ACCOUNT_NAME_LENGTH) { "Name is too long." }
        return clean
    }

    suspend fun updateDivider(id: String, name: String, showSum: Boolean, sumCurrency: String, nowEpochMs: Long) {
        require(isValidCurrencyCode(sumCurrency)) { "Unknown currency code: $sumCurrency" }
        database.withTransaction {
            val current = checkNotNull(dao.divider(id)) { "Divider does not exist." }
            val next = current.copy(name = cleanDividerName(name), showSum = showSum, sumCurrency = sumCurrency)
            if (next == current) return@withTransaction
            check(dao.updateDivider(next.copy(updatedAtEpochMs = nowEpochMs)) == 1) { "Divider does not exist." }
            audit(id, "divider_updated", nowEpochMs)
        }
    }

    /** Removes only the line: its accounts join the group above. Returns it, for [restoreDivider]. */
    suspend fun deleteDivider(id: String, nowEpochMs: Long): DividerEntity = database.withTransaction {
        val ids = listIds()
        val divider = checkNotNull(dao.divider(id)) { "Divider does not exist." }
            .copy(sortOrder = ids.indexOf(id))
        check(dao.deleteDivider(id) == 1) { "Divider does not exist." }
        renumber(ids.filter { it != id })
        audit(id, "divider_deleted", nowEpochMs)
        divider
    }

    /** Puts a just-deleted divider back where it was. */
    suspend fun restoreDivider(divider: DividerEntity, nowEpochMs: Long) {
        database.withTransaction {
            if (dao.divider(divider.id) != null) return@withTransaction
            insertDividerAt(divider, divider.sortOrder)
            audit(divider.id, "divider_restored", nowEpochMs)
        }
    }

    /** True while some delete or edit that could still be undone would put an entry back into this account. */
    private suspend fun hasUndoHistory(accountId: String): Boolean =
        dao.activeChanges().any { change -> change.before.any { it.accountId == accountId } }

    /** True when the account's currency can no longer change. */
    suspend fun currencyLocked(accountId: String): Boolean = database.withTransaction {
        dao.entryCount(accountId) > 0 || hasUndoHistory(accountId)
    }

    /** Why an account can't be deleted right now, or null if it can. */
    suspend fun deleteBlocker(accountId: String): String? = database.withTransaction {
        when {
            dao.entryCount(accountId) > 0 -> "Accounts with entries can't be deleted, so their history is kept."
            hasUndoHistory(accountId) -> "The Change log can still restore entries to this account, so it can't be deleted yet."
            dao.accountCount() <= 1 -> "You need at least one account."
            else -> null
        }
    }

    /** Deletes an account that has never had an entry (and isn't the last one). */
    suspend fun deleteAccount(accountId: String, nowEpochMs: Long) {
        database.withTransaction {
            deleteBlocker(accountId)?.let { throw IllegalArgumentException(it) }
            check(dao.deleteAccount(accountId) == 1) { "Account does not exist." }
            renumber(listIds())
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
        iconKey: String = DEFAULT_ICON_KEY,
        colorKey: String = DEFAULT_COLOR_KEY,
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
                // New accounts go to the end of the list.
                sortOrder = listIds().size,
                iconKey = iconKey,
                colorKey = colorKey,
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
            changeLog = dao.allChanges(),
            dividers = dao.dividers(),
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
            dao.deleteAllChanges()
            dao.deleteAllDividers()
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
            dao.insertChanges(snapshot.changeLog)
            dao.insertDividers(snapshot.dividers)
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

    fun observeMoneyMoves(): Flow<List<MoneyMove>> = dao.observeMoneyMoves()

    fun observeChanges(limit: Int = HISTORY_LIMIT): Flow<List<ChangeLogEntity>> = dao.observeChanges(limit)

    /**
     * Deletes an entry and keeps it in the change log so it can be brought back. Takes everything that only
     * makes sense together: both sides of a transfer, and an entry with its reversal. Balances are
     * corrected and everything succeeds or fails together. Returns the change id, for [undoChange].
     */
    suspend fun deleteEntry(entryId: String, nowEpochMs: Long): Long = database.withTransaction {
        val entries = linkedEntries(entryId)
        removeEntries(entries, nowEpochMs)
        record(CHANGE_DELETED, entries, emptyList(), entryId, "ledger_entry_deleted", nowEpochMs)
    }

    /**
     * Changes an entry in place (same id), keeping the old values in the change log so the edit can be
     * undone. The account and the type stay the same; a transfer's two sides change together.
     * Reversed entries and reversals can't be edited. Returns the change id, or null if nothing changed.
     */
    suspend fun updateEntry(entryId: String, edit: EntryEdit, nowEpochMs: Long): Long? {
        require(edit.amountMinor > 0L) { "Amount must be above zero." }
        require(edit.note.trim().length <= MAX_NOTE_LENGTH) { "Note is too long." }
        return database.withTransaction {
            val entry = checkNotNull(dao.entry(entryId)) { "Entry does not exist." }
            val group = entry.transferGroupId
            val before = if (group == null) listOf(entry) else dao.transferSides(group)
            require(before.all { it.reversesEntryId == null && !dao.isReversed(it.id) }) {
                "A reversed entry can't be edited. You can delete it."
            }
            val after = if (group == null) {
                edit.categoryId?.let { id ->
                    val categoryKind = checkNotNull(dao.categoryKind(id)) { "Category does not exist." }
                    require(categoryKind == entry.kind) { "That category is for another type of entry." }
                }
                listOf(
                    entry.copy(
                        amountMinor = if (entry.kind.isInflow) edit.amountMinor else -edit.amountMinor,
                        categoryId = edit.categoryId,
                        note = edit.note.trim(),
                        occurredAtEpochMs = edit.occurredAtEpochMs,
                    ),
                )
            } else {
                check(before.size == 2) { "The other side of this transfer is missing." }
                val out = before.first { it.kind == EntryKind.TRANSFER_OUT }
                val into = before.first { it.kind == EntryKind.TRANSFER_IN }
                val toId = requireNotNull(edit.toAccountId) { "Pick where the money goes." }
                val received = requireNotNull(edit.receivedMinor) { "Enter the amount received." }
                require(toId != out.accountId) { "Pick two different accounts." }
                require(received > 0L) { "Amounts must be above zero." }
                val toCurrency = checkNotNull(dao.accountCurrency(toId)) { "Account does not exist." }
                if (toCurrency == out.currencyCode) {
                    require(edit.amountMinor == received) { "Both accounts use $toCurrency, so the amounts must match." }
                }
                listOf(
                    out.copy(amountMinor = -edit.amountMinor, note = edit.note.trim(), occurredAtEpochMs = edit.occurredAtEpochMs),
                    into.copy(
                        accountId = toId, currencyCode = toCurrency, amountMinor = received,
                        note = edit.note.trim(), occurredAtEpochMs = edit.occurredAtEpochMs,
                    ),
                )
            }
            if (after.toSet() == before.toSet()) return@withTransaction null
            replaceEntries(before, after, nowEpochMs)
            record(CHANGE_EDITED, before, after, entryId, "ledger_entry_edited", nowEpochMs)
        }
    }

    /**
     * Puts a deleted or edited entry back as it was. Refused, with the reason, when that is no longer
     * safe: already undone, a newer change touches the same entry, the entry isn't as this change left it,
     * or an account or category it needs has gone or changed.
     */
    suspend fun undoChange(changeId: Long, nowEpochMs: Long) {
        database.withTransaction {
            val change = checkNotNull(dao.change(changeId)) { "That change doesn't exist." }
            check(change.undoneAtEpochMs == null) { "This change has already been undone." }
            check(dao.activeChanges().none { it.id > change.id && it.entryIds.any(change.entryIds::contains) }) {
                "Undo the newer change to this entry first."
            }
            val before = change.before
            val after = change.after
            if (change.action == CHANGE_DELETED) {
                check(before.all { dao.entry(it.id) == null }) { "This entry is already back." }
            } else {
                check(after.all { dao.entry(it.id) == it }) { "This entry has changed since, so the edit can't be undone." }
            }
            for (entry in before) {
                val currency = checkNotNull(dao.accountCurrency(entry.accountId)) {
                    "Its account no longer exists, so this can't be undone."
                }
                check(currency == entry.currencyCode) { "Its account now uses $currency, so this can't be undone." }
                entry.categoryId?.let {
                    check(dao.categoryKind(it) == entry.kind) { "Its category no longer exists, so this can't be undone." }
                }
            }
            if (change.action == CHANGE_DELETED) insertEntriesWithBalances(before, nowEpochMs) else replaceEntries(after, before, nowEpochMs)
            check(dao.markUndone(change.id, nowEpochMs) == 1) { "This change has already been undone." }
            dao.insertAuditEvent(
                AuditEventEntity(UUID.randomUUID().toString(), before.first().id, "change_undone", 1, nowEpochMs),
            )
        }
    }

    /** The entry plus everything tied to it: transfer sides, its reversal, or what it reverses. */
    private suspend fun linkedEntries(entryId: String): List<LedgerEntryEntity> {
        val found = LinkedHashMap<String, LedgerEntryEntity>()
        val queue = ArrayDeque(listOf(checkNotNull(dao.entry(entryId)) { "Entry does not exist." }))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (found.put(next.id, next) != null) continue
            next.transferGroupId?.let { queue.addAll(dao.transferSides(it)) }
            dao.reversalOf(next.id)?.let(queue::add)
            next.reversesEntryId?.let { id -> dao.entry(id)?.let(queue::add) }
        }
        return found.values.toList()
    }

    private suspend fun adjustBalance(accountId: String, delta: Long, nowEpochMs: Long) {
        check(dao.applyBalanceDelta(accountId, delta, nowEpochMs) == 1) { "Account does not exist." }
    }

    private suspend fun removeEntries(entries: List<LedgerEntryEntity>, nowEpochMs: Long) {
        // Reversals first: they point at their originals.
        for (entry in entries.sortedBy { it.reversesEntryId == null }) {
            adjustBalance(entry.accountId, -entry.amountMinor, nowEpochMs)
            check(dao.deleteEntry(entry.id) == 1) { "Entry does not exist." }
        }
    }

    private suspend fun insertEntriesWithBalances(entries: List<LedgerEntryEntity>, nowEpochMs: Long) {
        for (entry in entries.sortedBy { it.reversesEntryId != null }) {
            adjustBalance(entry.accountId, entry.amountMinor, nowEpochMs)
            dao.insertEntry(entry)
        }
    }

    private suspend fun replaceEntries(from: List<LedgerEntryEntity>, to: List<LedgerEntryEntity>, nowEpochMs: Long) {
        for (entry in from) adjustBalance(entry.accountId, -entry.amountMinor, nowEpochMs)
        for (entry in to) {
            adjustBalance(entry.accountId, entry.amountMinor, nowEpochMs)
            check(dao.updateEntry(entry) == 1) { "Entry does not exist." }
        }
    }

    private suspend fun record(
        action: String,
        before: List<LedgerEntryEntity>,
        after: List<LedgerEntryEntity>,
        entryId: String,
        auditType: String,
        nowEpochMs: Long,
    ): Long {
        val id = dao.insertChange(
            ChangeLogEntity(
                action = action, beforeJson = entriesToJson(before), afterJson = entriesToJson(after),
                createdAtEpochMs = nowEpochMs,
            ),
        )
        dao.insertAuditEvent(AuditEventEntity(UUID.randomUUID().toString(), entryId, auditType, 1, nowEpochMs))
        return id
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
    /** Set only when editing: the entry's own date, and which entry to save over. */
    val occurredAtEpochMs: Long? = null,
    val editingEntryId: String? = null,
)
