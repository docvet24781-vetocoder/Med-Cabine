package com.medcabine.app.data.backup

import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DatabaseFileMoveLedgerCodecTest {
    private fun ledger() = DatabaseFileMoveLedger(
        operationId = UUID.fromString("123e4567-e89b-42d3-a456-426614174000").toString(),
        sourceDatabaseName = "med-cabine.db",
        destinationDatabaseName = "med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db",
        entries = DatabaseFileSet.Member.entries.map { member ->
            DatabaseFileMoveLedger.Entry(
                member,
                if (member == DatabaseFileSet.Member.DATABASE) {
                    DatabaseFileMoveLedger.Status.PENDING
                } else {
                    DatabaseFileMoveLedger.Status.ABSENT
                }
            )
        }
    )

    @Test
    fun roundTripsAllMemberStatesInStableOrder(): Unit {
        val original = ledger()
            .beginMove(DatabaseFileSet.Member.DATABASE)
            .markMoved(DatabaseFileSet.Member.DATABASE)
        assertEquals(original, DatabaseFileMoveLedgerCodec.decode(DatabaseFileMoveLedgerCodec.encode(original)))
    }

    @Test
    fun rejectsChecksumTampering(): Unit {
        val encoded = DatabaseFileMoveLedgerCodec.encode(ledger()).toString(Charsets.UTF_8)
            .replace("status=", "status=")
            .replace("DATABASE:PENDING", "DATABASE:MOVED")
            .toByteArray(Charsets.UTF_8)
        assertThrows(IOException::class.java) { DatabaseFileMoveLedgerCodec.decode(encoded) }
    }

    @Test
    fun rejectsMalformedUtf8(): Unit {
        assertThrows(IOException::class.java) {
            DatabaseFileMoveLedgerCodec.decode(byteArrayOf(0xc3.toByte(), 0x28))
        }
    }

    @Test
    fun rejectsEmptyAndOversizedPayloads(): Unit {
        assertThrows(IOException::class.java) { DatabaseFileMoveLedgerCodec.decode(byteArrayOf()) }
        assertThrows(IOException::class.java) {
            DatabaseFileMoveLedgerCodec.decode(ByteArray(DatabaseFileMoveLedgerCodec.MAX_BYTES + 1))
        }
    }
}
