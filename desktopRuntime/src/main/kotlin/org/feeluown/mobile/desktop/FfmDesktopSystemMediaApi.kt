package org.feeluown.mobile.desktop

import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import org.feeluown.mobile.AppLogger
import org.feeluown.mobile.RepeatMode

sealed interface DesktopSystemMediaEvent {
    data object Play : DesktopSystemMediaEvent
    data object Pause : DesktopSystemMediaEvent
    data object Toggle : DesktopSystemMediaEvent
    data object Stop : DesktopSystemMediaEvent
    data object Next : DesktopSystemMediaEvent
    data object Previous : DesktopSystemMediaEvent
    data class SeekTo(val positionMs: Long) : DesktopSystemMediaEvent
    data class SeekBy(val offsetMs: Long) : DesktopSystemMediaEvent
    data class SetVolume(val volume: Double) : DesktopSystemMediaEvent
    data class SetRepeatMode(val mode: RepeatMode) : DesktopSystemMediaEvent
    data class SetShuffleEnabled(val enabled: Boolean) : DesktopSystemMediaEvent
    data object Raise : DesktopSystemMediaEvent
    data object Quit : DesktopSystemMediaEvent
    data class OpenUri(val uri: String) : DesktopSystemMediaEvent
}

data class DesktopSystemMediaStateUpdate(
    val status: Int,
    val positionMs: Long,
    val durationMs: Long,
    val volume: Double,
    val hasTrack: Boolean,
    val canPlay: Boolean,
    val canPause: Boolean,
    val canNext: Boolean,
    val canPrevious: Boolean,
    val repeatMode: RepeatMode,
    val shuffleEnabled: Boolean,
    val canChangePlaybackMode: Boolean,
    val queueIndex: Long,
    val queueCount: Long,
)

data class DesktopSystemMediaMetadataUpdate(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUrl: String,
)

interface DesktopSystemMediaApi {
    fun isAvailable(): Boolean
    fun create(dbusName: String, displayName: String, desktopEntry: String): Long
    fun updateState(handle: Long, state: DesktopSystemMediaStateUpdate): Boolean
    fun updateMetadata(handle: Long, metadata: DesktopSystemMediaMetadataUpdate): Boolean
    fun clearMetadata(handle: Long): Boolean
    fun waitEvent(handle: Long, timeoutMs: Int): WaitEventResult
    fun destroy(handle: Long)

    sealed interface WaitEventResult {
        data class Event(val event: DesktopSystemMediaEvent) : WaitEventResult
        data object Timeout : WaitEventResult
        data object Closed : WaitEventResult
    }

    companion object {
        const val STATUS_STOPPED = 0
        const val STATUS_PLAYING = 1
        const val STATUS_PAUSED = 2
        const val STATUS_LOADING = 3

        const val REPEAT_OFF = 0
        const val REPEAT_SINGLE = 1
        const val REPEAT_QUEUE = 2

        const val ACTION_PLAY = 1
        const val ACTION_PAUSE = 2
        const val ACTION_TOGGLE = 3
        const val ACTION_STOP = 4
        const val ACTION_NEXT = 5
        const val ACTION_PREVIOUS = 6
        const val ACTION_SEEK_TO = 7
        const val ACTION_SEEK_BY = 8
        const val ACTION_SET_VOLUME = 9
        const val ACTION_SET_REPEAT = 10
        const val ACTION_SET_SHUFFLE = 11
        const val ACTION_RAISE = 12
        const val ACTION_QUIT = 13
        const val ACTION_OPEN_URI = 14
    }
}

fun createDesktopFfmSystemMediaApi(): DesktopSystemMediaApi = FfmDesktopSystemMediaApi

private object FfmDesktopSystemMediaApi : DesktopSystemMediaApi {
    private val bindings by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching(::Bindings)
            .onFailure { AppLogger.w(LOG_TAG, "system media native library unavailable: ${it.message}") }
            .getOrNull()
    }

    override fun isAvailable(): Boolean = bindings != null

    override fun create(dbusName: String, displayName: String, desktopEntry: String): Long {
        val loaded = bindings ?: return 0L
        return Arena.ofConfined().use { arena ->
            val dbusSeg = arena.allocateFrom(dbusName)
            val displaySeg = arena.allocateFrom(displayName)
            val entrySeg = arena.allocateFrom(desktopEntry)
            loaded.createHandle.invokeExact(dbusSeg, displaySeg, entrySeg) as Long
        }
    }

    override fun updateState(handle: Long, state: DesktopSystemMediaStateUpdate): Boolean {
        val loaded = bindings ?: return false
        if (handle <= 0L) return false
        val result = loaded.updateStateHandle.invokeExact(
            handle,
            state.status,
            state.positionMs.coerceAtLeast(0L),
            state.durationMs.coerceAtLeast(0L),
            state.volume.coerceIn(0.0, 1.0),
            state.hasTrack.toFlag(),
            state.canPlay.toFlag(),
            state.canPause.toFlag(),
            state.canNext.toFlag(),
            state.canPrevious.toFlag(),
            state.repeatMode.toNativeRepeatMode(),
            state.shuffleEnabled.toFlag(),
            state.canChangePlaybackMode.toFlag(),
            state.queueIndex,
            state.queueCount,
        ) as Int
        return result == 0
    }

    override fun updateMetadata(handle: Long, metadata: DesktopSystemMediaMetadataUpdate): Boolean {
        val loaded = bindings ?: return false
        if (handle <= 0L) return false
        return Arena.ofConfined().use { arena ->
            val result = loaded.updateMetadataHandle.invokeExact(
                handle,
                arena.allocateFrom(metadata.trackId),
                arena.allocateFrom(metadata.title),
                arena.allocateFrom(metadata.artist),
                arena.allocateFrom(metadata.album),
                arena.allocateFrom(metadata.artworkUrl),
            ) as Int
            result == 0
        }
    }

    override fun clearMetadata(handle: Long): Boolean {
        val loaded = bindings ?: return false
        if (handle <= 0L) return false
        val result = loaded.clearMetadataHandle.invokeExact(handle) as Int
        return result == 0
    }

    override fun waitEvent(handle: Long, timeoutMs: Int): DesktopSystemMediaApi.WaitEventResult {
        val loaded = bindings ?: return DesktopSystemMediaApi.WaitEventResult.Closed
        if (handle <= 0L) return DesktopSystemMediaApi.WaitEventResult.Closed
        return Arena.ofConfined().use { arena ->
            val outValue = arena.allocate(ValueLayout.JAVA_LONG)
            val outText = arena.allocate(TEXT_BUFFER_BYTES, 1L)
            val action = loaded.waitEventHandle.invokeExact(
                handle,
                timeoutMs,
                outValue,
                outText,
                TEXT_BUFFER_BYTES,
            ) as Int
            when {
                action < 0 -> DesktopSystemMediaApi.WaitEventResult.Closed
                action == 0 -> DesktopSystemMediaApi.WaitEventResult.Timeout
                else -> {
                    val value = outValue.get(ValueLayout.JAVA_LONG, 0L)
                    val text = if (action == DesktopSystemMediaApi.ACTION_OPEN_URI) {
                        outText.getString(0L)
                    } else {
                        ""
                    }
                    decodeDesktopSystemMediaEvent(action, value, text)
                        ?.let(DesktopSystemMediaApi.WaitEventResult::Event)
                        ?: DesktopSystemMediaApi.WaitEventResult.Timeout
                }
            }
        }
    }

    override fun destroy(handle: Long) {
        val loaded = bindings ?: return
        if (handle <= 0L) return
        loaded.destroyHandle.invokeExact(handle)
    }

    private class Bindings {
        val createHandle: MethodHandle
        val updateStateHandle: MethodHandle
        val updateMetadataHandle: MethodHandle
        val clearMetadataHandle: MethodHandle
        val waitEventHandle: MethodHandle
        val destroyHandle: MethodHandle

        init {
            val library = resolveDesktopSystemMediaLibrary()
                ?: throw UnsatisfiedLinkError(
                    "Desktop system media library was not found in packaged resources " +
                        "or development build output",
                )
            System.load(library.absolutePath)
            val linker = Linker.nativeLinker()
            val lookup = SymbolLookup.loaderLookup()

            fun bind(downcall: DesktopMpvFfmDowncall): MethodHandle {
                val symbol = lookup.find(downcall.symbol).orElseThrow {
                    UnsatisfiedLinkError(
                        "Missing FFM symbol ${downcall.symbol} in the system media library",
                    )
                }
                return linker.downcallHandle(symbol, downcall.descriptor)
            }

            createHandle = bind(DesktopSystemMediaFfmDowncalls.create)
            updateStateHandle = bind(DesktopSystemMediaFfmDowncalls.updateState)
            updateMetadataHandle = bind(DesktopSystemMediaFfmDowncalls.updateMetadata)
            clearMetadataHandle = bind(DesktopSystemMediaFfmDowncalls.clearMetadata)
            waitEventHandle = bind(DesktopSystemMediaFfmDowncalls.waitEvent)
            destroyHandle = bind(DesktopSystemMediaFfmDowncalls.destroy)
            AppLogger.i(LOG_TAG, "loaded FFM system media library ${library.absolutePath}")
        }
    }
}

internal fun decodeDesktopSystemMediaEvent(
    action: Int,
    value: Long,
    text: String = "",
): DesktopSystemMediaEvent? = when (action) {
    DesktopSystemMediaApi.ACTION_PLAY -> DesktopSystemMediaEvent.Play
    DesktopSystemMediaApi.ACTION_PAUSE -> DesktopSystemMediaEvent.Pause
    DesktopSystemMediaApi.ACTION_TOGGLE -> DesktopSystemMediaEvent.Toggle
    DesktopSystemMediaApi.ACTION_STOP -> DesktopSystemMediaEvent.Stop
    DesktopSystemMediaApi.ACTION_NEXT -> DesktopSystemMediaEvent.Next
    DesktopSystemMediaApi.ACTION_PREVIOUS -> DesktopSystemMediaEvent.Previous
    DesktopSystemMediaApi.ACTION_SEEK_TO -> DesktopSystemMediaEvent.SeekTo(value.coerceAtLeast(0L))
    DesktopSystemMediaApi.ACTION_SEEK_BY -> DesktopSystemMediaEvent.SeekBy(value)
    DesktopSystemMediaApi.ACTION_SET_VOLUME -> {
        val volume = Double.fromBits(value)
        if (volume.isFinite()) DesktopSystemMediaEvent.SetVolume(volume.coerceIn(0.0, 1.0)) else null
    }
    DesktopSystemMediaApi.ACTION_SET_REPEAT -> {
        when (value.toInt()) {
            DesktopSystemMediaApi.REPEAT_OFF -> DesktopSystemMediaEvent.SetRepeatMode(RepeatMode.OFF)
            DesktopSystemMediaApi.REPEAT_SINGLE -> DesktopSystemMediaEvent.SetRepeatMode(RepeatMode.SINGLE)
            DesktopSystemMediaApi.REPEAT_QUEUE -> DesktopSystemMediaEvent.SetRepeatMode(RepeatMode.QUEUE)
            else -> null
        }
    }
    DesktopSystemMediaApi.ACTION_SET_SHUFFLE -> DesktopSystemMediaEvent.SetShuffleEnabled(value != 0L)
    DesktopSystemMediaApi.ACTION_RAISE -> DesktopSystemMediaEvent.Raise
    DesktopSystemMediaApi.ACTION_QUIT -> DesktopSystemMediaEvent.Quit
    DesktopSystemMediaApi.ACTION_OPEN_URI -> text.takeIf(String::isNotBlank)?.let(DesktopSystemMediaEvent::OpenUri)
    else -> null
}

internal fun RepeatMode.toNativeRepeatMode(): Int = when (this) {
    RepeatMode.OFF -> DesktopSystemMediaApi.REPEAT_OFF
    RepeatMode.SINGLE -> DesktopSystemMediaApi.REPEAT_SINGLE
    RepeatMode.QUEUE -> DesktopSystemMediaApi.REPEAT_QUEUE
}

private fun Boolean.toFlag(): Int = if (this) 1 else 0

internal fun resolveDesktopSystemMediaLibrary(): File? {
    val libraryName = when {
        isDesktopWindows() -> "fuoevolve_system_media.dll"
        isDesktopMac() -> "libfuoevolve_system_media.dylib"
        else -> "libfuoevolve_system_media.so"
    }
    val resourcesDir = System.getProperty("compose.application.resources.dir")
        ?.takeIf(String::isNotBlank)
        ?.let(::File)
    val userDir = File(System.getProperty("user.dir").orEmpty().ifBlank { "." })
    return buildList {
        resourcesDir?.let { add(File(it, "native/media/$libraryName")) }
        add(File(userDir, "desktopApp/native/system-media/target/release/$libraryName"))
        add(File(userDir, "desktopApp/build/native/system-media/$libraryName"))
        add(File(userDir, "build/native/system-media/$libraryName"))
    }.firstOrNull(File::isFile)
}

private const val TEXT_BUFFER_BYTES = 4_096L
private const val LOG_TAG = "DesktopSystemMedia"
