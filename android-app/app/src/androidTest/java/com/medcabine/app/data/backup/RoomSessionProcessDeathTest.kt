package com.medcabine.app.data.backup

import android.app.ActivityManager
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabaseFactory
import com.medcabine.app.data.readString
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Room process-death coverage for the narrow boundary after candidate validation
 * and before DatabaseSessionController publishes the replacement session.
 *
 * This deliberately uses an operation-scoped disposable database, not the user's live DB.
 * It does not claim to exercise RestoreJournalStore or the full SAF restore workflow.
 */
@RunWith(AndroidJUnit4::class)
class RoomSessionProcessDeathTest {
    private val context
        get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun processDeathAfterProductionRoomValidationBeforeSessionPublicationPreservesValidDatabase() {
        val operationId = UUID.randomUUID().toString()
        val directory = File(context.noBackupFilesDir, "room-session-probe-$operationId")
        val databaseName = "restore-room-probe-$operationId.db"
        val intent = Intent(context, MoveRecoveryProbeService::class.java)
            .setAction(MoveRecoveryProbeService.ACTION_ROOM_VALIDATED_BEFORE_PUBLISH_AND_CRASH)
            .putExtra(MoveRecoveryProbeService.EXTRA_OPERATION_ID, operationId)
            .putExtra(MoveRecoveryProbeService.EXTRA_INSTRUMENTATION_PID, Process.myPid())

        try {
            context.startService(intent)
            val pidFile = File(directory, MoveRecoveryProbeService.PID_FILE)
            val validatedFile = File(directory, MoveRecoveryProbeService.ROOM_VALIDATED_FILE)
            val errorFile = File(directory, MoveRecoveryProbeService.ERROR_FILE)
            awaitCondition("Room helper did not reach its validation checkpoint: ${errorFile.takeIf { it.exists() }?.readText()}") {
                (pidFile.isFile && pidFile.readText().isNotBlank()) || errorFile.isFile
            }
            assertTrue("Room helper failed before checkpoint: ${errorFile.takeIf { it.exists() }?.readText()}", pidFile.isFile)
            val probePid = pidFile.readText().trim().toInt()
            assertTrue(probePid > 0)
            assertTrue(probePid != Process.myPid())

            val activityManager = context.getSystemService(ActivityManager::class.java)
            awaitCondition("Room helper process did not die after candidate validation") {
                activityManager.runningAppProcesses.orEmpty().none { it.pid == probePid }
            }
            assertTrue(
                "The process must leave the before-publish marker before dying.",
                validatedFile.isFile
            )
            val validationMarker = validatedFile.readLines()
            assertEquals(databaseName, validationMarker.firstOrNull())
            val sentinelId = validationMarker.getOrNull(1)
            assertTrue("The helper must record the persisted sentinel ID.", !sentinelId.isNullOrBlank())
            assertFalse(
                "The debug helper must not be recreated and replay the destructive checkpoint.",
                activityManager.runningAppProcesses.orEmpty().any {
                    it.processName == "${context.packageName}:move_recovery_probe"
                }
            )

            val databaseFile = context.getDatabasePath(databaseName)
            assertTrue("Validated Room database file must survive process death.", databaseFile.isFile)
            assertTrue("Validated Room database must not be empty.", databaseFile.length() > 0L)

            // Reopen independently after the helper has died. This uses the same
            // production Room factory and verifies the persisted SQLite database.
            val reopened = MedCabineDatabaseFactory.create(context, databaseName)
            try {
                runBlocking {
                    assertEquals("ok", reopened.readString("PRAGMA integrity_check"))
                    assertEquals(1, reopened.workspaceDao().countActive())
                    assertEquals(
                        "Room process-death sentinel",
                        reopened.workspaceDao().getById(checkNotNull(sentinelId))?.name
                    )
                }
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(databaseName)
            directory.deleteRecursively()
        }
    }

    private fun awaitCondition(
        failureMessage: String,
        timeoutMillis: Long = 15_000,
        condition: () -> Boolean
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        assertTrue(failureMessage, condition())
    }
}
