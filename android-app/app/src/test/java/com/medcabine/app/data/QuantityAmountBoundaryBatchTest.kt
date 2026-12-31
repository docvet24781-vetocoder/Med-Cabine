package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QuantityAmountBoundaryBatchTest {
    @Test
    fun trimsWhitespaceAndAcceptsDecimalComma() {
        assertEquals(1_250L, QuantityAmount.parseMilliUnits("  1,25  "))
    }

    @Test
    fun rejectsBlankInputAfterTrimming() {
        assertThrows(IllegalArgumentException::class.java) {
            QuantityAmount.parseMilliUnits(" \\t\\n ")
        }
    }

    @Test
    fun rejectsMalformedNumericInput() {
        assertThrows(NumberFormatException::class.java) {
            QuantityAmount.parseMilliUnits("1.2.3")
        }
    }

    @Test
    fun rejectsNegativeZeroAndNegativeQuantities() {
        assertThrows(IllegalArgumentException::class.java) {
            QuantityAmount.parseMilliUnits("-0")
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuantityAmount.parseMilliUnits("-0.001")
        }
    }

    @Test
    fun acceptsExcessTrailingZerosWhenValueFitsPrecision() {
        assertEquals(1_230L, QuantityAmount.parseMilliUnits("1.23000"))
    }

    @Test
    fun rejectsNonZeroPrecisionBeyondMilliUnits() {
        assertThrows(ArithmeticException::class.java) {
            QuantityAmount.parseMilliUnits("1.0001")
        }
    }

    @Test
    fun acceptsLargestLongValueWithoutOverflow() {
        assertEquals(Long.MAX_VALUE, QuantityAmount.parseMilliUnits("9223372036854775.807"))
    }

    @Test
    fun rejectsQuantityJustBeyondLongRange() {
        assertThrows(ArithmeticException::class.java) {
            QuantityAmount.parseMilliUnits("9223372036854775.808")
        }
    }

    @Test
    fun formatsZeroAsPlainDecimal() {
        assertEquals("0", QuantityAmount.formatMilliUnits(0L))
    }

    @Test
    fun formatsLargestLongValueWithoutScientificNotation() {
        assertEquals("9223372036854775.807", QuantityAmount.formatMilliUnits(Long.MAX_VALUE))
    }
}
