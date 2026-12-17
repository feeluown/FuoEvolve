package org.feeluown.mobile.nucleus

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.feeluown.mobile.RepeatMode
import org.feeluown.mobile.core.model.TrackRef
import org.feeluown.mobile.desktop.DesktopSystemMediaApi
import org.feeluown.mobile.desktop.DesktopSystemMediaEvent
import org.feeluown.mobile.desktop.DesktopSystemMediaMetadataUpdate
import org.feeluown.mobile.desktop.DesktopSystemMediaStateUpdate
import org.feeluown.mobile.playback.api.PlaybackSession
import org.feeluown.mobile.playback.api.PlaybackSessionState
import org.feeluown.mobile.playback.api.PlaybackSessionStatus

class NucleusSystemMediaSessionTest {
    @Test
    fun publishesRepeatAndShuffleStateAndAppliesIncomingControlEvents() {
        val fakeSession = FakePlaybackSession(
            PlaybackSessionState(
                status = PlaybackSessionStatus.Playing,
                currentTrack = TrackRef(
                    id = "netease:1",
                    title = "Song",
                    artists = "Artist",
                    album = "Album",
                    source = "netease",
                    durationMs = 180_000L,
                ),
                durationMs = 180_000L,
                repeatMode = RepeatMode.SINGLE,
                shuffleEnabled = true,
                canChangePlaybackMode = true,
                canGoNext = true,
                canGoPrevious = true,
            ),
        )
        val fakeApi = FakeDesktopSystemMediaApi()

        NucleusSystemMediaSession(
            playbackSession = fakeSession,
            onRaise = {},
            onQuit = {},
            onOpenUri = {},
            api = fakeApi,
        ).use { session ->
            assertTrue(fakeApi.stateUpdates.isNotEmpty())
            val initial = fakeApi.stateUpdates.first()
            assertEquals(RepeatMode.SINGLE, initial.repeatMode)
            assertEquals(true, initial.shuffleEnabled)
            assertEquals(true, initial.canChangePlaybackMode)

            session.handleEvent(DesktopSystemMediaEvent.SetRepeatMode(RepeatMode.OFF))
            session.handleEvent(DesktopSystemMediaEvent.SetShuffleEnabled(false))

            assertEquals(listOf(RepeatMode.OFF), fakeSession.repeatModeCalls)
            assertEquals(listOf(false), fakeSession.shuffleCalls)
        }
        assertTrue(fakeApi.destroyed)
    }

    private class FakePlaybackSession(initialState: PlaybackSessionState) : PlaybackSession {
        val mutableState = MutableStateFlow(initialState)
        override val state: StateFlow<PlaybackSessionState> = mutableState
        val repeatModeCalls = mutableListOf<RepeatMode>()
        val shuffleCalls = mutableListOf<Boolean>()

        override fun toggle() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun previous() = Unit
        override fun next() = Unit
        override fun setRepeatMode(mode: RepeatMode) {
            repeatModeCalls += mode
            mutableState.value = mutableState.value.copy(repeatMode = mode)
        }
        override fun setShuffleEnabled(enabled: Boolean) {
            shuffleCalls += enabled
            mutableState.value = mutableState.value.copy(shuffleEnabled = enabled)
        }
    }

    private class FakeDesktopSystemMediaApi : DesktopSystemMediaApi {
        val stateUpdates = mutableListOf<DesktopSystemMediaStateUpdate>()
        val metadataUpdates = mutableListOf<DesktopSystemMediaMetadataUpdate>()
        private val events = LinkedBlockingQueue<DesktopSystemMediaEvent>()
        @Volatile
        var destroyed = false

        override fun isAvailable(): Boolean = true
        override fun create(dbusName: String, displayName: String, desktopEntry: String): Long = 1L
        override fun updateState(handle: Long, state: DesktopSystemMediaStateUpdate): Boolean {
            stateUpdates += state
            return true
        }
        override fun updateMetadata(handle: Long, metadata: DesktopSystemMediaMetadataUpdate): Boolean {
            metadataUpdates += metadata
            return true
        }
        override fun clearMetadata(handle: Long): Boolean = true
        override fun waitEvent(handle: Long, timeoutMs: Int): DesktopSystemMediaApi.WaitEventResult {
            if (destroyed) return DesktopSystemMediaApi.WaitEventResult.Closed
            val event = events.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            return when {
                event != null -> DesktopSystemMediaApi.WaitEventResult.Event(event)
                destroyed -> DesktopSystemMediaApi.WaitEventResult.Closed
                else -> DesktopSystemMediaApi.WaitEventResult.Timeout
            }
        }
        override fun destroy(handle: Long) {
            destroyed = true
        }
    }
}
