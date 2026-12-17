package org.feeluown.mobile.nucleus

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * Synchronous bridge between the application-level `windowVisible` flag and the window-scoped
 * Compose composition. Updating visibility synchronously ensures `ON_STOP` fires before the native
 * window hides and pauses Compose frame delivery.
 */
internal class DesktopWindowVisibilityController(
    initialVisible: Boolean = true,
) {
    private val listeners = mutableListOf<(Boolean) -> Unit>()

    var visible: Boolean = initialVisible
        private set

    fun setVisible(visible: Boolean) {
        if (this.visible == visible) return
        this.visible = visible
        listeners.toList().forEach { listener -> listener(visible) }
    }

    fun addListener(listener: (Boolean) -> Unit): AutoCloseable {
        listeners += listener
        listener(visible)
        return AutoCloseable { listeners -= listener }
    }
}

/**
 * Wraps the Tao window's [Lifecycle] and caps its state at [Lifecycle.State.CREATED] whenever the
 * window is hidden to the system tray (`visible = false`), so lifecycle-aware hosts such as
 * `AppFeedbackHost` receive `ON_STOP` immediately on hide and drop background feedback while hidden.
 */
internal class DesktopWindowLifecycleOwner(
    private val parentLifecycle: Lifecycle,
    initialVisible: Boolean = true,
) : LifecycleOwner {
    private val registry = LifecycleRegistry.createUnsafe(this)
    private var windowVisible: Boolean = initialVisible
    private var disposed: Boolean = false

    private val parentObserver = LifecycleEventObserver { _, _ ->
        syncLifecycleState()
    }

    override val lifecycle: Lifecycle
        get() = registry

    init {
        parentLifecycle.addObserver(parentObserver)
        syncLifecycleState()
    }

    fun setWindowVisible(visible: Boolean) {
        if (windowVisible == visible) return
        windowVisible = visible
        syncLifecycleState()
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        parentLifecycle.removeObserver(parentObserver)
        moveToState(Lifecycle.State.DESTROYED)
    }

    private fun syncLifecycleState() {
        if (disposed) return
        val parentState = parentLifecycle.currentState
        val targetState = when {
            parentState == Lifecycle.State.DESTROYED -> Lifecycle.State.DESTROYED
            windowVisible -> parentState
            parentState.isAtLeast(Lifecycle.State.CREATED) -> Lifecycle.State.CREATED
            else -> parentState
        }
        moveToState(targetState)
    }

    private fun moveToState(targetState: Lifecycle.State) {
        val currentState = registry.currentState
        if (currentState == Lifecycle.State.DESTROYED || currentState == targetState) return
        if (targetState == Lifecycle.State.DESTROYED && currentState == Lifecycle.State.INITIALIZED) {
            registry.currentState = Lifecycle.State.CREATED
        }
        registry.currentState = targetState
    }
}
