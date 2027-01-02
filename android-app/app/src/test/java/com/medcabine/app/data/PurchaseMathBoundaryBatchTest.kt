package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PurchaseMathBoundaryBatchTest {
    @Test
    fun allowsZeroUnitPriceForPositiveQuantity() {
        assertEquals(0L, PurchaseMath.calculateLineTotal(5_000L, 0L))
    }

    @Test
    fun roundsValuesBelowHalfDown() {
        assertEquals(0L, PurchaseMath.calculateLineTotal(499L, 1L))
    }

    @Test
    fun roundsExactHalfUp() {
        assertEquals(1L, PurchaseMath.calculateLineTotal(500L, 1L))
    }

    @Test
    fun roundsValuesAboveHalfUp() {
        assertEquals(1L, PurchaseMath.calculateLineTotal(501L, 1L))
    }

    @Test
    fun roundsOneAndHalfMinorUnitsUpToTwo() {
        assertEquals(2L, PurchaseMath.calculateLineTotal(1_500L, 1L))
    }

    @Test
    fun roundsOnePointFourNineNineMinorUnitsDownToOne() {
        assertEquals(1L, PurchaseMath.calculateLineTotal(1_499L, 1L))
    }

    @Test
    fun acceptsMaximumUnitPriceForOneWholeQuantityUnit() {
        assertEquals(Long.MAX_VALUE, PurchaseMath.calculateLineTotal(1_000L, Long.MAX_VALUE))
    }

    @Test
    fun acceptsMaximumQuantityWhenUnitPriceIsZero() {
        assertEquals(0L, PurchaseMath.calculateLineTotal(Long.MAX_VALUE, 0L))
    }

    @Test
    fun rejectsResultBeyondLongRange() {
        assertThrows(ArithmeticException::class.java) {
            PurchaseMath.calculateLineTotal(2_000L, Long.MAX_VALUE)
        }
    }

    @Test
    fun rejectsNegativeQuantityAndNegativeUnitPrice() {
        assertThrows(IllegalArgumentException::class.java) {
            PurchaseMath.calculateLineTotal(-1L, 100L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PurchaseMath.calculateLineTotal(1_000L, -1L)
        }
    }
}
