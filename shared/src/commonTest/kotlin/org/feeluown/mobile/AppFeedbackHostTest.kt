package org.feeluown.mobile

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class AppFeedbackHostTest {
    private class FakeLifecycleOwner : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle
            get() = registry
    }

    @Test
    fun dropsAndDismissesFeedbackWhileLifecycleIsStopped() = runTest {
        val owner = FakeLifecycleOwner()
        owner.registry.currentState = Lifecycle.State.CREATED
        val feedback = MutableStateFlow<String?>(null)
        val dismissed = mutableListOf<String>()
        val collected = mutableListOf<String>()

        val job = launch {
            feedback
                .toSnackbarFeedbackEvents(owner.lifecycle) { message ->
                    dismissed += message
                    if (feedback.value == message) feedback.value = null
                }
                .collect { event -> collected += event.message }
        }
        testScheduler.runCurrent()

        feedback.value = "正在播放：Song 1"
        testScheduler.runCurrent()
        feedback.value = "正在播放：Song 2"
        testScheduler.runCurrent()

        assertEquals(emptyList(), collected)
        assertEquals(listOf("正在播放：Song 1", "正在播放：Song 2"), dismissed)
        assertEquals(null, feedback.value)

        owner.registry.currentState = Lifecycle.State.STARTED
        feedback.value = "正在播放：Song 3"
        testScheduler.runCurrent()

        assertEquals(listOf("正在播放：Song 3"), collected)
        assertEquals("正在播放：Song 3", feedback.value)

        job.cancel()
    }
}
