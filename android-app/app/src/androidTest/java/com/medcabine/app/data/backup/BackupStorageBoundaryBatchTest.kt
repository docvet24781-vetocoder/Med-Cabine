package com.medcabine.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupStorageBoundaryBatchTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun dir(prefix: String) = File(context.noBackupFilesDir, "$prefix-${UUID.randomUUID()}").apply { check(mkdirs()) }
    private fun record(phase: RestoreJournalPhase = RestoreJournalPhase.PREPARED) = RestoreJournalRecord(
        operationId="123e4567-e89b-42d3-a456-426614174000", phase=phase, createdAtEpochMillis=1_800_000_000_000L,
        stagedDatabaseName="med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db",
        rollbackDatabaseName="med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db"
    )
    private fun hashBody(body: String): ByteArray {
        val bytes=body.toByteArray(Charsets.UTF_8)
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        return bytes + "sha256=$hash\n".toByteArray(Charsets.UTF_8)
    }
    private fun journalFailure(body: String, expected: Class<out Throwable>) {
        val d=dir("journal-case")
        try { File(d,RestoreJournalStore.JOURNAL_FILE_NAME).writeBytes(hashBody(body)); assertThrows(expected){RestoreJournalStore(d).read()} }
        finally { d.deleteRecursively() }
    }
    private fun rawJournalFailure(bytes: ByteArray) {
        val d=dir("journal-raw")
        try { File(d,RestoreJournalStore.JOURNAL_FILE_NAME).writeBytes(bytes); assertThrows(IOException::class.java){RestoreJournalStore(d).read()} }
        finally { d.deleteRecursively() }
    }
    private fun journalBody() = record().encode()
    private fun ledgerFixture(): Triple<File,String,DatabaseFileMoveLedger> {
        val d=dir("ledger-case"); val id=UUID.randomUUID().toString()
        File(d,"med-cabine.db").writeBytes(byteArrayOf(1,3,5))
        val snapshot=DatabaseFileSet.inDirectory(d,"med-cabine.db").inspect()
        val ledger=DatabaseFileMoveLedger.fromSnapshot(id,"med-cabine.db","rollback-$id.db",snapshot)
        return Triple(d,id,ledger)
    }
    private fun ledgerBody(x: DatabaseFileMoveLedger) =
        String(DatabaseFileMoveLedgerCodec.encode(x),Charsets.UTF_8).substringBeforeLast("sha256=")
    private fun writeLedgerBody(d: File,id: String,body: String) = File(d,DatabaseFileMoveLedgerStore.fileName(id)).writeBytes(hashBody(body))
    private fun ledgerFailure(body: String, expected: Class<out Throwable>) {
        val (d,id,x)=ledgerFixture()
        try { writeLedgerBody(d,id,body); assertThrows(expected){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} }
        finally { d.deleteRecursively() }
    }
    private fun rawLedgerFailure(bytes: ByteArray) {
        val (d,id,_)=ledgerFixture()
        try { File(d,DatabaseFileMoveLedgerStore.fileName(id)).writeBytes(bytes); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} }
        finally { d.deleteRecursively() }
    }

    // 25 independent restore-journal storage and decoding cases.
    @Test fun journalRejectsEmptyCommittedFile() = rawJournalFailure(byteArrayOf())
    @Test fun journalRejectsOversizedCommittedFile() = rawJournalFailure(ByteArray(RestoreJournalStore.MAX_JOURNAL_BYTES+1))
    @Test fun journalRejectsMalformedUtf8() = rawJournalFailure(byteArrayOf(0xC3.toByte(),0x28))
    @Test fun journalRejectsMissingChecksum() = rawJournalFailure(journalBody().toByteArray())
    @Test fun journalRejectsMalformedChecksumTrailer() = rawJournalFailure((journalBody()+"sha256=bad\n").toByteArray())
    @Test fun journalRejectsUppercaseChecksumEncoding() {
        val d=dir("journal-uppercase")
        try {
            val b=journalBody(); val h=java.security.MessageDigest.getInstance("SHA-256").digest(b.toByteArray()).joinToString(""){"%02X".format(it)}
            File(d,RestoreJournalStore.JOURNAL_FILE_NAME).writeText(b+"sha256=$h\n")
            assertThrows(IOException::class.java){RestoreJournalStore(d).read()}
        } finally { d.deleteRecursively() }
    }
    @Test fun journalRejectsDirectoryAtCommittedPath() {
        val d=dir("journal-directory")
        try { assertTrue(File(d,RestoreJournalStore.JOURNAL_FILE_NAME).mkdir()); assertThrows(IOException::class.java){RestoreJournalStore(d).read()} }
        finally { d.deleteRecursively() }
    }
    @Test fun journalRejectsSymbolicLinkAtCommittedPath() {
        val d=dir("journal-link")
        try { val target=File(d,"target").apply{writeText("safe")}; java.nio.file.Files.createSymbolicLink(File(d,RestoreJournalStore.JOURNAL_FILE_NAME).toPath(),target.toPath()); assertThrows(IOException::class.java){RestoreJournalStore(d).read()}; assertEquals("safe",target.readText()) }
        finally { d.deleteRecursively() }
    }
    @Test fun journalRejectsDuplicatePropertyWithValidChecksum() = journalFailure(journalBody()+"phase=PREPARED\n",IllegalArgumentException::class.java)
    @Test fun journalRejectsUnknownPropertyWithValidChecksum() = journalFailure(journalBody()+"unexpected=value\n",IllegalArgumentException::class.java)
    @Test fun journalRejectsMalformedPropertyLineWithValidChecksum() = journalFailure(journalBody()+"malformed-line\n",IllegalArgumentException::class.java)
    @Test fun journalRejectsBlankRequiredValueWithValidChecksum() = journalFailure(journalBody().replace("phase=PREPARED","phase="),IllegalArgumentException::class.java)
    @Test fun journalRejectsUnsupportedVersionWithValidChecksum() = journalFailure(journalBody().replace("formatVersion=3","formatVersion=99"),IllegalArgumentException::class.java)
    @Test fun journalRejectsUnknownPhaseWithValidChecksum() = journalFailure(journalBody().replace("phase=PREPARED","phase=UNKNOWN"),IllegalArgumentException::class.java)
    @Test fun journalRejectsZeroTimestampWithValidChecksum() = journalFailure(journalBody().replace("createdAtEpochMillis=1800000000000","createdAtEpochMillis=0"),IllegalArgumentException::class.java)
    @Test fun journalRejectsNegativeTimestampWithValidChecksum() = journalFailure(journalBody().replace("createdAtEpochMillis=1800000000000","createdAtEpochMillis=-1"),IllegalArgumentException::class.java)
    @Test fun journalRejectsInvalidOperationIdWithValidChecksum() = journalFailure(journalBody().replace("123e4567-e89b-42d3-a456-426614174000","bad-id"),IllegalArgumentException::class.java)
    @Test fun journalRejectsForeignStagedDatabaseName() = journalFailure(journalBody().replace("med-cabine-restore-123e4567-e89b-42d3-a456-426614174000.db","foreign.db"),IllegalArgumentException::class.java)
    @Test fun journalRejectsForeignRollbackDatabaseName() = journalFailure(journalBody().replace("med-cabine-rollback-123e4567-e89b-42d3-a456-426614174000.db","foreign.db"),IllegalArgumentException::class.java)
    @Test fun journalReadsVersionOneAndDerivesMoveIds() {
        val r=record(); val b=listOf("formatVersion=1","operationId=${r.operationId}","phase=PREPARED","createdAtEpochMillis=${r.createdAtEpochMillis}","stagedDatabaseName=${r.stagedDatabaseName}","rollbackDatabaseName=${r.rollbackDatabaseName}","").joinToString("\n")
        val d=dir("journal-v1")
        try { File(d,RestoreJournalStore.JOURNAL_FILE_NAME).writeBytes(hashBody(b)); assertEquals(r.originalMoveOperationId,RestoreJournalStore(d).read()!!.originalMoveOperationId) }
        finally { d.deleteRecursively() }
    }
    @Test fun journalReadsVersionTwoAndDerivesNewMoveIds() {
        val r=record(); val b=listOf("formatVersion=2","operationId=${r.operationId}","phase=PREPARED","createdAtEpochMillis=${r.createdAtEpochMillis}","stagedDatabaseName=${r.stagedDatabaseName}","rollbackDatabaseName=${r.rollbackDatabaseName}","originalMoveOperationId=${r.originalMoveOperationId}","installMoveOperationId=${r.installMoveOperationId}","").joinToString("\n")
        val d=dir("journal-v2")
        try { File(d,RestoreJournalStore.JOURNAL_FILE_NAME).writeBytes(hashBody(b)); assertEquals(r.failedInstallMoveOperationId,RestoreJournalStore(d).read()!!.failedInstallMoveOperationId) }
        finally { d.deleteRecursively() }
    }
    @Test fun journalWriteFailureBeforeTempWriteLeavesNoArtifacts() {
        val d=dir("journal-before-write")
        try { val s=RestoreJournalStore(d,RestoreJournalFaultInjector{if(it==RestoreJournalWriteCheckpoint.BEFORE_TEMPORARY_WRITE) throw IOException("injected")}); assertThrows(DurablePersistenceWriteException::class.java){s.write(record())}; assertFalse(File(d,RestoreJournalStore.JOURNAL_FILE_NAME).exists()); assertFalse(File(d,RestoreJournalStore.TEMPORARY_FILE_NAME).exists()) }
        finally { d.deleteRecursively() }
    }
    @Test fun journalTemporaryDirectoryBlocksReplacementAndPreservesOldRecord() {
        val d=dir("journal-temp-dir"); val r=record()
        try { val s=RestoreJournalStore(d); s.write(r); assertTrue(File(d,RestoreJournalStore.TEMPORARY_FILE_NAME).mkdir()); assertThrows(IOException::class.java){s.write(r.transitionTo(RestoreJournalPhase.ORIGINAL_MOVED))}; assertEquals(r,s.read()) }
        finally { d.deleteRecursively() }
    }
    @Test fun journalTemporarySymlinkCannotRedirectWrite() {
        val d=dir("journal-temp-link")
        try { val target=File(d,"target").apply{writeText("safe")}; java.nio.file.Files.createSymbolicLink(File(d,RestoreJournalStore.TEMPORARY_FILE_NAME).toPath(),target.toPath()); assertThrows(IOException::class.java){RestoreJournalStore(d).write(record())}; assertEquals("safe",target.readText()) }
        finally { d.deleteRecursively() }
    }
    @Test fun journalCanRetireRolledBackTerminalRecord() {
        val d=dir("journal-retire"); val r=record(RestoreJournalPhase.ROLLED_BACK)
        try { val s=RestoreJournalStore(d); s.write(r); s.clearTerminal(r); assertNull(s.read()) }
        finally { d.deleteRecursively() }
    }

    // 25 independent database-move-ledger storage and decoding cases.
    @Test fun ledgerRejectsEmptyCommittedFile() = rawLedgerFailure(byteArrayOf())
    @Test fun ledgerRejectsOversizedCommittedFile() = rawLedgerFailure(ByteArray(DatabaseFileMoveLedgerCodec.MAX_BYTES+1))
    @Test fun ledgerRejectsMalformedUtf8() = rawLedgerFailure(byteArrayOf(0xC3.toByte(),0x28))
    @Test fun ledgerRejectsMissingChecksum() { val (d,id,x)=ledgerFixture(); try { File(d,DatabaseFileMoveLedgerStore.fileName(id)).writeText(ledgerBody(x)); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsMalformedChecksum() { val (d,id,x)=ledgerFixture(); try { File(d,DatabaseFileMoveLedgerStore.fileName(id)).writeText(ledgerBody(x)+"sha256=bad\n"); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsUppercaseChecksum() {
        val (d,id,x)=ledgerFixture()
        try { val b=ledgerBody(x); val h=java.security.MessageDigest.getInstance("SHA-256").digest(b.toByteArray()).joinToString(""){"%02X".format(it)}; File(d,DatabaseFileMoveLedgerStore.fileName(id)).writeText(b+"sha256=$h\n"); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} }
        finally { d.deleteRecursively() }
    }
    @Test fun ledgerRejectsDirectoryAtCommittedPath() { val (d,id,_)=ledgerFixture(); try { assertTrue(File(d,DatabaseFileMoveLedgerStore.fileName(id)).mkdir()); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsSymbolicLinkAtCommittedPath() { val (d,id,_)=ledgerFixture(); try { val t=File(d,"target").apply{writeText("safe")}; java.nio.file.Files.createSymbolicLink(File(d,DatabaseFileMoveLedgerStore.fileName(id)).toPath(),t.toPath()); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()}; assertEquals("safe",t.readText()) } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsDuplicateProperty() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x)+"operationId=$id\n"); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsUnknownProperty() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x)+"unknown=x\n"); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsMalformedPropertyLine() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x)+"bad-line\n"); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsMissingRequiredProperty() { val (d,id,x)=ledgerFixture(); try { val b=ledgerBody(x).lineSequence().filterNot{it.startsWith("destinationDatabaseName=")}.joinToString("\n",postfix="\n"); writeLedgerBody(d,id,b); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsBlankEntriesProperty() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x).replace(Regex("entries=.*"),"entries=\n")); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsUnsupportedFormatVersion() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x).replace("formatVersion=1","formatVersion=9")); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsMalformedEntrySyntax() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x).replace(Regex("entries=.*"),"entries=DATABASE\n")); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsUnknownMemberName() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x).replace("DATABASE:PENDING","BOGUS:PENDING")); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsUnknownMemberStatus() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x).replace("DATABASE:PENDING","DATABASE:BOGUS")); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsDuplicateMemberEntry() { val (d,id,x)=ledgerFixture(); try { writeLedgerBody(d,id,ledgerBody(x).replace("entries=DATABASE:PENDING,","entries=DATABASE:PENDING,DATABASE:PENDING,")); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()} } finally { d.deleteRecursively() } }
    @Test fun ledgerTemporaryDirectoryBlocksUpdateAndKeepsPreviousValue() { val (d,id,x)=ledgerFixture(); try { val s=DatabaseFileMoveLedgerStore(d,id,directorySync={}); s.write(x); assertTrue(File(d,DatabaseFileMoveLedgerStore.temporaryFileName(id)).mkdir()); assertThrows(IOException::class.java){s.write(x.beginMove(DatabaseFileSet.Member.DATABASE))}; assertTrue(File(d,DatabaseFileMoveLedgerStore.temporaryFileName(id)).deleteRecursively()); assertEquals(x,s.read()) } finally { d.deleteRecursively() } }
    @Test fun ledgerTemporarySymlinkCannotRedirectWrite() { val (d,id,x)=ledgerFixture(); try { val t=File(d,"target").apply{writeText("safe")}; java.nio.file.Files.createSymbolicLink(File(d,DatabaseFileMoveLedgerStore.temporaryFileName(id)).toPath(),t.toPath()); assertThrows(IOException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).write(x)}; assertEquals("safe",t.readText()) } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsDirectoryRemovedAfterConstruction() { val (d,id,x)=ledgerFixture(); try { val s=DatabaseFileMoveLedgerStore(d,id,directorySync={}); assertTrue(d.deleteRecursively()); assertThrows(IOException::class.java){s.write(x)} } finally { d.deleteRecursively() } }
    @Test fun ledgerRejectsDirectoryReplacedByRegularFile() { val (d,id,x)=ledgerFixture(); try { assertTrue(d.deleteRecursively()); d.writeText("not a directory"); assertThrows(IllegalArgumentException::class.java){DatabaseFileMoveLedgerStore(d,id,directorySync={}).write(x)} } finally { d.deleteRecursively() } }
    @Test fun ledgerPersistsSequentialIntentAndMovedStatesAcrossInstances() { val (d,id,x)=ledgerFixture(); try { val intent=x.beginMove(DatabaseFileSet.Member.DATABASE); DatabaseFileMoveLedgerStore(d,id,directorySync={}).write(intent); val moved=intent.markMoved(DatabaseFileSet.Member.DATABASE); DatabaseFileMoveLedgerStore(d,id,directorySync={}).write(moved); assertEquals(moved,DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()) } finally { d.deleteRecursively() } }
    @Test fun ledgerWriteFailureBeforeTempCreationLeavesNoFiles() { val (d,id,x)=ledgerFixture(); try { val s=DatabaseFileMoveLedgerStore(d,id,DatabaseFileMoveLedgerStoreFaultInjector{if(it==DatabaseFileMoveLedgerStoreCheckpoint.BEFORE_TEMPORARY_WRITE) throw IOException("fault")},directorySync={}); assertThrows(DurablePersistenceWriteException::class.java){s.write(x)}; assertFalse(File(d,DatabaseFileMoveLedgerStore.fileName(id)).exists()); assertFalse(File(d,DatabaseFileMoveLedgerStore.temporaryFileName(id)).exists()) } finally { d.deleteRecursively() } }
    @Test fun ledgerDirectorySyncFailureReportsUnconfirmedDurabilityAndReadableCommit() { val (d,id,x)=ledgerFixture(); try { val s=DatabaseFileMoveLedgerStore(d,id,directorySync={throw IOException("sync fault")}); val e=assertThrows(DurablePersistenceWriteException::class.java){s.write(x)}; assertFalse(e.durabilityConfirmed); assertEquals(x,DatabaseFileMoveLedgerStore(d,id,directorySync={}).read()) } finally { d.deleteRecursively() } }
}
