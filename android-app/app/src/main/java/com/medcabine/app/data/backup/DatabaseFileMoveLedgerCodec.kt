package com.medcabine.app.data.backup

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Strict, versioned representation of one per-member move ledger.
 * The checksum detects accidental corruption; it is not an authenticity mechanism.
 */
internal object DatabaseFileMoveLedgerCodec {
    private const val FORMAT_VERSION = 1
    private val REQUIRED_KEYS = setOf(
        "formatVersion",
        "operationId",
        "sourceDatabaseName",
        "destinationDatabaseName",
        "entries"
    )

    fun encode(ledger: DatabaseFileMoveLedger): ByteArray {
        val body = listOf(
            "formatVersion=$FORMAT_VERSION",
            "operationId=${ledger.operationId}",
            "sourceDatabaseName=${ledger.sourceDatabaseName}",
            "destinationDatabaseName=${ledger.destinationDatabaseName}",
            "entries=" + ledger.entries.joinToString(",") { "${it.member.name}:${it.status.name}" }
        ).joinToString("\n", postfix = "\n")
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val checksum = sha256(bytes)
        return bytes + "sha256=$checksum\n".toByteArray(StandardCharsets.UTF_8)
    }

    @Throws(IOException::class, IllegalArgumentException::class)
    fun decode(bytes: ByteArray): DatabaseFileMoveLedger {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) throw IOException("Move ledger size is invalid.")
        val decoded = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (failure: Exception) {
            throw IOException("Move ledger is not valid UTF-8.", failure)
        }
        val marker = "\nsha256="
        val markerIndex = decoded.lastIndexOf(marker)
        if (markerIndex < 0 || !decoded.endsWith("\n")) throw IOException("Move ledger checksum is missing.")
        val body = decoded.substring(0, markerIndex + 1)
        val checksum = decoded.substring(markerIndex + marker.length).removeSuffix("\n")
        if (!CHECKSUM.matches(checksum) ||
            !constantTimeEquals(checksum, sha256(body.toByteArray(StandardCharsets.UTF_8)))
        ) throw IOException("Move ledger checksum does not match.")

        val values = linkedMapOf<String, String>()
        for (line in body.lineSequence()) {
            if (line.isEmpty()) continue
            val separator = line.indexOf('=')
            if (separator <= 0) throw IOException("Move ledger contains a malformed property.")
            val key = line.substring(0, separator)
            val value = line.substring(separator + 1)
            if (key !in REQUIRED_KEYS || values.put(key, value) != null) {
                throw IOException("Move ledger contains an unknown or duplicate property.")
            }
        }
        if (values.keys != REQUIRED_KEYS || values.values.any(String::isBlank)) {
            throw IOException("Move ledger is incomplete.")
        }
        if (values.getValue("formatVersion").toIntOrNull() != FORMAT_VERSION) {
            throw IOException("Move ledger format version is unsupported.")
        }
        val entries = values.getValue("entries").split(',').map { encoded ->
            val parts = encoded.split(':')
            if (parts.size != 2) throw IOException("Move ledger entry is malformed.")
            val member = runCatching { DatabaseFileSet.Member.valueOf(parts[0]) }
                .getOrElse { throw IOException("Move ledger member is unknown.", it) }
            val status = runCatching { DatabaseFileMoveLedger.Status.valueOf(parts[1]) }
                .getOrElse { throw IOException("Move ledger status is unknown.", it) }
            DatabaseFileMoveLedger.Entry(member, status)
        }
        return try {
            DatabaseFileMoveLedger(
                operationId = values.getValue("operationId"),
                sourceDatabaseName = values.getValue("sourceDatabaseName"),
                destinationDatabaseName = values.getValue("destinationDatabaseName"),
                entries = entries
            )
        } catch (failure: IllegalArgumentException) {
            throw IOException("Move ledger violates its invariants.", failure)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte) }

    private fun constantTimeEquals(left: String, right: String): Boolean {
        if (left.length != right.length) return false
        var difference = 0
        for (index in left.indices) difference = difference or (left[index].code xor right[index].code)
        return difference == 0
    }

    private val CHECKSUM = Regex("^[0-9a-f]{64}$")
    const val MAX_BYTES = 8 * 1024
}
