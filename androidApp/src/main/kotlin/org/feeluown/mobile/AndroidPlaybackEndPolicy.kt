package org.feeluown.mobile

internal fun shouldPauseAtAndroidLogicalTrackEnd(
    isFinalPart: Boolean,
    stopAfterCurrentTrack: Boolean,
    singleTrackRepeatEnabled: Boolean,
): Boolean = isFinalPart && (stopAfterCurrentTrack || singleTrackRepeatEnabled)
