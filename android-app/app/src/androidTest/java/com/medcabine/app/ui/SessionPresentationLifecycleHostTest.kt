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

    private class TestOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }
}
