package org.feeluown.mobile.playback.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.feeluown.mobile.playback.api.PlaybackSessionStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackRuntimeVolumeTest {
    @Test
    fun clampsVolumeAndIgnoresNonFiniteValues() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = RecordingEngine()
        val runtime = DefaultPlaybackRuntime(
            engine = engine,
            overlay = MutableStateFlow(PlaybackRuntimeOverlay()),
            queueActions = NoOpQueueActions(),
            scope = scope,
        )

        runtime.setVolume(0.35)
        assertEquals(listOf(0.35), engine.requestedVolumes)
        assertEquals(0.35, engine.state.value.volume)
        assertEquals(0.35, runtime.state.value.volume)

        runtime.setVolume(1.5)
        assertEquals(1.0, engine.requestedVolumes.last())
        runtime.setVolume(-2.0)
        assertEquals(0.0, engine.requestedVolumes.last())

        val requestCount = engine.requestedVolumes.size
        runtime.setVolume(Double.NaN)
        runtime.setVolume(Double.POSITIVE_INFINITY)
        assertEquals(requestCount, engine.requestedVolumes.size)
        scope.cancel()
    }

    private class RecordingEngine : PlaybackRuntimeEngine {
        val mutableState = MutableStateFlow(
            PlaybackRuntimeEngineState(status = PlaybackSessionStatus.Playing),
        )
        override val state = mutableState
        val requestedVolumes = mutableListOf<Double>()

        override fun pause() = Unit
        override fun resume() = Unit
        override fun setVolume(volume: Double) {
            requestedVolumes += volume
            mutableState.value = mutableState.value.copy(volume = volume)
        }
    }

    private class NoOpQueueActions : PlaybackRuntimeQueueActions {
        override fun startCurrent() = Unit
        override fun previous() = Unit
        override fun next() = Unit
    }
}
