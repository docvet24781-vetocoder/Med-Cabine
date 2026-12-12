package com.medcabine.app.data.local

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.Lifecycle
import com.medcabine.app.MainActivity
import com.medcabine.app.MedCabineApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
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
            assertEquals(first.generation, afterRecreation.generation)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun sameFileReopenPublishesNewGenerationAndRejectsOldSession() {
        runBlocking {
            val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
            val scenario = ActivityScenario.launch(MainActivity::class.java)

            try {
                val first = application.databaseSessionController.currentSession()
                val databasePath = application.getDatabasePath(MedCabineDatabaseFactory.DATABASE_NAME)
                    .canonicalPath
                val workspace = WorkspaceEntity(
                    id = "session-handoff-" + UUID.randomUUID().toString(),
                    name = "Session handoff",
                    iconKey = "wallet",
                    colorKey = "green",
                    currencyCode = "DZD",
                    createdAt = 1_800_000_000_000L,
                    updatedAt = 1_800_000_000_000L
                )
                first.database.workspaceDao().insert(workspace)

                val second = application.reopenDatabaseSession()

                assertEquals(first.generation + 1L, second.generation)
                assertNotSame(first, second)
                assertNotSame(first.database, second.database)
                assertNotSame(first.workspaceRepository, second.workspaceRepository)
                assertNotSame(first.catalogueRepository, second.catalogueRepository)
                assertNotSame(first.operationRepository, second.operationRepository)
                assertNotSame(first.dashboardRepository, second.dashboardRepository)
                assertEquals(
                    databasePath,
                    application.getDatabasePath(MedCabineDatabaseFactory.DATABASE_NAME).canonicalPath
                )
                assertEquals(workspace, second.database.workspaceDao().getById(workspace.id))
                assertEquals(DatabaseOperationGate.State.CLOSED, first.operationGate.snapshot().state)
                assertEquals(DatabaseOperationGate.State.OPEN, second.operationGate.snapshot().state)
                assertThrows(IllegalStateException::class.java) {
                    first.operationGate.acquireOperation()
                }
                assertThrows(IllegalStateException::class.java) {
                    first.operationGate.acquireObservation()
                }
                assertThrows(IllegalStateException::class.java) {
                    second.operationGate.acquireOperation(expectedGeneration = first.generation)
                }
                assertThrows(IllegalStateException::class.java) {
                    second.operationGate.acquireObservation(expectedGeneration = first.generation)
                }
            } finally {
                scenario.close()
            }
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
