package com.medcabine.app.data

object ProductCodePolicy {
    const val MAX_CODE_LENGTH = 2048

    val supportedFormats = setOf(
        "EAN_8", "EAN_13", "UPC_A", "UPC_E", "CODE_128",
        "CODE_39", "ITF", "CODABAR", "QR_CODE", "DATA_MATRIX",
        "PDF_417", "AZTEC", "UNKNOWN"
    )

    fun normalizeValue(rawValue: String): String {
        val value = rawValue.trim()
        require(value.isNotEmpty()) { "Product code cannot be blank." }
        require(value.length <= MAX_CODE_LENGTH) { "Product code is too long." }
        return value
    }

    fun normalizeFormat(rawFormat: String): String {
        val format = rawFormat.trim().uppercase()
        require(format in supportedFormats) { "Unsupported product code format." }
        return format
    }
}
