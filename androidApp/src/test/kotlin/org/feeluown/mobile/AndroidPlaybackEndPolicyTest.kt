package org.feeluown.mobile

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidPlaybackEndPolicyTest {
    @Test
    fun singleRepeatHoldsAtLogicalTrackBoundaryButNotBetweenParts() {
        assertFalse(shouldPauseAtAndroidLogicalTrackEnd(false, false, true))
        assertTrue(shouldPauseAtAndroidLogicalTrackEnd(true, false, true))
    }

    @Test
    fun disablingSingleRepeatRestoresLookaheadUnlessSleepTimerRequiresStop() {
        assertFalse(shouldPauseAtAndroidLogicalTrackEnd(true, false, false))
        assertTrue(shouldPauseAtAndroidLogicalTrackEnd(true, true, false))
        assertFalse(shouldPauseAtAndroidLogicalTrackEnd(false, true, true))
    }
}
