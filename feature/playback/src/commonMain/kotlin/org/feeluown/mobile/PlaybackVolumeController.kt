package org.feeluown.mobile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Applies the persisted app-level volume to the playback engine and writes debounced changes back
 * to settings. The playback engine/session remains the authoritative live volume for UI rendering.
 */
internal class PlaybackVolumeController(
    private val playbackEngine: PlaybackEngine,
    private val settings: PlaybackSettingsPort,
    private val scope: CoroutineScope,
    private val persistDebounceMs: Long = PLAYBACK_VOLUME_PERSIST_DEBOUNCE_MS,
) {
    private var persistJob: Job? = null
    private var lastPersistedVolume = DEFAULT_PLAYBACK_VOLUME

    fun start() {
        scope.launch {
            val initialSettings = settings.awaitSettings()
            val initialVolume = normalizePlaybackVolume(initialSettings.playbackVolume)
            lastPersistedVolume = initialVolume
            var awaitingInitialState =
                normalizePlaybackVolume(playbackEngine.state.value.volume) != initialVolume
            val applied = runCatching { playbackEngine.setVolume(initialVolume) }.isSuccess
            if (!applied) awaitingInitialState = false
            playbackEngine.state
                .map { normalizePlaybackVolume(it.volume) }
                .distinctUntilChanged()
                .collect { volume ->
                    if (awaitingInitialState) {
                        if (volume == initialVolume) awaitingInitialState = false
                        return@collect
                    }
                    persistJob?.cancel()
                    if (volume == lastPersistedVolume) return@collect
                    persistJob = launch {
                        if (persistDebounceMs > 0L) delay(persistDebounceMs)
                        runCatching { settings.storePlaybackVolume(volume) }
                            .onSuccess { lastPersistedVolume = volume }
                    }
                }
        }
    }
}

internal const val PLAYBACK_VOLUME_PERSIST_DEBOUNCE_MS = 200L
