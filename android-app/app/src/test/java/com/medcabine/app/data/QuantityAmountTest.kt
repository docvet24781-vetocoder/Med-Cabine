package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QuantityAmountTest {
    @Test
    fun parsesWholeAndFractionalQuantitiesExactly() {
        assertEquals(1_000L, QuantityAmount.parseMilliUnits("1"))
        assertEquals(1_250L, QuantityAmount.parseMilliUnits("1.25"))
        assertEquals(1_250L, QuantityAmount.parseMilliUnits("1,250"))
        assertEquals(125L, QuantityAmount.parseMilliUnits("0.125"))
    }

    @Test
    fun rejectsZeroNegativeAndMoreThanThreeFractionDigits() {
        assertThrows(IllegalArgumentException::class.java) { QuantityAmount.parseMilliUnits("0") }
        assertThrows(IllegalArgumentException::class.java) { QuantityAmount.parseMilliUnits("-1") }
        assertThrows(ArithmeticException::class.java) { QuantityAmount.parseMilliUnits("1.0001") }
    }

    @Test
    fun formatsWithoutFloatingPointArtifacts() {
        assertEquals("1.25", QuantityAmount.formatMilliUnits(1_250L))
        assertEquals("0.125", QuantityAmount.formatMilliUnits(125L))
    }
}
