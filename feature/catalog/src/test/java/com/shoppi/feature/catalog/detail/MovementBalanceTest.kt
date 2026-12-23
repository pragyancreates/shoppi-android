package com.shoppi.feature.catalog.detail

import com.google.common.truth.Truth.assertThat
import com.shoppi.feature.catalog.testMovement
import org.junit.Test

/**
 * Running balance-after in item history (M9 Task 5, JVM): pure fold
 * over the FULL DAO-desc list (created_at DESC, rowid DESC), folded
 * ascending (reversed). Same-millisecond ties therefore resolve to
 * insertion order, matching the DAO rowid tie-break.
 */
class MovementBalanceTest {

    @Test
    fun emptyInputReturnsEmpty() {
        val result = withRunningBalances(emptyList())
        assertThat(result).isEmpty()
    }

    @Test
    fun singleOpeningBalanceIsItsDelta() {
        val opening = testMovement("m1", "item-1", "opening", 5000L, createdAt = 1L)
        val result = withRunningBalances(listOf(opening))
        assertThat(result).hasSize(1)
        assertThat(result.single().movement).isEqualTo(opening)
        assertThat(result.single().balanceAfterMilli).isEqualTo(5000L)
    }

    @Test
    fun descendingPairBalancesInDescOrder() {
        // DAO order (newest first): adjust at t3, opening at t1.
        val adjust = testMovement("m2", "item-1", "adjustment", -2000L, createdAt = 3L)
        val opening = testMovement("m1", "item-1", "opening", 5000L, createdAt = 1L)
        val result = withRunningBalances(listOf(adjust, opening))
        assertThat(result.map { it.movement.id }).containsExactly("m2", "m1").inOrder()
        assertThat(result.map { it.balanceAfterMilli }).containsExactly(3000L, 5000L).inOrder()
    }

    @Test
    fun sameTimestampTiesFoldInInsertionOrder() {
        // Insertion order: a (+1000), b (+2000), c (-500), all same
        // createdAt. DAO breaks the tie by rowid DESC, so DAO order
        // is [c, b, a]; the reversed fold is insertion order:
        // a -> 1000, b -> 3000, c -> 2500.
        val a = testMovement("a", "item-1", "opening", 1000L, createdAt = 100L)
        val b = testMovement("b", "item-1", "adjustment", 2000L, createdAt = 100L)
        val c = testMovement("c", "item-1", "adjustment", -500L, createdAt = 100L)
        val result = withRunningBalances(listOf(c, b, a))
        assertThat(result.map { it.movement.id }).containsExactly("c", "b", "a").inOrder()
        assertThat(result.map { it.balanceAfterMilli })
            .containsExactly(2500L, 3000L, 1000L).inOrder()
    }

    @Test
    fun negativeGoingBalanceIsSignAgnostic() {
        val adjust = testMovement("m2", "item-1", "adjustment", -7000L, createdAt = 2L)
        val opening = testMovement("m1", "item-1", "opening", 5000L, createdAt = 1L)
        val result = withRunningBalances(listOf(adjust, opening))
        assertThat(result.map { it.movement.id }).containsExactly("m2", "m1").inOrder()
        assertThat(result.map { it.balanceAfterMilli }).containsExactly(-2000L, 5000L).inOrder()
    }

    @Test
    fun thirtyRowsHelperReturnsAllAndIndex24IsFullCumulative() {
        // 30 chronological rows, +1000 each, timestamps 1..30.
        // DAO-desc is the reverse. Desc index 24 is chronological
        // row 6 (30 - 24), whose full-history cumulative is 6000 —
        // a fold over only the displayed 25 would give 1000 there.
        val ascending = (1..30).map { i ->
            testMovement(
                id = "m%02d".format(i),
                itemId = "item-1",
                type = if (i == 1) "opening" else "adjustment",
                deltaMilli = 1000L,
                createdAt = i.toLong(),
            )
        }
        val daoDesc = ascending.reversed()
        val result = withRunningBalances(daoDesc)
        assertThat(withRunningBalances(daoDesc.take(25), daoDesc.sumOf { it.quantityDeltaMilli }))
            .isEqualTo(result.take(25))
        assertThat(result).hasSize(30)
        assertThat(result.map { it.movement.id })
            .containsExactlyElementsIn(daoDesc.map { it.id }).inOrder()
        assertThat(result[24].movement.id).isEqualTo("m06")
        assertThat(result[24].balanceAfterMilli).isEqualTo(6000L)
        assertThat(result.first().balanceAfterMilli).isEqualTo(30000L)
        assertThat(result.last().balanceAfterMilli).isEqualTo(1000L)
    }
}
