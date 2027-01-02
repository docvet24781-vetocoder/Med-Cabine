package com.medcabine.app.data

import java.math.BigDecimal
import java.math.RoundingMode

object QuantityAmount {
    fun parseMilliUnits(input: String): Long {
        val normalized = input.trim().replace(',', '.')
        require(normalized.isNotEmpty()) { "Quantity is required." }
        val quantity = BigDecimal(normalized)
        require(quantity.signum() > 0) { "Quantity must be greater than zero." }
        return quantity
            .movePointRight(3)
            .setScale(0, RoundingMode.UNNECESSARY)
            .longValueExact()
    }

    fun formatMilliUnits(quantityMilli: Long): String {
        require(quantityMilli >= 0) { "Quantity cannot be negative." }
        return BigDecimal.valueOf(quantityMilli, 3).stripTrailingZeros().toPlainString()
    }
}
