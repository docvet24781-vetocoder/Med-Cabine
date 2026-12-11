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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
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
    fun quiescenceStopsComposeFlowCollectorAndAbortedQuiescenceRestartsIt() {
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        val source = flow {
            starts.incrementAndGet()
            try {
                emit(1)
                awaitCancellation()
            } finally {
                stops.incrementAndGet()
            }
        }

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
                val value by source.collectAsStateWithLifecycle(initialValue = 0)
                Text(value.toString())
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { starts.get() == 1 }
        composeRule.onNodeWithText("1").assertExists()

        composeRule.runOnUiThread { host.pauseForQuiescence() }
        composeRule.waitUntil(timeoutMillis = 5_000) { stops.get() == 1 }

        composeRule.runOnUiThread { host.resumeAfterAbortedQuiescence() }
        composeRule.waitUntil(timeoutMillis = 5_000) { starts.get() == 2 }
        composeRule.onNodeWithText("1").assertExists()

        composeRule.runOnUiThread { host.detach(activity) }
        composeRule.waitUntil(timeoutMillis = 5_000) { stops.get() == 2 }
        assertEquals(2, starts.get())
        assertEquals(2, stops.get())
    }

    private class TestOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            registry.currentState = state
        }
    }
}
