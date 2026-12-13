package com.medcabine.app

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.medcabine.app.data.local.DatabaseOperationGate
import com.medcabine.app.data.local.DatabaseReplacementOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class MedCabineApplicationReplacementTest {

    @Test
    fun applicationForwardsBeforePublishHookBeforeNewSessionBecomesVisible() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        try {
            val controller = application.databaseSessionController
            val original = controller.currentSession()
            var hookInvoked = false

            val result = application.replaceDatabaseSession(
                replaceFiles = {
                    assertFalse("Room must be closed before file replacement", original.database.isOpen)
                    DatabaseReplacementOutcome.Installed
                },
                beforePublish = { candidate ->
                    assertSame(resultSessionGeneration(original), candidate.session.generation)
                    assertEquals(DatabaseOperationGate.State.OPEN, candidate.session.operationGate.snapshot().state)
                    assertThrows(IllegalStateException::class.java) {
                        controller.currentSession()
                    }
                    hookInvoked = true
                }
            )

            assertTrue("Application must forward and await beforePublish", hookInvoked)
            assertSame(result.session, controller.currentSession())
            assertEquals(original.generation + 1L, result.session.generation)
            assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
            assertEquals(DatabaseOperationGate.State.OPEN, result.session.operationGate.snapshot().state)
        } finally {
            scenario.close()
        }
    }

    private fun resultSessionGeneration(original: com.medcabine.app.data.local.MedCabineDatabaseSession): Long =
        original.generation + 1L
}
