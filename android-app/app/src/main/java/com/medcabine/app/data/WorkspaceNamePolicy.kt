package com.medcabine.app.data

object WorkspaceNamePolicy {
    const val MAX_LENGTH = 60

    fun normalize(rawName: String): String {
        val normalized = rawName.trim()
        require(normalized.isNotEmpty()) { "Workspace name cannot be empty." }
        require(normalized.length <= MAX_LENGTH) { "Workspace name is too long." }
        return normalized
    }
}
