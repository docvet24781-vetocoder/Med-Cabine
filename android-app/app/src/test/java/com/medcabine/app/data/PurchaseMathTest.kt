package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PurchaseMathTest {
    @Test
    fun calculatesWholeAndFractionalQuantitiesExactly() {
        assertEquals(170000L, PurchaseMath.calculateLineTotal(1_000L, 170_000L))
        assertEquals(255000L, PurchaseMath.calculateLineTotal(1_500L, 170_000L))
    }

    @Test
    fun roundsHalfUpAtTheSmallestCurrencyUnit() {
        assertEquals(2L, PurchaseMath.calculateLineTotal(1_000L, 2L))
        assertEquals(2L, PurchaseMath.calculateLineTotal(500L, 3L))
    }

    @Test
    fun rejectsInvalidQuantitiesAndPrices() {
        assertThrows(IllegalArgumentException::class.java) {
            PurchaseMath.calculateLineTotal(0L, 100L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PurchaseMath.calculateLineTotal(1_000L, -1L)
        }
    }
}
