package org.feeluown.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidPlaybackDiagnosticsTest {
    @Test
    fun bufferTargetsAreOrderedAndRecoveryIsMoreConservative() {
        with(AndroidAudioBufferPolicy) {
            assertTrue(START_BUFFER_MS > 0)
            assertTrue(REBUFFER_MS > START_BUFFER_MS)
            assertTrue(MIN_BUFFER_MS >= REBUFFER_MS)
            assertTrue(MAX_BUFFER_MS >= MIN_BUFFER_MS)
        }
    }

    @Test
    fun recordsStartupAndCountsEachRebufferOnce() {
        val tracker = AndroidPlaybackDiagnostics()
        assertNull(tracker.update("a", 100, playing = false, waiting = true))
        val startup = tracker.update("a", 2100, playing = true, waiting = false)
        assertEquals(AndroidPlaybackDiagnostics.Kind.Startup, startup?.kind)
        assertEquals(2000L, startup?.durationMs)
        val start = tracker.update("a", 4000, playing = false, waiting = true)
        assertEquals(AndroidPlaybackDiagnostics.Kind.RebufferStarted, start?.kind)
        assertEquals(1, start?.rebufferCount)
        assertNull(tracker.update("a", 5000, playing = false, waiting = true))
        val end = tracker.update("a", 7000, playing = true, waiting = false)
        assertEquals(AndroidPlaybackDiagnostics.Kind.RebufferEnded, end?.kind)
        assertEquals(3000L, end?.totalRebufferMs)
    }

    @Test
    fun pauseInterruptsRebufferWithoutCountingPausedTime() {
        val tracker = AndroidPlaybackDiagnostics()
        tracker.update("a", 0, playing = true, waiting = false)
        tracker.update("a", 1000, playing = false, waiting = true)
        val interrupted = tracker.update("a", 2000, playing = false, waiting = false)
        assertEquals(AndroidPlaybackDiagnostics.Kind.RebufferInterrupted, interrupted?.kind)
        assertEquals(1000L, interrupted?.totalRebufferMs)
        assertNull(tracker.update("a", 9000, playing = true, waiting = false))
    }

    @Test
    fun seekBufferingDoesNotCountAsNetworkRebuffer() {
        val tracker = AndroidPlaybackDiagnostics()
        tracker.update("a", 0, playing = true, waiting = false)
        tracker.onSeek("a")
        assertNull(tracker.update("a", 100, playing = false, waiting = true))
        assertNull(tracker.update("a", 200, playing = true, waiting = false))
        assertEquals(1, tracker.update("a", 300, playing = false, waiting = true)?.rebufferCount)
    }

    @Test
    fun newItemDoesNotInheritPreviousRebufferCounters() {
        val tracker = AndroidPlaybackDiagnostics()
        tracker.update("a", 0, playing = true, waiting = false)
        tracker.update("a", 100, playing = false, waiting = true)
        tracker.update("a", 200, playing = true, waiting = false)
        tracker.update("b", 300, playing = false, waiting = true)
        val next = tracker.update("b", 400, playing = true, waiting = false)
        assertEquals(AndroidPlaybackDiagnostics.Kind.Startup, next?.kind)
        assertEquals(0, next?.rebufferCount)
        assertEquals(0L, next?.totalRebufferMs)
    }
}
