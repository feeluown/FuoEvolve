package org.feeluown.mobile.nucleus

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.feeluown.mobile.AppLogger
import org.feeluown.mobile.desktop.DesktopSystemMediaApi
import org.feeluown.mobile.desktop.DesktopSystemMediaEvent
import org.feeluown.mobile.desktop.DesktopSystemMediaMetadataUpdate
import org.feeluown.mobile.desktop.DesktopSystemMediaStateUpdate
import org.feeluown.mobile.desktop.createDesktopFfmSystemMediaApi
import org.feeluown.mobile.playback.api.PlaybackSession
import org.feeluown.mobile.playback.api.PlaybackSessionState
import org.feeluown.mobile.playback.api.PlaybackSessionStatus

internal class NucleusSystemMediaSession(
    private val playbackSession: PlaybackSession,
    private val onRaise: () -> Unit,
    private val onQuit: () -> Unit,
    private val onOpenUri: (String) -> Unit,
    private val api: DesktopSystemMediaApi = createDesktopFfmSystemMediaApi(),
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closed = AtomicBoolean(false)
    private val handle: Long
    private val eventThread: Thread?

    init {
        if (!api.isAvailable()) {
            handle = 0L
            eventThread = null
            AppLogger.w("SystemMediaSession", "Desktop native system media backend is unavailable")
        } else {
            val created = runCatching {
                api.create(
                    dbusName = "org.mpris.MediaPlayer2.FuoEvolve",
                    displayName = "FuoEvolve",
                    desktopEntry = "fuoevolve",
                )
            }.onFailure {
                AppLogger.w("SystemMediaSession", "Failed to create desktop system media session: ${it.message}")
            }.getOrDefault(0L)
            handle = created
            if (handle <= 0L) {
                eventThread = null
                AppLogger.w("SystemMediaSession", "Desktop system media backend returned an invalid handle")
            } else {
                publish(playbackSession.state.value, previous = null)
                scope.launch {
                    var previous = playbackSession.state.value
                    playbackSession.state.collect { current ->
                        publish(current, previous)
                        previous = current
                    }
                }
                eventThread = Thread(::pollEvents, "fuoevolve-system-media-events").apply {
                    isDaemon = true
                    start()
                }
                AppLogger.i("SystemMediaSession", "Desktop native system media integration enabled")
            }
        }
    }

    private fun pollEvents() {
        while (!closed.get()) {
            when (val result = runCatching { api.waitEvent(handle, EVENT_WAIT_TIMEOUT_MS) }.getOrElse {
                AppLogger.w("SystemMediaSession", "System media event wait failed: ${it.message}")
                DesktopSystemMediaApi.WaitEventResult.Closed
            }) {
                is DesktopSystemMediaApi.WaitEventResult.Event -> handleEvent(result.event)
                DesktopSystemMediaApi.WaitEventResult.Timeout -> Unit
                DesktopSystemMediaApi.WaitEventResult.Closed -> break
            }
        }
    }

    internal fun handleEvent(event: DesktopSystemMediaEvent) {
        when (event) {
            DesktopSystemMediaEvent.Play -> playbackSession.play()
            DesktopSystemMediaEvent.Pause -> playbackSession.pause()
            DesktopSystemMediaEvent.Toggle -> playbackSession.toggle()
            DesktopSystemMediaEvent.Next -> skipTrack(next = true)
            DesktopSystemMediaEvent.Previous -> skipTrack(next = false)
            DesktopSystemMediaEvent.Stop -> playbackSession.stop()
            is DesktopSystemMediaEvent.SeekBy -> seekTo(playbackSession.state.value.positionMs + event.offsetMs)
            is DesktopSystemMediaEvent.SeekTo -> seekTo(event.positionMs)
            is DesktopSystemMediaEvent.SetVolume -> {
                if (event.volume.isFinite()) playbackSession.setVolume(event.volume.coerceIn(0.0, 1.0))
            }
            is DesktopSystemMediaEvent.SetRepeatMode -> playbackSession.setRepeatMode(event.mode)
            is DesktopSystemMediaEvent.SetShuffleEnabled -> playbackSession.setShuffleEnabled(event.enabled)
            is DesktopSystemMediaEvent.OpenUri -> onOpenUri(event.uri)
            DesktopSystemMediaEvent.Raise -> onRaise()
            DesktopSystemMediaEvent.Quit -> onQuit()
        }
    }

    private fun skipTrack(next: Boolean) {
        val before = playbackSession.state.value
        if (next) {
            if (!before.canGoNext) return
            playbackSession.next()
        } else {
            if (!before.canGoPrevious) return
            playbackSession.previous()
        }
        preserveNonPlayingStatusAfterSkip(before.status)
    }

    private fun preserveNonPlayingStatusAfterSkip(status: PlaybackSessionStatus) {
        when (status) {
            PlaybackSessionStatus.Paused -> playbackSession.pause()
            PlaybackSessionStatus.Idle,
            PlaybackSessionStatus.Loading,
            PlaybackSessionStatus.Error,
            PlaybackSessionStatus.Ended -> playbackSession.stop()
            PlaybackSessionStatus.Playing -> Unit
        }
    }

    private fun seekTo(positionMs: Long) {
        val state = playbackSession.state.value
        val upperBound = state.durationMs.takeIf { it > 0L }
        val bounded = if (upperBound != null) {
            positionMs.coerceIn(0L, upperBound)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        playbackSession.seekTo(bounded)
    }

    private fun publish(current: PlaybackSessionState, previous: PlaybackSessionState?) {
        if (handle <= 0L || closed.get()) return

        if (previous == null || previous.currentTrack != current.currentTrack) {
            val track = current.currentTrack
            if (track != null) {
                api.updateMetadata(
                    handle,
                    DesktopSystemMediaMetadataUpdate(
                        trackId = track.id,
                        title = track.title,
                        artist = track.artists,
                        album = track.album,
                        artworkUrl = track.coverUrl.orEmpty(),
                    ),
                )
            } else {
                api.clearMetadata(handle)
            }
        }

        api.updateState(handle, current.toDesktopSystemMediaStateUpdate())
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scope.cancel()
        if (handle > 0L) {
            runCatching { api.destroy(handle) }
        }
        runCatching { eventThread?.join(500L) }
    }

    private companion object {
        const val EVENT_WAIT_TIMEOUT_MS = 250
    }
}

internal fun PlaybackSessionState.toDesktopSystemMediaStateUpdate(): DesktopSystemMediaStateUpdate {
    val hasTrack = currentTrack != null
    val resolvedDurationMs = durationMs.takeIf { it > 0L }
        ?: currentTrack?.durationMs?.takeIf { it > 0L }
        ?: 0L
    return DesktopSystemMediaStateUpdate(
        status = status.toNativeStatus(),
        positionMs = positionMs.coerceAtLeast(0L),
        durationMs = resolvedDurationMs,
        volume = volume.coerceIn(0.0, 1.0),
        hasTrack = hasTrack,
        canPlay = hasTrack,
        canPause = hasTrack && (
            status == PlaybackSessionStatus.Playing ||
                status == PlaybackSessionStatus.Paused ||
                status == PlaybackSessionStatus.Loading
            ),
        canNext = canGoNext,
        canPrevious = canGoPrevious,
        repeatMode = repeatMode,
        shuffleEnabled = shuffleEnabled,
        canChangePlaybackMode = canChangePlaybackMode,
        queueIndex = canonicalQueueIndex.toLong(),
        queueCount = canonicalQueueTracks.size.toLong(),
    )
}

private fun PlaybackSessionStatus.toNativeStatus(): Int = when (this) {
    PlaybackSessionStatus.Playing -> DesktopSystemMediaApi.STATUS_PLAYING
    PlaybackSessionStatus.Paused -> DesktopSystemMediaApi.STATUS_PAUSED
    PlaybackSessionStatus.Loading -> DesktopSystemMediaApi.STATUS_LOADING
    PlaybackSessionStatus.Idle,
    PlaybackSessionStatus.Error,
    PlaybackSessionStatus.Ended -> DesktopSystemMediaApi.STATUS_STOPPED
}
