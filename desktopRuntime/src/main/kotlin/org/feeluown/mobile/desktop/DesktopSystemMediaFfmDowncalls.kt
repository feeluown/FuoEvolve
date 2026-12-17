package org.feeluown.mobile.desktop

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout

internal object DesktopSystemMediaFfmDowncalls {
    private val registered = mutableListOf<DesktopMpvFfmDowncall>()

    private fun downcall(symbol: String, descriptor: FunctionDescriptor): DesktopMpvFfmDowncall =
        DesktopMpvFfmDowncall(symbol, descriptor).also(registered::add)

    val create = downcall(
        "fuo_media_create",
        FunctionDescriptor.of(
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
        ),
    )

    val updateState = downcall(
        "fuo_media_update_state",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_DOUBLE,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_LONG,
        ),
    )

    val updateMetadata = downcall(
        "fuo_media_update_metadata",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
        ),
    )

    val clearMetadata = downcall(
        "fuo_media_clear_metadata",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG),
    )

    val waitEvent = downcall(
        "fuo_media_wait_event",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
        ),
    )

    val destroy = downcall(
        "fuo_media_destroy",
        FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG),
    )

    val all: List<DesktopMpvFfmDowncall>
        get() = registered.toList()
}
