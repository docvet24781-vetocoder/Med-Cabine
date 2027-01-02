package com.medcabine.app.data.local

import androidx.test.core.app.ActivityScenario
import androidx.room.useReaderConnection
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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.io.IOException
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

    @Test
    fun cancelledApplicationReopenBeforeRoomCloseCanBeExplicitlyAborted() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        try {
            val session = application.databaseSessionController.currentSession()
            val host = application.sessionPresentationLifecycleHost
            val blocker = session.operationGate.acquireOperation()

            val transition = async(start = CoroutineStart.UNDISPATCHED) {
                application.reopenDatabaseSession()
            }
            withTimeout(5_000) {
                while (
                    session.operationGate.snapshot().state != DatabaseOperationGate.State.QUIESCING ||
                    host.lifecycle.currentState != Lifecycle.State.CREATED
                ) {
                    delay(10)
                }
            }

            transition.cancelAndJoin()

            assertSame(session, application.databaseSessionController.currentSession())
            assertEquals(DatabaseOperationGate.State.QUIESCING, session.operationGate.snapshot().state)
            assertEquals(1, session.operationGate.snapshot().activeOperations)
            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)

            blocker.close()
            application.abortDatabaseQuiescence()

            assertEquals(DatabaseOperationGate.State.OPEN, session.operationGate.snapshot().state)
            assertTrue(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun cancelledConcurrentReopenWaiterDoesNotInterruptActiveHandoff() {
        runBlocking {
            val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
            val databaseName = "session-concurrent-reopen-${UUID.randomUUID()}.db"
            val validationStarted = CompletableDeferred<Unit>()
            val allowValidation = CompletableDeferred<Unit>()
            val validationCalls = AtomicInteger(0)
            val controller = DatabaseSessionController(
                application,
                DatabaseSessionDependencies(
                    openDatabase = { context ->
                        MedCabineDatabaseFactory.create(context, databaseName)
                    },
                    validateDatabase = {
                        if (validationCalls.incrementAndGet() == 1) {
                            validationStarted.complete(Unit)
                            allowValidation.await()
                        }
                    }
                )
            )
            val original = controller.currentSession()
            original.operationGate.awaitQuiescence()

            val activeTransition = async(start = CoroutineStart.UNDISPATCHED) {
                controller.reopenAfterQuiescence()
            }
            kotlinx.coroutines.withTimeout(5_000) {
                validationStarted.await()
            }

            val cancelledWaiter = async(start = CoroutineStart.UNDISPATCHED) {
                controller.reopenAfterQuiescence()
            }
            cancelledWaiter.cancelAndJoin()

            allowValidation.complete(Unit)
            val replacement = activeTransition.await()

            assertEquals(1, validationCalls.get())
            assertEquals(original.generation + 1L, replacement.generation)
            assertSame(replacement, controller.currentSession())
            assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
            assertEquals(DatabaseOperationGate.State.OPEN, replacement.operationGate.snapshot().state)
        }
    }

    @Test
    fun closeFailureLeavesControllerFailClosedWithoutPublishingANewGeneration() {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val databaseName = "session-close-failure-${UUID.randomUUID()}.db"
        val controller = DatabaseSessionController(
            application,
            DatabaseSessionDependencies(
                openDatabase = { context ->
                    MedCabineDatabaseFactory.create(context, databaseName)
                },
                closeDatabase = { database ->
                    database.close()
                    throw IOException("Injected close failure after Room close.")
                }
            )
        )
        val original = controller.currentSession()
        runBlocking { original.operationGate.awaitQuiescence() }

        assertThrows(IOException::class.java) {
            runBlocking { controller.reopenAfterQuiescence() }
        }

        assertEquals(DatabaseOperationGate.State.QUIESCING, original.operationGate.snapshot().state)
        assertThrows(IllegalStateException::class.java) { controller.currentSession() }
    }

    @Test
    fun openFailureAfterClosingOldRoomLeavesControllerFailClosed() {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val databaseName = "session-open-failure-${UUID.randomUUID()}.db"
        var openCalls = 0
        val controller = DatabaseSessionController(
            application,
            DatabaseSessionDependencies(
                openDatabase = { context ->
                    openCalls += 1
                    if (openCalls == 2) {
                        throw IOException("Injected new Room open failure.")
                    }
                    MedCabineDatabaseFactory.create(context, databaseName)
                }
            )
        )
        val original = controller.currentSession()
        runBlocking { original.operationGate.awaitQuiescence() }

        assertThrows(IOException::class.java) {
            runBlocking { controller.reopenAfterQuiescence() }
        }

        assertEquals(2, openCalls)
        assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
        assertThrows(IllegalStateException::class.java) { controller.currentSession() }
    }

    @Test
    fun validationFailureClosesUnpublishedCandidateAndLeavesControllerFailClosed() {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val databaseName = "session-validation-failure-${UUID.randomUUID()}.db"
        var closeCalls = 0
        var validationCalls = 0
        val controller = DatabaseSessionController(
            application,
            DatabaseSessionDependencies(
                openDatabase = { context ->
                    MedCabineDatabaseFactory.create(context, databaseName)
                },
                closeDatabase = { database ->
                    closeCalls += 1
                    database.close()
                },
                validateDatabase = {
                    validationCalls += 1
                    throw IllegalStateException("Injected Room validation failure.")
                }
            )
        )
        val original = controller.currentSession()
        runBlocking { original.operationGate.awaitQuiescence() }

        assertThrows(IllegalStateException::class.java) {
            runBlocking { controller.reopenAfterQuiescence() }
        }

        assertEquals(1, validationCalls)
        assertEquals(2, closeCalls)
        assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
        assertThrows(IllegalStateException::class.java) { controller.currentSession() }
    }


    @Test
    fun replacementCallbackRunsOnlyAfterRoomCloseAndConfirmedRollbackReopensValidatedOriginal() {
        runBlocking {
            val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
            val databaseName = "session-confirmed-rollback-${UUID.randomUUID()}.db"
            val controller = DatabaseSessionController(
                application,
                DatabaseSessionDependencies(
                    openDatabase = { context -> MedCabineDatabaseFactory.create(context, databaseName) }
                )
            )
            val original = controller.currentSession()
            original.operationGate.awaitQuiescence()

            val result = controller.replaceAfterQuiescence {
                
                assertEquals(false, original.database.isOpen)
                DatabaseReplacementOutcome.RolledBack("Injected restore validation failure; original files restored.")
            }

            assertTrue(result.outcome is DatabaseReplacementOutcome.RolledBack)
            assertEquals(original.generation + 1L, result.session.generation)
            assertNotSame(original, result.session)
            val restoredWorkspace = WorkspaceEntity(
                id = "rollback-session-" + UUID.randomUUID().toString(),
                name = "Validated original database",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = 1_800_000_000_000L,
                updatedAt = 1_800_000_000_000L
            )
            result.session.database.workspaceDao().insert(restoredWorkspace)
            assertEquals(
                restoredWorkspace,
                result.session.database.workspaceDao().getById(restoredWorkspace.id)
            )
            assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
            assertEquals(DatabaseOperationGate.State.OPEN, result.session.operationGate.snapshot().state)
            assertSame(result.session, controller.currentSession())
        }
    }

    @Test
    fun uncertainFileReplacementFailureLeavesControllerFailClosed() {
        runBlocking {
            val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
            val databaseName = "session-uncertain-replacement-${UUID.randomUUID()}.db"
            val controller = DatabaseSessionController(
                application,
                DatabaseSessionDependencies(
                    openDatabase = { context -> MedCabineDatabaseFactory.create(context, databaseName) }
                )
            )
            val original = controller.currentSession()
            original.operationGate.awaitQuiescence()

            assertThrows(IOException::class.java) {
                runBlocking {
                    controller.replaceAfterQuiescence {
                        throw IOException("Injected uncertain file transaction outcome.")
                    }
                }
            }
            assertThrows(IllegalStateException::class.java) { controller.currentSession() }
            assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
        }
    }


    @Test
    fun cancellationDuringCandidateValidationAfterRoomCloseFailsClosedWithoutPublishing() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val databaseName = "session-cancel-after-close-${UUID.randomUUID()}.db"
        val openedDatabases = mutableListOf<MedCabineDatabase>()
        val validationStarted = CompletableDeferred<Unit>()
        val allowValidationToFinish = CompletableDeferred<Unit>()
        val controller = DatabaseSessionController(
            application,
            DatabaseSessionDependencies(
                openDatabase = { context ->
                    MedCabineDatabaseFactory.create(context, databaseName).also(openedDatabases::add)
                },
                validateDatabase = { database ->
                    if (database !== openedDatabases.first()) {
                        validationStarted.complete(Unit)
                        allowValidationToFinish.await()
                    }
                }
            )
        )
        val original = controller.currentSession()
        original.operationGate.awaitQuiescence()

        val transition = async(start = CoroutineStart.UNDISPATCHED) {
            controller.reopenAfterQuiescence()
        }

        try {
            withTimeout(5_000) { validationStarted.await() }
            val unpublishedCandidate = openedDatabases[1]

            // The old Room instance is already closed; cancellation must not resurrect it.
            assertEquals(false, original.database.isOpen)
            assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)

            transition.cancelAndJoin()

            // The candidate that was being validated is closed and never published.
            assertEquals(false, unpublishedCandidate.isOpen)
            assertThrows(IllegalStateException::class.java) { controller.currentSession() }
            assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
        } finally {
            transition.cancelAndJoin()
            allowValidationToFinish.cancel()
            openedDatabases.filter { it.isOpen }.forEach { it.close() }
        }
    }

    @Test
    fun cancellationDuringDurableFileReplacementFinishesCallbackButNeverPublishesSession() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val databaseName = "session-cancel-during-file-replacement-${UUID.randomUUID()}.db"
        val openedDatabases = mutableListOf<MedCabineDatabase>()
        val callbackStarted = CompletableDeferred<Unit>()
        val allowCallbackToFinish = CompletableDeferred<Unit>()
        val callbackCompletions = AtomicInteger(0)
        val controller = DatabaseSessionController(
            application,
            DatabaseSessionDependencies(
                openDatabase = { context ->
                    MedCabineDatabaseFactory.create(context, databaseName).also(openedDatabases::add)
                },
            )
        )
        val original = controller.currentSession()
        original.operationGate.awaitQuiescence()

        val transition = async(start = CoroutineStart.UNDISPATCHED) {
            controller.replaceAfterQuiescence {
                callbackStarted.complete(Unit)
                allowCallbackToFinish.await()
                callbackCompletions.incrementAndGet()
                DatabaseReplacementOutcome.Installed
            }
        }

        try {
            withTimeout(5_000) { callbackStarted.await() }
            assertEquals(false, original.database.isOpen)

            // The filesystem transaction is deliberately non-cancellable once Room is closed.
            transition.cancel()
            allowCallbackToFinish.complete(Unit)
            transition.cancelAndJoin()

            assertEquals(1, callbackCompletions.get())
            assertEquals(2, openedDatabases.size)
            assertEquals(false, openedDatabases[1].isOpen)
            assertThrows(IllegalStateException::class.java) { controller.currentSession() }
            assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
        } finally {
            allowCallbackToFinish.complete(Unit)
            transition.cancelAndJoin()
            openedDatabases.filter { it.isOpen }.forEach { it.close() }
        }
    }

    @Test
    fun beforePublishHookRunsAfterCandidateValidationButBeforeSessionPublication() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val databaseName = "session-before-publish-" + UUID.randomUUID().toString() + ".db"
        val opened = mutableListOf<MedCabineDatabase>()
        val validated = mutableListOf<MedCabineDatabase>()
        val controller = DatabaseSessionController(
            application,
            DatabaseSessionDependencies(
                openDatabase = { context ->
                    MedCabineDatabaseFactory.create(context, databaseName).also(opened::add)
                },
                validateDatabase = { database ->
                    validated.add(database)
                    database.useReaderConnection { }
                }
            )
        )
        val original = controller.currentSession()
        original.operationGate.awaitQuiescence()
        var hookCompleted = false

        val result = controller.replaceAfterQuiescence(
            replaceFiles = {
                assertEquals(false, original.database.isOpen)
                DatabaseReplacementOutcome.Installed
            },
            beforePublish = { candidate ->
                assertEquals(2, opened.size)
                assertSame(opened[1], candidate.session.database)
                assertEquals(1, validated.size)
                assertSame(validated.single(), candidate.session.database)
                assertThrows(IllegalStateException::class.java) { controller.currentSession() }
                hookCompleted = true
            }
        )

        assertTrue(hookCompleted)
        assertSame(result.session, controller.currentSession())
        assertEquals(DatabaseOperationGate.State.OPEN, result.session.operationGate.snapshot().state)
        assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
    }

    @Test
    fun beforePublishFailureClosesValidatedCandidateAndLeavesControllerFailClosed() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val databaseName = "session-before-publish-failure-" + UUID.randomUUID().toString() + ".db"
        val opened = mutableListOf<MedCabineDatabase>()
        val closeCalls = AtomicInteger(0)
        val controller = DatabaseSessionController(
            application,
            DatabaseSessionDependencies(
                openDatabase = { context ->
                    MedCabineDatabaseFactory.create(context, databaseName).also(opened::add)
                },
                closeDatabase = { database ->
                    closeCalls.incrementAndGet()
                    database.close()
                }
            )
        )
        val original = controller.currentSession()
        original.operationGate.awaitQuiescence()

        assertThrows(IOException::class.java) {
            runBlocking {
                controller.replaceAfterQuiescence(
                    replaceFiles = { DatabaseReplacementOutcome.Installed },
                    beforePublish = { throw IOException("Injected durable journal commit failure.") }
                )
            }
        }

        assertEquals(2, opened.size)
        assertEquals(false, opened[1].isOpen)
        // One close for the old active Room instance and one for the rejected candidate.
        assertEquals(2, closeCalls.get())
        assertEquals(DatabaseOperationGate.State.CLOSED, original.operationGate.snapshot().state)
        assertThrows(IllegalStateException::class.java) { controller.currentSession() }
        Unit
    }


}
