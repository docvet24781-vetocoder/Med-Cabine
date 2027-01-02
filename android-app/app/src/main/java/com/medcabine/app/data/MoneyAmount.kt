package com.medcabine.app.data

import java.math.BigDecimal
import java.math.RoundingMode

object MoneyAmount {
    fun parseMinorUnits(input: String, fractionDigits: Int = 2): Long {
        require(fractionDigits in 0..4) { "Unsupported currency precision." }
        val normalized = input.trim().replace(',', '.')
        require(normalized.isNotEmpty()) { "Amount is required." }
        val amount = BigDecimal(normalized)
        require(amount.signum() >= 0) { "Amount cannot be negative." }
        return amount
            .movePointRight(fractionDigits)
            .setScale(0, RoundingMode.UNNECESSARY)
            .longValueExact()
    }

    fun formatMinorUnits(amountMinor: Long, fractionDigits: Int = 2): String {
        require(amountMinor >= 0) { "Amount cannot be negative." }
        return BigDecimal.valueOf(amountMinor, fractionDigits).toPlainString()
    }
}
