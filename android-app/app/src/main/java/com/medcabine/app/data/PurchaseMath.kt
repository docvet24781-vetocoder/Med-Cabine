package com.medcabine.app.data

import java.math.BigDecimal
import java.math.RoundingMode

object PurchaseMath {
    fun calculateLineTotal(quantityMilli: Long, unitPriceMinor: Long): Long {
        require(quantityMilli > 0) { "Quantity must be greater than zero." }
        require(unitPriceMinor >= 0) { "Unit price cannot be negative." }
        return BigDecimal.valueOf(quantityMilli)
            .multiply(BigDecimal.valueOf(unitPriceMinor))
            .divide(BigDecimal.valueOf(1_000L), 0, RoundingMode.HALF_UP)
            .longValueExact()
    }
}
