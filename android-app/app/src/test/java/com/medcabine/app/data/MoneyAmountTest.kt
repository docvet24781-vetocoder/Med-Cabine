package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MoneyAmountTest {
    @Test
    fun parsesAlgerianDecimalSeparatorExactly() {
        assertEquals(170000L, MoneyAmount.parseMinorUnits("1700,00"))
        assertEquals(180050L, MoneyAmount.parseMinorUnits("1800.50"))
    }

    @Test
    fun rejectsMoreFractionDigitsThanCurrencySupports() {
        assertThrows(ArithmeticException::class.java) {
            MoneyAmount.parseMinorUnits("12.345")
        }
    }

    @Test
    fun formatsMinorUnitsWithoutFloatingPointDrift() {
        assertEquals("1800.50", MoneyAmount.formatMinorUnits(180050L))
    }
}
