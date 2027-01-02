package com.medcabine.app.data

object ProductNamePolicy {
    const val MAX_LENGTH = 100

    fun normalize(rawName: String): String {
        val value = rawName.trim().replace(Regex("\\s+"), " ")
        require(value.isNotEmpty()) { "Product name cannot be empty." }
        require(value.length <= MAX_LENGTH) { "Product name is too long." }
        return value
    }

    fun normalizeCode(rawCode: String?): String? =
        rawCode?.trim()?.takeIf { it.isNotEmpty() }?.uppercase()
}
