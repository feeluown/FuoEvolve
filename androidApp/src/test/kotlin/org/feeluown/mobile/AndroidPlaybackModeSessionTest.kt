package org.feeluown.mobile

import androidx.media3.common.Player
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidPlaybackModeSessionTest {
    @Test
    fun repeatModeMapsRoundTripBetweenFuoAndMedia3() {
        assertEquals(Player.REPEAT_MODE_OFF, repeatModeToMedia3(RepeatMode.OFF))
        assertEquals(Player.REPEAT_MODE_ONE, repeatModeToMedia3(RepeatMode.SINGLE))
        assertEquals(Player.REPEAT_MODE_ALL, repeatModeToMedia3(RepeatMode.QUEUE))

        assertEquals(RepeatMode.OFF, media3ToRepeatMode(Player.REPEAT_MODE_OFF))
        assertEquals(RepeatMode.SINGLE, media3ToRepeatMode(Player.REPEAT_MODE_ONE))
        assertEquals(RepeatMode.QUEUE, media3ToRepeatMode(Player.REPEAT_MODE_ALL))
        assertNull(media3ToRepeatMode(-1))
    }

    @Test
    fun nextRepeatModeCyclesOffQueueSingleOff() {
        assertEquals(RepeatMode.QUEUE, nextFuoRepeatMode(RepeatMode.OFF))
        assertEquals(RepeatMode.SINGLE, nextFuoRepeatMode(RepeatMode.QUEUE))
        assertEquals(RepeatMode.OFF, nextFuoRepeatMode(RepeatMode.SINGLE))
    }
}
