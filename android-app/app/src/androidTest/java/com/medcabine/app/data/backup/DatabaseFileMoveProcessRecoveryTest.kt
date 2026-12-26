package com.medcabine.app.data.backup

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseFileMoveProcessRecoveryTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext
        get() = instrumentation.targetContext

    @Test
    fun appComponentsRemainInOneProductionProcess(): Unit {
        val packageName = targetContext.packageName
        val info = targetContext.packageManager.getPackageInfo(
            packageName,
            PackageManager.GET_ACTIVITIES or
                PackageManager.GET_SERVICES or
                PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS
        )

        assertEquals(packageName, targetContext.applicationInfo.processName)
        info.activities.orEmpty().forEach { assertEquals(packageName, it.processName) }
        info.services.orEmpty()
            .filterNot { it.name == MoveRecoveryProbeService::class.java.name }
            .forEach { assertEquals(packageName, it.processName) }
        assertEquals(
            "$packageName:move_recovery_probe",
            info.services.orEmpty().single {
                it.name == MoveRecoveryProbeService::class.java.name
            }.processName
        )
        info.receivers.orEmpty().forEach { assertEquals(packageName, it.processName) }
        info.providers.orEmpty().forEach { assertEquals(packageName, it.processName) }
    }

    @Test
    fun freshProcessRecoversAfterDeathAtEveryDatabaseMemberBoundary(): Unit {
        val packageName = targetContext.packageName
        DatabaseFileSet.Member.entries.forEachIndexed { crashAt, interruptedMember ->
            val operationId = UUID.randomUUID().toString()
            val directory = File(
                targetContext.noBackupFilesDir,
                "move-recovery-probe-$operationId"
            )
            val intent = Intent(targetContext, MoveRecoveryProbeService::class.java)
                .putExtra(MoveRecoveryProbeService.EXTRA_OPERATION_ID, operationId)
                .putExtra(MoveRecoveryProbeService.EXTRA_CRASH_AFTER_MEMBER, crashAt)
                .putExtra(MoveRecoveryProbeService.EXTRA_INSTRUMENTATION_PID, Process.myPid())

            try {
                targetContext.startService(
                    Intent(intent).setAction(MoveRecoveryProbeService.ACTION_MOVE_AND_CRASH)
                )
                val pidFile = File(directory, MoveRecoveryProbeService.PID_FILE)
                awaitCondition("probe process did not publish a complete PID at $interruptedMember") {
                    pidFile.isFile && pidFile.readText().trim().toIntOrNull() != null
                }
                val probePid = pidFile.readText().trim().toIntOrNull()
                    ?: throw AssertionError("probe PID file was published without a complete integer at $interruptedMember")
                assertTrue("probe PID must be valid", probePid > 0)
                assertTrue(
                    "crash probe must run outside the instrumentation process",
                    probePid != Process.myPid()
                )
                val activityManager = targetContext.getSystemService(ActivityManager::class.java)
                assertTrue(
                    "probe process did not terminate after injected process death at $interruptedMember",
                    awaitCondition("probe process remained alive") {
                        activityManager.runningAppProcesses.orEmpty().none { it.pid == probePid }
                    }
                )

                // A started Service killed before returning START_NOT_STICKY can be
                // recreated by ActivityManager with its original intent. Wait beyond
                // the platform's normal service-restart backoff and prove no replay
                // rewrites the PID or recreates the helper process.
                SystemClock.sleep(1_500)
                assertEquals(
                    "probe service was automatically replayed after process death at $interruptedMember",
                    probePid,
                    pidFile.readText().trim().toInt()
                )
                assertTrue(
                    "probe helper process unexpectedly restarted at $interruptedMember",
                    activityManager.runningAppProcesses.orEmpty().none {
                        it.processName == "$packageName:move_recovery_probe"
                    }
                )

                val store = DatabaseFileMoveLedgerStore(directory, operationId)
                val interrupted = store.read()
                assertNotNull("durable move ledger missing at $interruptedMember", interrupted)
                DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                    val source = File(directory, "med-cabine.db" + member.suffix)
                    val destination = File(
                        directory,
                        "med-cabine-rollback-$operationId.db" + member.suffix
                    )
                    when {
                        index <= crashAt -> {
                            assertFalse("source still exists for moved member $member", source.exists())
                            assertTrue("destination missing for moved member $member", destination.isFile)
                            assertEquals(
                                if (index == crashAt) {
                                    DatabaseFileMoveLedger.Status.MOVE_INTENT
                                } else {
                                    DatabaseFileMoveLedger.Status.MOVED
                                },
                                interrupted!!.entries.single { it.member == member }.status
                            )
                        }
                        else -> {
                            assertTrue("source missing for untouched member $member", source.isFile)
                            assertFalse("unexpected destination for untouched member $member", destination.exists())
                            assertEquals(
                                DatabaseFileMoveLedger.Status.PENDING,
                                interrupted!!.entries.single { it.member == member }.status
                            )
                        }
                    }
                }

                targetContext.startService(
                    Intent(intent).setAction(MoveRecoveryProbeService.ACTION_RECOVER)
                )
                val result = File(directory, MoveRecoveryProbeService.RESULT_FILE)
                val error = File(directory, MoveRecoveryProbeService.ERROR_FILE)
                awaitCondition(
                    "fresh process recovery did not finish at $interruptedMember: ${error.takeIf { it.exists() }?.readText()}"
                ) { result.isFile || error.isFile }
                assertTrue(
                    "fresh process recovery failed at $interruptedMember: ${error.takeIf { it.exists() }?.readText()}",
                    result.isFile && result.readText() == "COMPLETE"
                )

                val completed = store.read()
                assertNotNull(completed)
                assertTrue(completed!!.isComplete)
                DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                    assertFalse(File(directory, "med-cabine.db" + member.suffix).exists())
                    val movedFile = File(
                        directory,
                        "med-cabine-rollback-$operationId.db" + member.suffix
                    )
                    assertTrue(movedFile.isFile)
                    assertArrayEquals(
                        byteArrayOf(index.toByte(), 41, 73, 109),
                        movedFile.readBytes()
                    )
                    assertEquals(
                        DatabaseFileMoveLedger.Status.MOVED,
                        completed.entries.single { it.member == member }.status
                    )
                }
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun productionRestoreCoordinatorProcessDeathAfterFirstAtomicRenameBlocksStartupAndPreservesCandidates(): Unit = runBlocking {
        assertProductionRestoreCoordinatorProcessDeath(
            MoveRecoveryProbeService.ACTION_RESTORE_TRANSACTION_AND_CRASH,
            "the first atomic rename",
            RestoreJournalPhase.PREPARED
        )
    }

    @Test
    fun productionRestoreCoordinatorProcessDeathAfterFirstDirectoryFsyncBlocksStartupAndPreservesCandidates(): Unit = runBlocking {
        assertProductionRestoreCoordinatorProcessDeath(
            MoveRecoveryProbeService.ACTION_RESTORE_TRANSACTION_AFTER_DIRECTORY_FSYNC_AND_CRASH,
            "the first directory fsync",
            RestoreJournalPhase.PREPARED
        )
    }

    @Test
    fun productionRestoreCoordinatorProcessDeathAfterOriginalMovedJournalBlocksBeforeCandidateInstall(): Unit = runBlocking {
        assertProductionRestoreCoordinatorProcessDeath(
            MoveRecoveryProbeService.ACTION_RESTORE_TRANSACTION_AFTER_ORIGINAL_MOVED_JOURNAL_AND_CRASH,
            "the durable ORIGINAL_MOVED journal transition",
            RestoreJournalPhase.ORIGINAL_MOVED
        )
    }

    @Test
    fun productionRestoreCoordinatorProcessDeathAfterRestoreInstalledJournalPreservesValidatedCandidates(): Unit = runBlocking {
        assertProductionRestoreCoordinatorProcessDeath(
            MoveRecoveryProbeService.ACTION_RESTORE_TRANSACTION_AFTER_RESTORE_INSTALLED_JOURNAL_AND_CRASH,
            "the durable RESTORE_INSTALLED journal transition",
            RestoreJournalPhase.RESTORE_INSTALLED
        )
    }

    @Test
    fun productionRestoreCoordinatorProcessDeathAfterRollbackStartedJournalRecoversOriginal(): Unit = runBlocking {
        assertProductionRollbackProcessDeath(
            MoveRecoveryProbeService.ACTION_RESTORE_TRANSACTION_AFTER_ROLLBACK_STARTED_JOURNAL_AND_CRASH,
            "the durable ROLLBACK_STARTED journal transition",
            RestoreJournalPhase.ROLLBACK_STARTED
        )
    }

    @Test
    fun productionRestoreCoordinatorProcessDeathDuringRollbackMoveRecoversOriginal(): Unit = runBlocking {
        assertProductionRollbackProcessDeath(
            MoveRecoveryProbeService.ACTION_RESTORE_TRANSACTION_DURING_ROLLBACK_MOVE_AND_CRASH,
            "the first rollback-to-live atomic rename",
            RestoreJournalPhase.FAILED_INSTALL_STAGED
        )
    }

    private suspend fun assertProductionRollbackProcessDeath(
        action: String,
        boundary: String,
        expectedPhase: RestoreJournalPhase
    ) {
        val operationId = UUID.randomUUID().toString()
        val directory = File(targetContext.noBackupFilesDir, "restore-transaction-probe-$operationId")
        val intent = Intent(targetContext, MoveRecoveryProbeService::class.java)
            .putExtra(MoveRecoveryProbeService.EXTRA_OPERATION_ID, operationId)
            .putExtra(MoveRecoveryProbeService.EXTRA_INSTRUMENTATION_PID, Process.myPid())
        try {
            targetContext.startService(Intent(intent).setAction(action))
            val pidFile = File(directory, MoveRecoveryProbeService.PID_FILE)
            awaitCondition("rollback probe did not publish its PID at $boundary") { pidFile.isFile && pidFile.readText().trim().toIntOrNull() != null }
            val probePid = pidFile.readText().trim().toInt()
            assertTrue(probePid > 0)
            assertTrue(probePid != Process.myPid())
            val activityManager = targetContext.getSystemService(ActivityManager::class.java)
            assertTrue("rollback helper process did not die at $boundary",
                awaitCondition("rollback helper process remained alive") {
                    activityManager.runningAppProcesses.orEmpty().none { it.pid == probePid }
                }
            )
            SystemClock.sleep(1_500)
            assertEquals(probePid, pidFile.readText().trim().toInt())
            assertTrue(activityManager.runningAppProcesses.orEmpty().none {
                it.processName == "${targetContext.packageName}:move_recovery_probe"
            })

            val journal = RestoreJournalStore(directory).read()
            assertNotNull("rollback journal must survive process death at $boundary", journal)
            assertEquals(expectedPhase, journal!!.phase)
            val liveName = ScopedDatabaseFileOperations.LIVE_DATABASE_NAME
            val firstMember = DatabaseFileSet.Member.entries.first()
            val rollbackLedger = DatabaseFileMoveLedgerStore(directory, journal.rollbackMoveOperationId).read()
            if (expectedPhase == RestoreJournalPhase.FAILED_INSTALL_STAGED) {
                assertNotNull("rollback-to-live ledger must survive its interrupted rename", rollbackLedger)
                assertEquals(
                    DatabaseFileMoveLedger.Status.MOVE_INTENT,
                    rollbackLedger!!.entries.single { it.member == firstMember }.status
                )
            }

            DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                val live = File(directory, liveName + member.suffix)
                val staged = File(directory, journal.stagedDatabaseName + member.suffix)
                val rollback = File(directory, journal.rollbackDatabaseName + member.suffix)
                if (expectedPhase == RestoreJournalPhase.ROLLBACK_STARTED) {
                    assertTrue("original member must remain in rollback storage", rollback.isFile)
                    assertArrayEquals(byteArrayOf(index.toByte(), 11, 29, 47), rollback.readBytes())
                    assertTrue("installed failed candidate must still be live before rollback begins", live.isFile)
                    assertArrayEquals(byteArrayOf(index.toByte(), 61, 79, 97), live.readBytes())
                    assertFalse("failed candidate must not yet be staged", staged.exists())
                } else {
                    assertTrue("failed candidate must be safely staged before original rollback", staged.isFile)
                    assertArrayEquals(byteArrayOf(index.toByte(), 61, 79, 97), staged.readBytes())
                    if (member == firstMember) {
                        assertTrue("first original member must already be restored to live", live.isFile)
                        assertArrayEquals(byteArrayOf(index.toByte(), 11, 29, 47), live.readBytes())
                        assertFalse("first original member must have left rollback storage", rollback.exists())
                    } else {
                        assertFalse("unmoved original member must not appear live", live.exists())
                        assertTrue("unmoved original member must remain in rollback storage", rollback.isFile)
                        assertArrayEquals(byteArrayOf(index.toByte(), 11, 29, 47), rollback.readBytes())
                    }
                }
            }

            var terminalValidationCalls = 0
            val startup = AndroidRestoreStartupInspector(directory) { databaseName ->
                assertEquals(liveName, databaseName)
                terminalValidationCalls++
            }.inspect()
            assertEquals("startup must validate the terminal restored database once", 1, terminalValidationCalls)
            val recoveredJournal = RestoreJournalStore(directory).read()
            assertNotNull(recoveredJournal)
            assertEquals(RestoreJournalPhase.ROLLED_BACK, recoveredJournal!!.phase)
            assertEquals(RestoreRecoveryAction.FINALIZE_ROLLED_BACK_RESTORE, startup.journalDecision?.action)

            DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                val live = File(directory, liveName + member.suffix)
                val staged = File(directory, journal.stagedDatabaseName + member.suffix)
                val rollback = File(directory, journal.rollbackDatabaseName + member.suffix)
                assertTrue("original database member $member must be restored", live.isFile)
                assertArrayEquals(byteArrayOf(index.toByte(), 11, 29, 47), live.readBytes())
                assertTrue("failed candidate member $member must be preserved in staging", staged.isFile)
                assertArrayEquals(byteArrayOf(index.toByte(), 61, 79, 97), staged.readBytes())
                assertFalse("rollback source member $member must be moved back to live", rollback.exists())
            }
            assertTrue("rollback-to-live ledger must be complete after restart recovery",
                DatabaseFileMoveLedgerStore(directory, journal.rollbackMoveOperationId).read()!!.isComplete)
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun assertProductionRestoreCoordinatorProcessDeath(
        action: String,
        boundary: String,
        expectedPhase: RestoreJournalPhase
    ) {
        val operationId = UUID.randomUUID().toString()
        val directory = File(
            targetContext.noBackupFilesDir,
            "restore-transaction-probe-$operationId"
        )
        val intent = Intent(targetContext, MoveRecoveryProbeService::class.java)
            .putExtra(MoveRecoveryProbeService.EXTRA_OPERATION_ID, operationId)
            .putExtra(MoveRecoveryProbeService.EXTRA_INSTRUMENTATION_PID, Process.myPid())

        try {
            targetContext.startService(
                Intent(intent).setAction(action)
            )
            val pidFile = File(directory, MoveRecoveryProbeService.PID_FILE)
            awaitCondition("restore transaction probe did not publish its PID at $boundary") { pidFile.isFile && pidFile.readText().trim().toIntOrNull() != null }
            val probePid = pidFile.readText().trim().toInt()
            assertTrue(probePid > 0)
            assertTrue(probePid != Process.myPid())
            val activityManager = targetContext.getSystemService(ActivityManager::class.java)
            assertTrue("restore coordinator helper process did not die at $boundary",
                awaitCondition("restore coordinator helper process remained alive") {
                    activityManager.runningAppProcesses.orEmpty().none { it.pid == probePid }
                }
            )
            SystemClock.sleep(1_500)
            assertEquals(probePid, pidFile.readText().trim().toInt())
            assertTrue(activityManager.runningAppProcesses.orEmpty().none {
                it.processName == "${targetContext.packageName}:move_recovery_probe"
            })

            val journal = RestoreJournalStore(directory).read()
            assertNotNull("restore journal must survive helper-process death at $boundary", journal)
            assertEquals(expectedPhase, journal!!.phase)
            val originalLedger = DatabaseFileMoveLedgerStore(directory, journal.originalMoveOperationId).read()
            assertNotNull("original-to-rollback move ledger must survive process death at $boundary", originalLedger)
            val interruptedMember = DatabaseFileSet.Member.entries.first()
            if (expectedPhase != RestoreJournalPhase.PREPARED) {
                assertTrue("original-to-rollback ledger must be complete after the original move leg", originalLedger!!.isComplete)
            } else {
                assertEquals(
                    DatabaseFileMoveLedger.Status.MOVE_INTENT,
                    originalLedger!!.entries.single { it.member == interruptedMember }.status
                )
            }

            val liveMain = File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME + interruptedMember.suffix)
            val rollbackMain = File(directory, journal.rollbackDatabaseName + interruptedMember.suffix)
            if (expectedPhase != RestoreJournalPhase.PREPARED) {
                DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                    val live = File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME + member.suffix)
                    val rollback = File(directory, journal.rollbackDatabaseName + member.suffix)
                    if (expectedPhase == RestoreJournalPhase.RESTORE_INSTALLED) {
                        assertTrue("installed candidate member $member must be live", live.isFile)
                        assertArrayEquals(byteArrayOf(index.toByte(), 61, 79, 97), live.readBytes())
                    } else {
                        assertFalse("original member $member must be absent from live after ORIGINAL_MOVED", live.exists())
                    }
                    assertTrue("original member $member must be retained in rollback", rollback.isFile)
                    assertArrayEquals(byteArrayOf(index.toByte(), 11, 29, 47), rollback.readBytes())
                }
            } else {
                assertFalse("renamed original member must no longer exist at the live path at $boundary", liveMain.exists())
                assertTrue("renamed original member must remain in rollback storage at $boundary", rollbackMain.isFile)
                assertArrayEquals(byteArrayOf(0, 11, 29, 47), rollbackMain.readBytes())
            }

            val stagedName = journal.stagedDatabaseName
            DatabaseFileSet.Member.entries.forEachIndexed { index, member ->
                val staged = File(directory, stagedName + member.suffix)
                if (expectedPhase == RestoreJournalPhase.RESTORE_INSTALLED) {
                    assertFalse("staged candidate member $member must have been installed", staged.exists())
                } else {
                    assertTrue("staged candidate member $member must be preserved", staged.isFile)
                    assertArrayEquals(byteArrayOf(index.toByte(), 61, 79, 97), staged.readBytes())
                }
                if (expectedPhase == RestoreJournalPhase.PREPARED && member != interruptedMember) {
                    val live = File(directory, ScopedDatabaseFileOperations.LIVE_DATABASE_NAME + member.suffix)
                    assertTrue("unmoved original member $member must remain live", live.isFile)
                    assertArrayEquals(byteArrayOf(index.toByte(), 11, 29, 47), live.readBytes())
                }
            }

            var roomValidationCalls = 0
            val startup = AndroidRestoreStartupInspector(directory) { roomValidationCalls++ }.inspect()
            if (expectedPhase == RestoreJournalPhase.ORIGINAL_MOVED) {
                assertEquals(UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT, startup.route)
                assertEquals(RestoreRecoveryAction.VALIDATE_STAGED_DATABASE, startup.journalDecision?.action)
            } else if (expectedPhase == RestoreJournalPhase.RESTORE_INSTALLED) {
                assertEquals(UnifiedRestoreRecoveryDecision.Route.JOURNAL_LAYOUT, startup.route)
                assertEquals(RestoreRecoveryAction.VALIDATE_INSTALLED_DATABASE, startup.journalDecision?.action)
            } else {
                assertEquals(
                    UnifiedRestoreRecoveryDecision.Route.PRESERVE_FILES_AND_REQUIRE_REVIEW,
                    startup.route
                )
            }
            assertEquals(0, roomValidationCalls)
            assertEquals(expectedPhase, RestoreJournalStore(directory).read()?.phase)
            assertTrue("startup must preserve the rollback main file", rollbackMain.isFile)
            if (expectedPhase == RestoreJournalPhase.RESTORE_INSTALLED) {
                val installLedger = DatabaseFileMoveLedgerStore(directory, journal.installMoveOperationId).read()
                assertNotNull("staged-to-live ledger must survive RESTORE_INSTALLED", installLedger)
                assertTrue("staged-to-live ledger must be complete", installLedger!!.isComplete)
                assertFalse("staged candidate must no longer exist after installation", File(directory, stagedName + interruptedMember.suffix).exists())
            } else {
                assertTrue("startup must preserve the staged candidate", File(directory, stagedName + interruptedMember.suffix).isFile)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun awaitCondition(
        failureMessage: String,
        timeoutMillis: Long = 15_000,
        condition: () -> Boolean
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        assertTrue(failureMessage, condition())
        return true
    }
}
