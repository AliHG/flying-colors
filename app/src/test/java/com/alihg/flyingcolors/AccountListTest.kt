package com.alihg.flyingcolors

import com.alihg.flyingcolors.data.AccountEntity
import com.alihg.flyingcolors.data.DividerEntity
import com.alihg.flyingcolors.rates.ManualRate
import com.alihg.flyingcolors.rates.RateSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class AccountListTest {
    private fun account(id: String, order: Int, balance: Long = 0, currency: String = "SAR") =
        AccountEntity(id, id, currency, balance, 0, 0, sortOrder = order)

    private fun divider(id: String, order: Int) = DividerEntity(id, id, true, "SAR", order, 0, 0)

    // top, [A: x, y], [B: z], [C: empty]
    private val items = orderedItems(
        listOf(account("z", 5), account("top", 0), account("x", 2), account("y", 3)),
        listOf(divider("A", 1), divider("B", 4), divider("C", 6)),
    )
    private val ids = items.map { it.id }

    @Test
    fun accountsAndDividersShareOneOrder() {
        assertEquals(listOf("top", "A", "x", "y", "B", "z", "C"), ids)
    }

    @Test
    fun aGroupIsEverythingUpToTheNextDivider() {
        val groups = groupMembers(items).mapValues { it.value.map { a -> a.id } }
        assertEquals(mapOf("A" to listOf("x", "y"), "B" to listOf("z"), "C" to emptyList()), groups)
    }

    @Test
    fun closingAGroupHidesOnlyItsAccounts() {
        assertEquals(listOf("top", "A", "B", "z", "C"), visibleItems(items, setOf("A")).map { it.id })
    }

    @Test
    fun droppingJustBelowAClosedDividerMakesItFirstInThatGroup() {
        val visible = visibleItems(items, setOf("A")).map { it.id } // top, A, B, z, C
        // "z" dragged to just below the closed A (after the rows top and A).
        assertEquals(2, dropIndex(ids, visible, "z", 2)) // top, A, z, x, y, B, C
    }

    @Test
    fun draggingADividerMovesOnlyTheDivider() {
        // B dropped between x and y: y and z are now in B's group.
        val index = dropIndex(ids, ids, "B", 3)
        val moved = ids.filter { it != "B" }.toMutableList().apply { add(index, "B") }
        assertEquals(listOf("top", "A", "x", "B", "y", "z", "C"), moved)
    }

    @Test
    fun theSpareDividerIsInsertedWhereItIsDropped() {
        assertEquals(0, dropIndex(ids, ids, null, 0))
        assertEquals(3, dropIndex(ids, ids, null, 3))
        assertEquals(ids.size, dropIndex(ids, ids, null, 99))
    }

    @Test
    fun groupTotalsConvertEachCurrencyOnceIntoTheDividersCurrency() {
        val sources = RateSources(listOf(ManualRate("USD", "SAR", BigDecimal("3.8"))))
        val cents = listOf("a", "b", "c").map { account(it, 0, 1, "USD") }
        assertEquals(11L, groupTotal(cents, "SAR", sources)!!.amountMinor) // 0.03 * 3.8, not 3 x 0.04
        val mixed = groupTotal(listOf(account("s", 0, 500), account("e", 0, 100, "EUR")), "SAR", sources)!!
        assertEquals(500L, mixed.amountMinor)
        assertEquals(setOf("EUR"), mixed.missingCurrencies)
        assertEquals(true, mixed.converted)
    }

    @Test
    fun anEmptyGroupHasNoTotal() {
        assertNull(groupTotal(emptyList(), "SAR", RateSources()))
    }
}
