package com.medcabine.app.data.local

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.Lifecycle
import com.medcabine.app.MainActivity
import com.medcabine.app.MedCabineApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseSessionControllerTest {
    @Test
    fun activityRecreationReusesTheSameDatabaseSessionAndRepositoryGraph() {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        try {
            val first = application.databaseSessionController.currentSession()
            val firstDatabase = first.database
            val firstWorkspaceRepository = first.workspaceRepository
            val firstCatalogueRepository = first.catalogueRepository
            val firstOperationRepository = first.operationRepository
            val firstDashboardRepository = first.dashboardRepository

            scenario.recreate()

            val afterRecreation = application.databaseSessionController.currentSession()
            assertSame(first, afterRecreation)
            assertSame(firstDatabase, afterRecreation.database)
            assertSame(firstWorkspaceRepository, afterRecreation.workspaceRepository)
            assertSame(firstCatalogueRepository, afterRecreation.catalogueRepository)
            assertSame(firstOperationRepository, afterRecreation.operationRepository)
            assertSame(firstDashboardRepository, afterRecreation.dashboardRepository)
            assertEquals(1L, afterRecreation.generation)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun applicationQuiescencePausesPresentationAndAbortResumesIt() {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        try {
            val session = application.databaseSessionController.currentSession()
            val host = application.sessionPresentationLifecycleHost
            assertTrue(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))

            runBlocking { application.beginDatabaseQuiescence() }

            assertEquals(DatabaseOperationGate.State.QUIESCING, session.operationGate.snapshot().state)
            assertEquals(0, session.operationGate.snapshot().activeLeases)
            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)

            runBlocking { application.abortDatabaseQuiescence() }

            assertEquals(DatabaseOperationGate.State.OPEN, session.operationGate.snapshot().state)
            assertTrue(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun timedOutApplicationQuiescenceKeepsAdmissionStoppedUntilExplicitAbort() {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        try {
            val session = application.databaseSessionController.currentSession()
            val host = application.sessionPresentationLifecycleHost
            val blocker = session.operationGate.acquireOperation()

            val completed = runBlocking {
                withTimeoutOrNull(1_000) {
                    application.beginDatabaseQuiescence()
                    true
                } ?: false
            }

            assertEquals(false, completed)
            assertEquals(DatabaseOperationGate.State.QUIESCING, session.operationGate.snapshot().state)
            assertEquals(1, session.operationGate.snapshot().activeOperations)
            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)
            assertThrows(IllegalStateException::class.java) {
                session.operationGate.acquireOperation()
            }

            blocker.close()
            runBlocking { application.abortDatabaseQuiescence() }

            val resumed = session.operationGate.snapshot()
            assertEquals(DatabaseOperationGate.State.OPEN, resumed.state)
            assertEquals(0, resumed.activeOperations)
            // UI observation leases are expected to be reacquired after lifecycle resume.
            assertEquals(resumed.activeObservations, resumed.activeLeases)
            assertTrue(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        } finally {
            scenario.close()
        }
    }

}
