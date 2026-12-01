package com.alihg.flyingcolors

import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.DividerEntity
import com.alihg.flyingcolors.rates.ExchangeRates
import com.alihg.flyingcolors.rates.RateSources

/**
 * Accounts and dividers form one ordered list. A divider's group is the accounts after it, up to the next
 * divider; accounts above the first divider belong to no group.
 */
sealed interface ListItem {
    val id: String
    val sortOrder: Int

    data class Account(val account: AccountEntity) : ListItem {
        override val id get() = account.id
        override val sortOrder get() = account.sortOrder
    }

    data class Divider(val divider: DividerEntity) : ListItem {
        override val id get() = divider.id
        override val sortOrder get() = divider.sortOrder
    }
}

/** Position, then dividers before accounts, then name, so ties can't make the order jump about. */
fun orderedItems(accounts: List<AccountEntity>, dividers: List<DividerEntity>): List<ListItem> =
    (dividers.map { ListItem.Divider(it) } + accounts.map { ListItem.Account(it) }).sortedWith(
        compareBy<ListItem> { it.sortOrder }
            .thenBy { if (it is ListItem.Divider) 0 else 1 }
            .thenBy { if (it is ListItem.Account) it.account.name else (it as ListItem.Divider).divider.name }
            .thenBy { it.id },
    )

/** The accounts in each divider's group, by divider id. */
fun groupMembers(items: List<ListItem>): Map<String, List<AccountEntity>> {
    val groups = LinkedHashMap<String, MutableList<AccountEntity>>()
    var current: MutableList<AccountEntity>? = null
    for (item in items) {
        when (item) {
            is ListItem.Divider -> current = mutableListOf<AccountEntity>().also { groups[item.id] = it }
            is ListItem.Account -> current?.add(item.account)
        }
    }
    return groups
}

/** The list as shown: accounts under a closed divider are left out. */
fun visibleItems(items: List<ListItem>, closed: Set<String>): List<ListItem> {
    var hiding = false
    return items.filter { item ->
        if (item is ListItem.Divider) {
            hiding = item.id in closed
            true
        } else {
            !hiding
        }
    }
}

/** A divider's total in its own currency. */
data class GroupTotal(
    val amountMinor: Long,
    val currencyCode: String,
    val converted: Boolean,
    val missingCurrencies: Set<String>,
)

/** Null for an empty group (shown as a dash). Each currency's sum is converted once. */
fun groupTotal(members: List<AccountEntity>, currency: String, sources: RateSources): GroupTotal? {
    if (members.isEmpty()) return null
    val sums = members.groupBy { it.currencyCode }.map { (code, list) -> list.sumOf { it.balanceMinor } to code }
    val total = ExchangeRates.total(sums, currency, sources)
    return GroupTotal(total.amountMinor, currency, sums.any { it.second != currency }, total.missingCurrencies)
}

/**
 * Where a drop lands in the full list. [visible] is what's on screen without the dragged item, and the item
 * was dropped so that it comes after [slot] of those rows (0 = at the top). It goes right after that row
 * in the full list, so dropping just below a closed divider makes it the first in that group. The result is
 * an index into the full list without the dragged item.
 */
fun dropIndex(full: List<String>, visible: List<String>, movingId: String?, slot: Int): Int {
    val others = full.filter { it != movingId }
    val shown = visible.filter { it != movingId }
    val after = slot.coerceIn(0, shown.size)
    return if (after == 0) 0 else others.indexOf(shown[after - 1]) + 1
}
