package org.feeluown.mobile

/** Audio-only player targets; the allocator byte threshold remains enabled for large formats. */
internal object AndroidAudioBufferPolicy {
    const val MIN_BUFFER_MS = 60_000
    const val MAX_BUFFER_MS = 120_000
    const val START_BUFFER_MS = 2_000
    const val REBUFFER_MS = 8_000
}

/** Main-thread, per-media-item QoE accounting, independent of Android clocks and player APIs. */
internal class AndroidPlaybackDiagnostics {
    enum class Kind { Startup, RebufferStarted, RebufferEnded, RebufferInterrupted }

    data class Event(
        val kind: Kind,
        val durationMs: Long,
        val rebufferCount: Int,
        val totalRebufferMs: Long,
    )

    private var itemId: String? = null
    private var started = false
    private var seeking = false
    private var waitingSince: Long? = null
    private var rebufferCount = 0
    private var totalRebufferMs = 0L

    private fun reset(id: String?) {
        itemId = id
        started = false
        seeking = false
        waitingSince = null
        rebufferCount = 0
        totalRebufferMs = 0
    }

    fun onSeek(id: String?) {
        if (id == null || id != itemId) return
        seeking = true
        waitingSince = null
    }

    fun update(itemId: String?, nowMs: Long, playing: Boolean, waiting: Boolean): Event? {
        if (this.itemId != itemId) reset(itemId)
        if (itemId == null) return null

        // A user seek is not network-induced rebuffering. Wait until playback resumes.
        if (seeking) {
            if (playing) seeking = false
            return null
        }

        if (waiting) {
            if (waitingSince != null) return null
            waitingSince = nowMs
            if (!started) return null
            rebufferCount++
            return event(Kind.RebufferStarted, 0)
        }

        val since = waitingSince
        waitingSince = null
        val elapsed = since?.let { (nowMs - it).coerceAtLeast(0L) } ?: 0L
        if (!started) {
            if (!playing) return null
            started = true
            return event(Kind.Startup, elapsed)
        }
        if (since == null) return null
        totalRebufferMs += elapsed
        return event(if (playing) Kind.RebufferEnded else Kind.RebufferInterrupted, elapsed)
    }

    private fun event(kind: Kind, durationMs: Long) =
        Event(kind, durationMs, rebufferCount, totalRebufferMs)
}
