package org.feeluown.mobile.nucleus

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopWindowLifecycleOwnerTest {
    private class TestLifecycleOwner : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle
            get() = registry
    }

    @Test
    fun hidingWindowStopsLifecycleSynchronouslyEvenWhenParentStaysStarted() {
        val parent = TestLifecycleOwner()
        parent.registry.currentState = Lifecycle.State.RESUMED
        val controller = DesktopWindowVisibilityController(initialVisible = true)
        val owner = DesktopWindowLifecycleOwner(
            parentLifecycle = parent.lifecycle,
            initialVisible = controller.visible,
        )
        val binding = controller.addListener(owner::setWindowVisible)
        val events = mutableListOf<Lifecycle.Event>()
        owner.lifecycle.addObserver(
            LifecycleEventObserver { _, event -> events += event },
        )
        events.clear()

        assertEquals(Lifecycle.State.RESUMED, owner.lifecycle.currentState)

        // Closing to tray hides the window while Tao's parent lifecycle only drops to STARTED.
        controller.setVisible(false)
        assertEquals(Lifecycle.State.CREATED, owner.lifecycle.currentState)
        assertEquals(listOf(Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP), events)

        // Subsequent parent focus/start changes while hidden must stay capped at CREATED.
        parent.registry.currentState = Lifecycle.State.STARTED
        assertEquals(Lifecycle.State.CREATED, owner.lifecycle.currentState)
        parent.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(Lifecycle.State.CREATED, owner.lifecycle.currentState)

        // Reopening the window restores the parent's active lifecycle state.
        events.clear()
        controller.setVisible(true)
        assertEquals(Lifecycle.State.RESUMED, owner.lifecycle.currentState)
        assertEquals(listOf(Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME), events)

        binding.close()
        owner.dispose()
        assertEquals(Lifecycle.State.DESTROYED, owner.lifecycle.currentState)
    }

    @Test
    fun disposeFromInitializedTransitionsCleanlyToDestroyed() {
        val parent = TestLifecycleOwner()
        val owner = DesktopWindowLifecycleOwner(
            parentLifecycle = parent.lifecycle,
            initialVisible = false,
        )

        assertEquals(Lifecycle.State.INITIALIZED, owner.lifecycle.currentState)

        owner.dispose()
        assertEquals(Lifecycle.State.DESTROYED, owner.lifecycle.currentState)
    }
}
