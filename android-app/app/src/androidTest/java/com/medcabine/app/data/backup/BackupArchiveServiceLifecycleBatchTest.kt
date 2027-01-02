package com.medcabine.app.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.readString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Independent lifecycle regressions for Room-backed archive creation.
 *
 * These exercise cancellation on both sides of the Room writer-lease boundary,
 * concurrent snapshot ownership, and argument rejection before any database work.
 */
@RunWith(AndroidJUnit4::class)
class BackupArchiveServiceLifecycleBatchTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun invalidTimestampIsRejectedBeforeSnapshotOrOperationLease() = runBlocking {
        val database = openDatabase("archive-invalid-time")
        val directory = context.getDatabasePath(databaseNames.last()).parentFile!!
        val before = snapshotFiles(directory)
        var snapshotHookCalled = false
        val gate = DatabaseOperationGate(1L)
        val snapshotter = RoomOwnedSqliteSnapshotter(database, context).apply {
            beforeWriterConnectionForTest = { snapshotHookCalled = true }
        }
        val service = BackupArchiveService(snapshotter, gate, 7, "1.0.0")

        try {
            val thrown = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                runBlocking { service.writeArchive(ByteArrayOutputStream(), 0L) }
            }
            assertTrue(thrown.message.orEmpty().contains("timestamp"))
            assertFalse(snapshotHookCalled)
            assertEquals(before, snapshotFiles(directory))
            assertEquals(0, gate.snapshot().activeOperations)
            assertEquals(0, gate.snapshot().activeLeases)
        } finally {
            database.close()
        }
    }

    @Test
    fun cancellationAfterWriterLeaseReleaseDeletesSnapshotAndPreservesLiveDatabase() = runBlocking {
        val database = openDatabase("archive-cancel-after-lease")
        val directory = context.getDatabasePath(databaseNames.last()).parentFile!!
        val before = snapshotFiles(directory)
        val gate = DatabaseOperationGate(1L)
        val snapshotter = RoomOwnedSqliteSnapshotter(database, context).apply {
            afterWriterConnectionForTest = { throw CancellationException("Injected post-lease cancellation.") }
        }
        val service = BackupArchiveService(snapshotter, gate, 7, "1.0.0")
        val destination = CloseTrackingOutputStream()

        try {
            val thrown = org.junit.Assert.assertThrows(CancellationException::class.java) {
                runBlocking {
                    service.writeArchive(destination, 1_800_000_000_000L)
                    Unit
                }
            }
            assertTrue(thrown.message.orEmpty().contains("post-lease"))
            assertFalse(destination.wasClosed)
            assertEquals(before, snapshotFiles(directory))
            assertEquals(0, gate.snapshot().activeOperations)
            assertEquals(0, gate.snapshot().activeLeases)
            assertEquals("ok", database.readString("PRAGMA integrity_check"))
        } finally {
            database.close()
        }
    }

    @Test
    fun cancellationWhileWriterLeaseIsHeldReleasesLeaseAndDeletesPartialSnapshot() = runBlocking {
        val database = openDatabase("archive-cancel-inside-lease")
        val directory = context.getDatabasePath(databaseNames.last()).parentFile!!
        val before = snapshotFiles(directory)
        val gate = DatabaseOperationGate(1L)
        val writerEntered = CompletableDeferred<Unit>()
        val holdWriter = CompletableDeferred<Unit>()
        val snapshotter = RoomOwnedSqliteSnapshotter(database, context).apply {
            afterVacuumIntoForTest = {
                writerEntered.complete(Unit)
                holdWriter.await()
            }
        }
        val service = BackupArchiveService(snapshotter, gate, 7, "1.0.0")

        try {
            val export = async {
                service.writeArchive(CloseTrackingOutputStream(), 1_800_000_000_000L)
            }
            withTimeout(5_000) { writerEntered.await() }
            assertEquals(1, gate.snapshot().activeOperations)
            assertEquals(1, gate.snapshot().activeLeases)

            // Request cancellation while the writer lease is still held, then release
            // the suspended hook so Room can unwind its connection scope deterministically.
            // Joining before releasing this barrier can deadlock the test on some Room drivers.
            export.cancel()
            holdWriter.complete(Unit)
            withTimeout(5_000) { export.join() }
            assertTrue(export.isCancelled)
            assertEquals(0, gate.snapshot().activeOperations)
            assertEquals(0, gate.snapshot().activeLeases)
            assertEquals(before, snapshotFiles(directory))
            assertEquals("ok", database.readString("PRAGMA integrity_check"))
        } finally {
            holdWriter.complete(Unit)
            database.close()
        }
    }

    @Test
    fun concurrentExportsOwnIndependentSnapshotsAndBothArchivesRemainValid() = runBlocking {
        val database = openDatabase("archive-concurrent")
        val directory = context.getDatabasePath(databaseNames.last()).parentFile!!
        val before = snapshotFiles(directory)
        val gate = DatabaseOperationGate(1L)
        val entered = AtomicInteger(0)
        val bothSnapshotsReady = CompletableDeferred<Unit>()
        val releaseArchives = CompletableDeferred<Unit>()
        val snapshotter = RoomOwnedSqliteSnapshotter(database, context).apply {
            afterWriterConnectionForTest = {
                if (entered.incrementAndGet() == 2) bothSnapshotsReady.complete(Unit)
                releaseArchives.await()
            }
        }
        val service = BackupArchiveService(snapshotter, gate, 7, "1.0.0")
        val first = CloseTrackingOutputStream()
        val second = CloseTrackingOutputStream()
        val firstStage = File(context.cacheDir, "archive-concurrent-first-${UUID.randomUUID()}")
        val secondStage = File(context.cacheDir, "archive-concurrent-second-${UUID.randomUUID()}")

        try {
            val firstExport = async { service.writeArchive(first, 1_800_000_000_000L) }
            val secondExport = async { service.writeArchive(second, 1_800_000_000_001L) }

            withTimeout(10_000) { bothSnapshotsReady.await() }
            assertEquals(2, snapshotFiles(directory).size - before.size)
            // Both exports still own operation leases while snapshot validation is in progress.
            // The gate releases these only after createSnapshot() returns to the service.
            assertEquals(2, gate.snapshot().activeOperations)
            assertEquals(2, gate.snapshot().activeLeases)

            releaseArchives.complete(Unit)
            val firstMetadata = firstExport.await()
            val secondMetadata = secondExport.await()
            assertEquals(0, gate.snapshot().activeOperations)
            assertEquals(0, gate.snapshot().activeLeases)

            assertFalse(first.wasClosed)
            assertFalse(second.wasClosed)
            assertTrue(first.size() > 0)
            assertTrue(second.size() > 0)
            val firstValidated = BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(first.toByteArray()), firstStage, 7
            )
            val secondValidated = BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(second.toByteArray()), secondStage, 7
            )
            assertEquals(firstMetadata, firstValidated.metadata)
            assertTrue(firstValidated.databaseFile.isFile)
            assertEquals(secondMetadata, secondValidated.metadata)
            assertTrue(secondValidated.databaseFile.isFile)
            assertEquals(before, snapshotFiles(directory))
        } finally {
            releaseArchives.complete(Unit)
            firstStage.deleteRecursively()
            secondStage.deleteRecursively()
            database.close()
        }
    }

    private fun openDatabase(prefix: String): com.medcabine.app.data.local.MedCabineDatabase {
        val name = "$prefix-${UUID.randomUUID()}.db".also(databaseNames::add)
        return MedCabineDatabaseFactory.create(context, name)
    }

    private fun snapshotFiles(directory: File): Set<String> =
        directory.listFiles().orEmpty()
            .filter { it.name.startsWith("med-cabine-snapshot-") }
            .map { it.name }
            .toSet()

    private class CloseTrackingOutputStream : ByteArrayOutputStream() {
        var wasClosed = false
            private set

        override fun close() {
            wasClosed = true
            super.close()
        }
    }
}
