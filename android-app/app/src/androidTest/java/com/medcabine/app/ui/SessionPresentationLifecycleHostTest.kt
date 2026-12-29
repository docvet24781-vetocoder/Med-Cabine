package com.medcabine.app.ui

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionPresentationLifecycleHostTest {
    @Test
    fun hostMirrorsActivityAndPausesCollectorsForQuiescence() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.RESUMED)
            host.attach(activity)
            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)

            host.pauseForQuiescence()
            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)

            host.resumeAfterAbortedQuiescence()
            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)
        }
    }

    @Test
    fun detachedOldActivityCannotChangeHostAfterRecreation() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val oldActivity = TestOwner()
            val newActivity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            oldActivity.moveTo(Lifecycle.State.RESUMED)
            host.attach(oldActivity)
            host.detach(oldActivity)

            newActivity.moveTo(Lifecycle.State.RESUMED)
            host.attach(newActivity)
            oldActivity.moveTo(Lifecycle.State.DESTROYED)

            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)
            host.detach(oldActivity)
            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)
        }
    }

    @Test
    fun attachedStartedActivityKeepsSessionCollectorsStarted() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.STARTED)

            host.attach(activity)

            assertEquals(Lifecycle.State.STARTED, host.lifecycle.currentState)
        }
    }

    @Test
    fun attachedCreatedActivityDoesNotStartSessionCollectors() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.CREATED)

            host.attach(activity)

            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)
        }
    }

    @Test
    fun activityLifecycleTransitionsAreMirroredWhileAttached() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.CREATED)
            host.attach(activity)

            activity.moveTo(Lifecycle.State.STARTED)
            assertEquals(Lifecycle.State.STARTED, host.lifecycle.currentState)

            activity.moveTo(Lifecycle.State.RESUMED)
            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)

            activity.moveTo(Lifecycle.State.CREATED)
            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)
        }
    }

    @Test
    fun quiescencePauseKeepsCollectorsStoppedWhenActivityResumes() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.RESUMED)
            host.attach(activity)

            host.pauseForQuiescence()
            activity.moveTo(Lifecycle.State.STARTED)
            activity.moveTo(Lifecycle.State.RESUMED)

            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)
        }
    }

    @Test
    fun abortedQuiescenceResumeUsesLatestActivityLifecycleState() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.STARTED)
            host.attach(activity)
            host.pauseForQuiescence()
            activity.moveTo(Lifecycle.State.RESUMED)

            host.resumeAfterAbortedQuiescence()

            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)
        }
    }

    @Test
    fun pauseBeforeAttachStillPreventsNewActivityCollectorsFromStarting() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.RESUMED)

            host.pauseForQuiescence()
            host.attach(activity)

            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)
            host.resumeAfterAbortedQuiescence()
            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)
        }
    }

    @Test
    fun detachedActivityEventsCannotMoveSessionHost() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val oldActivity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            oldActivity.moveTo(Lifecycle.State.RESUMED)
            host.attach(oldActivity)

            host.detach(oldActivity)
            oldActivity.moveTo(Lifecycle.State.DESTROYED)

            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)
        }
    }

    @Test
    fun staleDetachFromPreviousActivityCannotDetachCurrentActivity() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val oldActivity = TestOwner()
            val currentActivity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            oldActivity.moveTo(Lifecycle.State.RESUMED)
            currentActivity.moveTo(Lifecycle.State.STARTED)
            host.attach(oldActivity)
            host.attach(currentActivity)

            host.detach(oldActivity)

            assertEquals(Lifecycle.State.STARTED, host.lifecycle.currentState)
            currentActivity.moveTo(Lifecycle.State.RESUMED)
            assertEquals(Lifecycle.State.RESUMED, host.lifecycle.currentState)
        }
    }

    @Test
    fun destroyedActivityIsNormalizedToNonTerminalCreatedHostState() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.CREATED)
            activity.moveTo(Lifecycle.State.DESTROYED)

            host.attach(activity)

            assertEquals(Lifecycle.State.CREATED, host.lifecycle.currentState)
        }
    }

    @Test
    fun databaseReplacementRecreationResumesPresentationOnNextActivityAttach() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val oldActivity = TestOwner()
            val newActivity = TestOwner()
            val host = SessionPresentationLifecycleHost()
            oldActivity.moveTo(Lifecycle.State.RESUMED)
            newActivity.moveTo(Lifecycle.State.STARTED)
            host.attach(oldActivity)
            host.pauseForQuiescence()

            // A plain LifecycleOwner has no Activity to recreate, but the host must
            // still remember that the next attached Activity belongs to a new session.
            host.recreateForDatabaseSessionReplacement()
            host.attach(newActivity)

            assertEquals(Lifecycle.State.STARTED, host.lifecycle.currentState)
        }
    }

    private class TestOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }
}
