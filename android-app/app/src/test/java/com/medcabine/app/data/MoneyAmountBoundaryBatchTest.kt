package com.medcabine.app.data

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MoneyAmountBoundaryBatchTest {
    @Test
    fun acceptsZeroFractionDigitsForWholeUnitCurrencies() {
        assertEquals(1234L, MoneyAmount.parseMinorUnits("1234", fractionDigits = 0))
    }

    @Test
    fun acceptsMaximumSupportedFourFractionDigits() {
        assertEquals(12345L, MoneyAmount.parseMinorUnits("1.2345", fractionDigits = 4))
    }

    @Test
    fun rejectsFractionDigitsBelowZero() {
        assertThrows(IllegalArgumentException::class.java) {
            MoneyAmount.parseMinorUnits("1", fractionDigits = -1)
        }
    }

    @Test
    fun rejectsFractionDigitsAboveFour() {
        assertThrows(IllegalArgumentException::class.java) {
            MoneyAmount.parseMinorUnits("1", fractionDigits = 5)
        }
    }

    @Test
    fun rejectsBlankInputAfterTrimming() {
        listOf("", "   ", "\t\n").forEach { input ->
            assertThrows(IllegalArgumentException::class.java) {
                MoneyAmount.parseMinorUnits(input)
            }
        }
    }

    @Test
    fun rejectsNegativeAmountsIncludingNegativeZeroNotation() {
        assertThrows(IllegalArgumentException::class.java) {
            MoneyAmount.parseMinorUnits("-0.01")
        }
        assertEquals(0L, MoneyAmount.parseMinorUnits("-0.00"))
    }

    @Test
    fun acceptsTrailingZerosBeyondCurrencyPrecisionWhenValueIsExact() {
        assertEquals(1234L, MoneyAmount.parseMinorUnits("12.3400"))
    }

    @Test
    fun rejectsNonZeroExcessPrecisionInsteadOfRounding() {
        assertThrows(ArithmeticException::class.java) {
            MoneyAmount.parseMinorUnits("12.345")
        }
    }

    @Test
    fun acceptsLargestLongValueWithoutOverflow() {
        assertEquals(Long.MAX_VALUE, MoneyAmount.parseMinorUnits(Long.MAX_VALUE.toString(), 0))
    }

    @Test
    fun rejectsValuesOutsideLongRange() {
        val tooLarge = BigDecimal.valueOf(Long.MAX_VALUE).add(BigDecimal.ONE).toPlainString()
        assertThrows(ArithmeticException::class.java) {
            MoneyAmount.parseMinorUnits(tooLarge, 0)
        }
    }
}
