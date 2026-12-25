package org.feeluown.mobile

interface IosRemoteCommandHandler {
    fun play()
    fun pause()
    fun toggle()
    fun stop()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    fun setRepeatMode(mode: String)
    fun setShuffleEnabled(enabled: Boolean)
    fun toggleFavorite() = Unit
}

interface IosAudioOutput {
    fun setPauseOnOtherAppPlayback(enabled: Boolean)
    fun play(url: String, headers: Map<String, String>, title: String, artists: String, album: String)
    fun setVolume(volume: Double) = Unit
    fun pause()
    fun resume()
    fun stop()
    fun seekTo(positionMs: Long)
    fun playbackStatus(): String
    fun positionMs(): Long
    fun durationMs(): Long
    fun bufferedMs(): Long
    fun errorMessage(): String?
    fun audioFormatInfo(): AudioFormatInfo?
    fun setRemoteCommandHandler(handler: IosRemoteCommandHandler?) = Unit
    fun updateSystemMediaState(
        canGoNext: Boolean,
        canGoPrevious: Boolean,
        repeatMode: String,
        shuffleEnabled: Boolean,
        canChangePlaybackMode: Boolean,
        isFavorite: Boolean = false,
        canToggleFavorite: Boolean = false,
    ) = Unit
}
