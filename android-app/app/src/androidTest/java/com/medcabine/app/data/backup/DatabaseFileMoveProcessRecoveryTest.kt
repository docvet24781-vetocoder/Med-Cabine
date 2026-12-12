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
                awaitCondition("probe process did not publish its PID at $interruptedMember") {
                    pidFile.isFile
                }
                val probePid = pidFile.readText().trim().toInt()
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
