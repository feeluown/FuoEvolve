package org.feeluown.mobile.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.feeluown.mobile.RepeatMode

class DesktopSystemMediaApiTest {
    @Test
    fun repeatModeMapsToNativeConstants() {
        assertEquals(DesktopSystemMediaApi.REPEAT_OFF, RepeatMode.OFF.toNativeRepeatMode())
        assertEquals(DesktopSystemMediaApi.REPEAT_SINGLE, RepeatMode.SINGLE.toNativeRepeatMode())
        assertEquals(DesktopSystemMediaApi.REPEAT_QUEUE, RepeatMode.QUEUE.toNativeRepeatMode())
    }

    @Test
    fun decodeDesktopSystemMediaEventHandlesRepeatShuffleAndTransport() {
        assertEquals(
            DesktopSystemMediaEvent.SetRepeatMode(RepeatMode.OFF),
            decodeDesktopSystemMediaEvent(
                DesktopSystemMediaApi.ACTION_SET_REPEAT,
                DesktopSystemMediaApi.REPEAT_OFF.toLong(),
            ),
        )
        assertEquals(
            DesktopSystemMediaEvent.SetRepeatMode(RepeatMode.SINGLE),
            decodeDesktopSystemMediaEvent(
                DesktopSystemMediaApi.ACTION_SET_REPEAT,
                DesktopSystemMediaApi.REPEAT_SINGLE.toLong(),
            ),
        )
        assertEquals(
            DesktopSystemMediaEvent.SetRepeatMode(RepeatMode.QUEUE),
            decodeDesktopSystemMediaEvent(
                DesktopSystemMediaApi.ACTION_SET_REPEAT,
                DesktopSystemMediaApi.REPEAT_QUEUE.toLong(),
            ),
        )
        assertNull(decodeDesktopSystemMediaEvent(DesktopSystemMediaApi.ACTION_SET_REPEAT, 99L))
        assertEquals(
            DesktopSystemMediaEvent.SetShuffleEnabled(true),
            decodeDesktopSystemMediaEvent(DesktopSystemMediaApi.ACTION_SET_SHUFFLE, 1L),
        )
        assertEquals(
            DesktopSystemMediaEvent.SetShuffleEnabled(false),
            decodeDesktopSystemMediaEvent(DesktopSystemMediaApi.ACTION_SET_SHUFFLE, 0L),
        )
        assertEquals(
            DesktopSystemMediaEvent.SetVolume(0.75),
            decodeDesktopSystemMediaEvent(
                DesktopSystemMediaApi.ACTION_SET_VOLUME,
                0.75.toBits(),
            ),
        )
        assertEquals(
            DesktopSystemMediaEvent.OpenUri("fuo://play/123"),
            decodeDesktopSystemMediaEvent(
                DesktopSystemMediaApi.ACTION_OPEN_URI,
                0L,
                "fuo://play/123",
            ),
        )
    }
}
