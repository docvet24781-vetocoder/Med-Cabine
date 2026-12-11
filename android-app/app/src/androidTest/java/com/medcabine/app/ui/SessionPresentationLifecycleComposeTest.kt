package com.medcabine.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.DatabaseOperationGate
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class SessionPresentationLifecycleComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quiescenceDrainsRootAndNestedComposeCollectorsAndAbortRestartsThem() {
        val rootStarts = AtomicInteger()
        val rootStops = AtomicInteger()
        val nestedStarts = AtomicInteger()
        val nestedStops = AtomicInteger()
        val gate = DatabaseOperationGate(generation = 1L)
        val rootSource = gate.observe(trackedFlow(rootStarts, rootStops))
        val nestedSource = gate.observe(trackedFlow(nestedStarts, nestedStops))

        lateinit var activity: TestOwner
        lateinit var host: SessionPresentationLifecycleHost
        composeRule.runOnUiThread {
            activity = TestOwner()
            host = SessionPresentationLifecycleHost()
            activity.moveTo(Lifecycle.State.RESUMED)
            host.attach(activity)
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides host) {
                val root by rootSource.collectAsStateWithLifecycle(initialValue = 0)
                val nested by nestedSource.collectAsStateWithLifecycle(initialValue = 0)
                Text("$root:$nested")
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            rootStarts.get() == 1 && nestedStarts.get() == 1
        }
        composeRule.onNodeWithText("1:1").assertExists()
        assertEquals(2, gate.snapshot().activeObservations)

        composeRule.runOnUiThread { host.pauseForQuiescence() }
        runBlocking { withTimeout(5_000) { gate.awaitQuiescence() } }
        assertEquals(DatabaseOperationGate.State.QUIESCING, gate.snapshot().state)
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(1, rootStops.get())
        assertEquals(1, nestedStops.get())

        gate.resumeAfterAbortedQuiescence()
        composeRule.runOnUiThread { host.resumeAfterAbortedQuiescence() }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            rootStarts.get() == 2 && nestedStarts.get() == 2
        }
        composeRule.onNodeWithText("1:1").assertExists()
        assertEquals(2, gate.snapshot().activeObservations)

        composeRule.runOnUiThread { host.detach(activity) }
        runBlocking { withTimeout(5_000) { gate.awaitQuiescence() } }
        assertEquals(0, gate.snapshot().activeObservations)
        assertEquals(2, rootStops.get())
        assertEquals(2, nestedStops.get())
    }

    private fun trackedFlow(starts: AtomicInteger, stops: AtomicInteger): Flow<Int> = flow {
        starts.incrementAndGet()
        try {
            emit(1)
            awaitCancellation()
        } finally {
            stops.incrementAndGet()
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
