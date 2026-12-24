@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.feeluown.mobile

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackVolumeControllerTest {
    @Test
    fun appliesInitialVolumeAndPersistsDebouncedChanges() = runTest {
        val engine = FakeEngine()
        val settings = FakeSettings(initialVolume = 0.4)
        val controller = PlaybackVolumeController(
            playbackEngine = engine,
            settings = settings,
            scope = backgroundScope,
            persistDebounceMs = 100L,
        )

        controller.start()
        runCurrent()

        assertEquals(listOf(0.4), engine.requestedVolumes)
        assertEquals(0.4, engine.state.value.volume)
        assertEquals(emptyList(), settings.storedVolumes)

        engine.applyVolume(0.75)
        runCurrent()
        advanceTimeBy(99L)
        assertEquals(emptyList(), settings.storedVolumes)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(0.75), settings.storedVolumes)

        engine.applyVolume(0.2)
        runCurrent()
        engine.applyVolume(0.3)
        runCurrent()
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(listOf(0.75, 0.3), settings.storedVolumes)
    }

    @Test
    fun staleEngineVolumeBeforeInitialApplyIsNotPersisted() = runTest {
        val engine = FakeEngine(updateStateOnSetVolume = false)
        val settings = FakeSettings(initialVolume = 0.4)
        val controller = PlaybackVolumeController(
            playbackEngine = engine,
            settings = settings,
            scope = backgroundScope,
            persistDebounceMs = 100L,
        )

        controller.start()
        runCurrent()
        advanceTimeBy(200L)
        runCurrent()

        assertEquals(listOf(0.4), engine.requestedVolumes)
        assertEquals(emptyList(), settings.storedVolumes)

        engine.applyVolume(0.4)
        runCurrent()
        assertEquals(emptyList(), settings.storedVolumes)

        engine.applyVolume(0.6)
        runCurrent()
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(listOf(0.6), settings.storedVolumes)
    }

    @Test
    fun revertingBeforeDebounceDoesNotPersistStaleVolume() = runTest {
        val engine = FakeEngine()
        val settings = FakeSettings(initialVolume = 0.4)
        val controller = PlaybackVolumeController(
            playbackEngine = engine,
            settings = settings,
            scope = backgroundScope,
            persistDebounceMs = 100L,
        )

        controller.start()
        runCurrent()

        engine.applyVolume(0.9)
        runCurrent()
        engine.applyVolume(0.4)
        runCurrent()
        advanceTimeBy(200L)
        runCurrent()

        assertEquals(emptyList(), settings.storedVolumes)
    }

    private class FakeEngine(
        private val updateStateOnSetVolume: Boolean = true,
    ) : PlaybackEngine {
        private val mutableState = MutableStateFlow(PlaybackState(volume = 1.0))
        override val state: StateFlow<PlaybackState> = mutableState.asStateFlow()
        val requestedVolumes = mutableListOf<Double>()

        fun applyVolume(volume: Double) {
            mutableState.value = mutableState.value.copy(volume = volume)
        }

        override fun setVolume(volume: Double) {
            val normalized = normalizePlaybackVolume(volume)
            requestedVolumes += normalized
            if (updateStateOnSetVolume) applyVolume(normalized)
        }

        override fun play(track: MusicTrack, payload: PlaybackPayload) = Unit
        override fun pause() = Unit
        override fun resume() = Unit
        override fun stop() = Unit
        override fun seekTo(positionMs: Long) = Unit
    }

    private class FakeSettings(initialVolume: Double) : PlaybackSettingsPort {
        private val mutableState = MutableStateFlow(
            PlaybackFeatureSettings(playbackVolume = initialVolume),
        )
        override val state: StateFlow<PlaybackFeatureSettings> = mutableState.asStateFlow()
        val storedVolumes = mutableListOf<Double>()

        override suspend fun awaitSettings(): PlaybackFeatureSettings = mutableState.value

        override suspend fun storePlaybackVolume(volume: Double) {
            storedVolumes += volume
            mutableState.value = mutableState.value.copy(playbackVolume = volume)
        }

        override suspend fun storeSmartReplacementSelections(value: Map<String, SmartReplacementSelection>) = Unit
        override suspend fun storeLyricsAssociations(value: Map<String, String>) = Unit
        override suspend fun storeLyricsAlignmentOffsetsMs(value: Map<String, Long>) = Unit
    }
}
