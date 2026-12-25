package org.feeluown.mobile

import android.content.Context
import android.content.Intent
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet

@OptIn(UnstableApi::class)
class FuoPlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    @Volatile
    private var appVolume: Double = DEFAULT_PLAYBACK_VOLUME
    @Volatile
    private var appVolumeInitialized = false
    private var headphoneDisconnectMonitor: AndroidHeadphoneDisconnectMonitor? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var settingsJob: Job? = null
    private var playbackModeJob: Job? = null
    private var playbackFavoriteJob: Job? = null
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private val pendingLock = Any()
    private val pendingRequests = ArrayDeque<PlaybackRequest>()
    private var preloadingGeneration: Long? = null
    private val preparedItems = mutableMapOf<String, PreparedPlayback>()
    private var activePlayback: PreparedPlayback? = null
    private var activePlaybackHasReachedReady = false
    private var pendingPreloadError: String? = null
    private var stopAfterCurrentTrack = false
    private var holdAtCurrentEnd = false
    private var pausedAtMediaItemEnd = false
    private var colorOsTranslationAvailable = false
    // Playback resolution completes asynchronously. A disconnect (or pause command) must stop
    // its eventual play() call, not just pause the currently prepared ExoPlayer instance.
    private var pauseRequestedDuringLoad = false
    @Volatile
    private var activeGeneration: Long = 0L
    private var itemSerial: Long = 0L
    private val playbackDiagnostics = AndroidPlaybackDiagnostics()

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val renderersFactory = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                AndroidAudioBufferPolicy.MIN_BUFFER_MS,
                AndroidAudioBufferPolicy.MAX_BUFFER_MS,
                AndroidAudioBufferPolicy.START_BUFFER_MS,
                AndroidAudioBufferPolicy.REBUFFER_MS,
            )
            // Keep Media3's byte target as a safeguard for high-bitrate/lossless audio.
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val exoPlayer = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setRenderersFactory(renderersFactory)
            .setAudioAttributes(MEDIA_AUDIO_ATTRIBUTES, DEFAULT_PAUSE_ON_OTHER_APP_PLAYBACK)
            .build()
            .also { player ->
                player.addAnalyticsListener(object : AnalyticsListener {
                    private var lastBandwidthLogMs: Long? = null

                    override fun onBandwidthEstimate(
                        eventTime: AnalyticsListener.EventTime,
                        totalLoadTimeMs: Int,
                        totalBytesLoaded: Long,
                        bitrateEstimate: Long,
                    ) {
                        val last = lastBandwidthLogMs
                        if (last != null && eventTime.realtimeMs - last < 10_000L) return
                        lastBandwidthLogMs = eventTime.realtimeMs
                        AppLogger.i(TAG, "audio bandwidth estimatedBps=$bitrateEstimate sampleBytes=$totalBytesLoaded sampleMs=$totalLoadTimeMs")
                    }

                    override fun onLoadCompleted(
                        eventTime: AnalyticsListener.EventTime,
                        loadEventInfo: LoadEventInfo,
                        mediaLoadData: MediaLoadData,
                    ) {
                        AppLogger.i(TAG, "audio load completed bytes=${loadEventInfo.bytesLoaded} durationMs=${loadEventInfo.loadDurationMs} window=${eventTime.windowIndex}")
                    }

                    override fun onLoadError(
                        eventTime: AnalyticsListener.EventTime,
                        loadEventInfo: LoadEventInfo,
                        mediaLoadData: MediaLoadData,
                        error: IOException,
                        wasCanceled: Boolean,
                    ) {
                        // Avoid logging exception messages or request headers containing signed URLs.
                        val httpCode = (error as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                        AppLogger.w(TAG, "audio load error type=${error.javaClass.simpleName} httpCode=$httpCode bytes=${loadEventInfo.bytesLoaded} durationMs=${loadEventInfo.loadDurationMs} canceled=$wasCanceled")
                    }

                    override fun onAudioUnderrun(
                        eventTime: AnalyticsListener.EventTime,
                        bufferSize: Int,
                        bufferSizeMs: Long,
                        elapsedSinceLastFeedMs: Long,
                    ) {
                        AppLogger.w(TAG, "audio underrun bufferBytes=$bufferSize bufferMs=$bufferSizeMs elapsedSinceFeedMs=$elapsedSinceLastFeedMs")
                    }

                    override fun onAudioInputFormatChanged(
                        eventTime: AnalyticsListener.EventTime,
                        format: Format,
                        decoderReuseEvaluation: DecoderReuseEvaluation?,
                    ) {
                        mutableAudioFormatInfo.value = format.toAudioFormatInfo()
                        AppLogger.i(TAG, "audio format averageBps=${format.averageBitrate} peakBps=${format.peakBitrate} mime=${format.sampleMimeType}")
                    }

                    override fun onAudioDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long,
                    ) {
                        mutableAudioDecoderInfo.value = AudioDecoderInfo(
                            type = decoderName.toAudioDecoderType(),
                            name = decoderName,
                        )
                    }
                })
                player.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        val item = player.currentMediaItem
                        val event = playbackDiagnostics.update(
                            itemId = item?.mediaId,
                            nowMs = SystemClock.elapsedRealtime(),
                            playing = player.isPlaying,
                            waiting = player.playbackState == Player.STATE_BUFFERING &&
                                player.playWhenReady &&
                                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                        ) ?: return
                        AppLogger.i(TAG, "audio qos event=${event.kind} source=${item?.mediaMetadata?.extras?.getString("source").orEmpty()} " +
                            "quality=${item?.mediaMetadata?.extras?.getString("audio_quality").orEmpty()} " +
                            "durationMs=${event.durationMs} rebufferCount=${event.rebufferCount} " +
                            "totalRebufferMs=${event.totalRebufferMs} bufferedMs=${player.totalBufferedDuration} positionMs=${player.currentPosition}")
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        val prepared = mediaItem?.mediaId?.let(preparedItems::get) ?: return
                        if (activePlayback?.mediaItem?.mediaId != prepared.mediaItem.mediaId) {
                            holdAtCurrentEnd = false
                            pausedAtMediaItemEnd = false
                        }
                        activePlayback = prepared
                        activePlaybackHasReachedReady = player.playbackState == Player.STATE_READY
                        updateColorOsTranslationAvailability(
                            toPlatformTimedLyrics(prepared.payload.lyrics)?.translationLyric != null,
                        )
                        enqueueRemainingParts(prepared)
                        applyLogicalTrackEndGate()
                        publishPlaybackState()
                        preloadNext()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            activePlaybackHasReachedReady = true
                        }
                        publishPlaybackState()
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        pausedAtMediaItemEnd = !playWhenReady &&
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
                        publishPlaybackState()
                    }

                    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                        publishPlaybackState()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        publishPlaybackState()
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int,
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            pausedAtMediaItemEnd = false
                            playbackDiagnostics.onSeek(newPosition.mediaItem?.mediaId)
                        }
                        publishPlaybackState()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val item = player.currentMediaItem
                        AppLogger.e(
                            TAG,
                            "exo playback error trackId=${item?.mediaId.orEmpty()} " +
                                "source=${item?.mediaMetadata?.extras?.getString("source").orEmpty()} " +
                                "url=${item?.localConfiguration?.uri?.toString()?.summarizePlaybackUrl().orEmpty()} " +
                                "code=${error.errorCodeName} state=${player.playbackState}",
                            error,
                        )
                        mutablePlaybackState.value = mutablePlaybackState.value.copy(
                            status = PlayerStatus.Error,
                            errorMessage = playbackErrorMessage(error),
                        )
                    }
                })
            }
        player = exoPlayer.also { it.volume = appVolume.toFloat() }
        serviceScope.launch(Dispatchers.Main.immediate) {
            singleTrackRepeatEnabled.collect { enabled ->
                applyLogicalTrackEndGate()
                if (!enabled && activePlayback != null) preloadNext()
            }
        }
        headphoneDisconnectMonitor = AndroidHeadphoneDisconnectMonitor(this, ::pauseOnHeadphoneDisconnect)
        settingsJob = (application as? FuoEvolveApplication)?.settingsRepository?.let { settingsRepository ->
            serviceScope.launch {
                settingsRepository.state.collect { settingsState ->
                    if (!settingsState.isLoaded) return@collect
                    withContext(Dispatchers.Main.immediate) {
                        if (!appVolumeInitialized) {
                            appVolumeInitialized = true
                            applyAppVolume(settingsState.settings.playbackVolume)
                        }
                        player?.setAudioAttributes(
                            MEDIA_AUDIO_ATTRIBUTES,
                            settingsState.settings.pauseOnOtherAppPlayback,
                        )
                    }
                }
            }
        }
        val sessionPlayer = QueueCommandPlayer(exoPlayer, mutablePlaybackModeState.value)
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(COLOR_OS_TRANSLATION_COMMAND)
                        .add(TOGGLE_FAVORITE_COMMAND)
                        .add(TOGGLE_REPEAT_COMMAND)
                        .add(TOGGLE_SHUFFLE_COMMAND)
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(sessionCommands)
                        .setAvailablePlayerCommands(
                            queuePlayerCommands(
                                sessionPlayer.getAvailableCommands(),
                                canChangePlaybackMode = true,
                            ),
                        )
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    return when (customCommand.customAction) {
                        COLOR_OS_TOGGLE_TRANSLATION_ACTION -> {
                            // Bridge/SystemUI owns the visual translation toggle. The player only needs
                            // to keep this public action present in the platform PlaybackState.
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SESSION_TOGGLE_FAVORITE -> {
                            transportControls?.toggleSongFavorite()
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SESSION_TOGGLE_REPEAT -> {
                            val modeState = mutablePlaybackModeState.value
                            if (modeState.canChangePlaybackMode) {
                                transportControls?.setRepeatMode(nextRepeatMode(modeState.repeatMode))
                            }
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SESSION_TOGGLE_SHUFFLE -> {
                            val modeState = mutablePlaybackModeState.value
                            if (modeState.canChangePlaybackMode) {
                                transportControls?.setShuffleEnabled(!modeState.shuffleEnabled)
                            }
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        else -> super.onCustomCommand(session, controller, customCommand, args)
                    }
                }

                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    return handleMediaButtonEvent(intent)
                }
            })
            .setMediaButtonPreferences(
                mediaButtonPreferences(
                    colorOsTranslationAvailable,
                    mutablePlaybackModeState.value,
                    mutablePlaybackFavoriteState.value,
                ),
            )
            .build()
        playbackModeJob = serviceScope.launch {
            mutablePlaybackModeState.collect { modeState ->
                withContext(Dispatchers.Main.immediate) {
                    sessionPlayer.updatePlaybackMode(modeState)
                    mediaSession?.setMediaButtonPreferences(
                        mediaButtonPreferences(
                            colorOsTranslationAvailable,
                            modeState,
                            mutablePlaybackFavoriteState.value,
                        ),
                    )
                }
            }
        }
        playbackFavoriteJob = serviceScope.launch {
            mutablePlaybackFavoriteState.collect { favoriteState ->
                withContext(Dispatchers.Main.immediate) {
                    mediaSession?.setMediaButtonPreferences(
                        mediaButtonPreferences(
                            colorOsTranslationAvailable,
                            mutablePlaybackModeState.value,
                            favoriteState,
                        ),
                    )
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PLAY -> runCatching {
                val rawPlan = intent.getStringExtra(EXTRA_PLAN) ?: error("Missing playback plan")
                playPlan(rawPlan.toPlaybackPlan())
            }.onFailure { throwable ->
                AppLogger.e(TAG, "play plan failed", throwable)
                player?.stop()
                mutablePlaybackState.value = PlaybackState(
                    status = PlayerStatus.Error,
                    volume = appVolume,
                    errorMessage = throwable.message ?: "播放计划无效",
                )
            }
            ACTION_SET_VOLUME -> {
                appVolumeInitialized = true
                applyAppVolume(intent.getDoubleExtra(EXTRA_VOLUME, appVolume))
            }
            ACTION_PAUSE -> {
                pauseRequestedDuringLoad = true
                player?.pause()
                publishPendingLoadPause()
            }
            ACTION_RESUME -> {
                pauseRequestedDuringLoad = false
                if (activePlayback == null) {
                    val current = mutablePlaybackState.value
                    if (current.status == PlayerStatus.Paused && current.currentTrack != null) {
                        mutablePlaybackState.value = current.copy(status = PlayerStatus.Loading)
                    }
                } else {
                    player?.play()
                }
            }
            ACTION_SET_STOP_AFTER_CURRENT -> {
                val enabled = intent.getBooleanExtra(EXTRA_STOP_AFTER_CURRENT, false)
                val wasEnabled = stopAfterCurrentTrack
                if (enabled) {
                    holdAtCurrentEnd = false
                } else if (
                    wasEnabled &&
                    isAtCurrentPlaybackEnd() &&
                    isFinalPlaybackPart(activePlayback)
                ) {
                    holdAtCurrentEnd = true
                }
                stopAfterCurrentTrack = enabled
                applyLogicalTrackEndGate()
                publishPlaybackState()
            }
            ACTION_SET_COLOROS_TRANSLATION_AVAILABLE -> {
                updateColorOsTranslationAvailability(
                    intent.getBooleanExtra(EXTRA_COLOROS_TRANSLATION_AVAILABLE, false),
                )
            }
            ACTION_STOP -> {
                pauseRequestedDuringLoad = false
                stopAfterCurrentTrack = false
                holdAtCurrentEnd = false
                updateColorOsTranslationAvailability(false)
                player?.stop()
                mutableAudioDecoderInfo.value = null
                mutableAudioFormatInfo.value = null
                stopSelf()
            }
        }
        return START_STICKY
    }

    /** The receiver runs on the service main thread, where all ExoPlayer and load-gate updates live. */
    private fun pauseOnHeadphoneDisconnect() {
        val status = mutablePlaybackState.value.status
        if (status != PlayerStatus.Playing && status != PlayerStatus.Loading) return
        if (activePlayback != null && player?.playWhenReady != true) return
        pauseRequestedDuringLoad = true
        player?.pause()
        publishPendingLoadPause()
        AppLogger.i(TAG, "headphones disconnected; paused playback generation=$activeGeneration")
    }

    private fun applyAppVolume(volume: Double) {
        val normalized = normalizePlaybackVolume(volume)
        appVolume = normalized
        player?.volume = normalized.toFloat()
        val current = mutablePlaybackState.value
        if (current.volume != normalized) {
            mutablePlaybackState.value = current.copy(volume = normalized)
        }
    }

    private fun publishPendingLoadPause() {
        if (activePlayback != null) return
        val state = mutablePlaybackState.value
        if (state.status == PlayerStatus.Loading) {
            mutablePlaybackState.value = state.copy(status = PlayerStatus.Paused)
        }
    }

    private fun updateColorOsTranslationAvailability(available: Boolean) {
        if (colorOsTranslationAvailable == available) return
        colorOsTranslationAvailable = available
        mediaSession?.setMediaButtonPreferences(
            mediaButtonPreferences(
                available,
                mutablePlaybackModeState.value,
                mutablePlaybackFavoriteState.value,
            ),
        )
    }

    override fun onDestroy() {
        headphoneDisconnectMonitor?.close()
        headphoneDisconnectMonitor = null
        settingsJob?.cancel()
        settingsJob = null
        playbackModeJob?.cancel()
        playbackModeJob = null
        playbackFavoriteJob?.cancel()
        playbackFavoriteJob = null
        loadJob?.cancel()
        preloadJob?.cancel()
        synchronized(pendingLock) {
            pendingRequests.clear()
            preloadingGeneration = null
        }
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        mutableAudioDecoderInfo.value = null
        mutableAudioFormatInfo.value = null
        mutablePlaybackState.value = PlaybackState(volume = appVolume)
        super.onDestroy()
    }

    @OptIn(UnstableApi::class)
    private fun playPlan(plan: PlaybackPlan) {
        val first = plan.requests.firstOrNull() ?: error("Playback plan is empty")
        loadJob?.cancel()
        preloadJob?.cancel()
        synchronized(pendingLock) {
            pendingRequests.clear()
            pendingRequests.addAll(plan.requests.drop(1))
            preloadingGeneration = null
        }
        preparedItems.clear()
        activePlayback = null
        activePlaybackHasReachedReady = false
        pendingPreloadError = null
        holdAtCurrentEnd = false
        pausedAtMediaItemEnd = false
        pauseRequestedDuringLoad = false
        activeGeneration = plan.generation
        updateColorOsTranslationAvailability(false)
        mutableAudioFormatInfo.value = null
        mutablePlaybackState.value = PlaybackState(
            status = PlayerStatus.Loading,
            currentTrack = first.track,
            durationMs = first.track.durationMs ?: 0L,
            volume = appVolume,
            lyrics = first.track.lyrics,
            playbackGeneration = plan.generation,
            playbackQueueEntryId = first.queueEntryId,
        )
        loadJob = serviceScope.launch {
            try {
                val resolveStartedMs = SystemClock.elapsedRealtime()
                val prepared = resolvePlayback(first)
                AppLogger.i(TAG, "audio resolve completed generation=${plan.generation} durationMs=${SystemClock.elapsedRealtime() - resolveStartedMs}")
                if (activeGeneration != plan.generation) return@launch
                withContext(Dispatchers.Main) {
                    if (activeGeneration != plan.generation) return@withContext
                    activePlayback = prepared
                    preparedItems[prepared.mediaItem.mediaId] = prepared
                    updateColorOsTranslationAvailability(
                        toPlatformTimedLyrics(prepared.payload.lyrics)?.translationLyric != null,
                    )
                    player?.run {
                        applyLogicalTrackEndGate()
                        setMediaSource(prepared.mediaSource)
                        prepare()
                        if (!pauseRequestedDuringLoad) play()
                    }
                    publishPlaybackState()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                if (activeGeneration != plan.generation) return@launch
                AppLogger.e(TAG, "resolve failed trackId=${first.track.id} generation=${plan.generation}", throwable)
                mutablePlaybackState.value = PlaybackState(
                    status = PlayerStatus.Error,
                    currentTrack = first.track,
                    volume = appVolume,
                    playbackGeneration = plan.generation,
                    playbackQueueEntryId = first.queueEntryId,
                    errorMessage = throwable.message ?: "音频资源加载失败",
                )
            }
        }
    }

    private fun preloadNext() {
        if (shouldHoldAtCurrentEnd()) return
        val generation = activeGeneration
        val request = synchronized(pendingLock) {
            if (preloadingGeneration != null) {
                null
            } else {
                pendingRequests.removeFirstOrNull()?.also { preloadingGeneration = generation }
            }
        } ?: return
        preloadJob = serviceScope.launch {
            var retryNext = false
            var stopMessage: String? = null
            try {
                val prepared = resolvePlayback(request)
                if (activeGeneration != generation) return@launch
                withContext(Dispatchers.Main) {
                    if (activeGeneration != generation) return@withContext
                    preparedItems[prepared.mediaItem.mediaId] = prepared
                    player?.run {
                        addMediaSource(prepared.mediaSource)
                        if (playbackState == Player.STATE_ENDED && !shouldHoldAtCurrentEnd() && !pauseRequestedDuringLoad) {
                            seekToNextMediaItem()
                            play()
                        }
                    }
                    AppLogger.i(TAG, "preloaded trackId=${prepared.track.id} generation=$generation")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                if (activeGeneration == generation) {
                    AppLogger.w(TAG, "preload failed trackId=${request.track.id}", throwable)
                    if (
                        request.unavailablePolicy == UnavailablePlaybackPolicy.Skip ||
                        (
                            request.unavailablePolicy == UnavailablePlaybackPolicy.SmartReplace &&
                                throwable.isMediaNotFound()
                            )
                    ) {
                        retryNext = true
                    } else {
                        stopMessage = "下一首资源加载失败：${request.track.title}（${throwable.message ?: "未知错误"}）"
                    }
                }
            } finally {
                synchronized(pendingLock) {
                    if (preloadingGeneration == generation) preloadingGeneration = null
                }
            }
            if (retryNext) {
                withContext(Dispatchers.Main) {
                    publishPlaybackState()
                    preloadNext()
                }
            } else if (stopMessage != null) {
                withContext(Dispatchers.Main) {
                    if (activeGeneration == generation) {
                        pendingPreloadError = stopMessage
                        publishPlaybackState()
                    }
                }
            }
        }
    }

    private fun enqueueRemainingParts(prepared: PreparedPlayback) {
        val currentPartIndex = prepared.payload.currentPartIndex
            .takeIf { it in prepared.payload.parts.indices }
            ?: prepared.request.requestedPartIndex?.takeIf { it in prepared.payload.parts.indices }
            ?: -1
        if (currentPartIndex < 0 || currentPartIndex >= prepared.payload.parts.lastIndex) return
        val parts = prepared.payload.parts.drop(currentPartIndex + 1).map { part ->
            prepared.request.copy(
                resolveTrack = part.toTrack(prepared.request.track),
                requestedPartIndex = prepared.payload.parts.indexOf(part),
            )
        }
        synchronized(pendingLock) {
            parts.asReversed().forEach(pendingRequests::addFirst)
        }
    }

    private suspend fun resolvePlayback(request: PlaybackRequest): PreparedPlayback {
        val payload = if (request.unavailablePolicy == UnavailablePlaybackPolicy.SmartReplace) {
            resolvePlaybackPayload(request)
        } else {
            withTimeoutOrNull(PLAYBACK_RESOLVE_TIMEOUT_MS) {
                resolvePlaybackPayload(request)
            } ?: error("音频资源加载超时，请检查网络后重试")
        }
        val parts = payload.parts
        val currentPartIndex = when {
            parts.isEmpty() -> -1
            payload.currentPartIndex in parts.indices -> payload.currentPartIndex
            request.requestedPartIndex?.let { it in parts.indices } == true -> request.requestedPartIndex ?: -1
            else -> -1
        }
        val isSmartReplacementPlayback = payload.isSmartReplacement || request.resolveOnlySelectedReplacement
        val track = request.track.copy(
            title = if (parts.isEmpty()) payload.title.ifBlank { request.track.title } else request.track.title,
            artists = payload.artists.ifBlank { request.track.artists },
            album = payload.album.ifBlank { request.track.album },
            source = if (isSmartReplacementPlayback) {
                payload.originalSource?.takeIf { it.isNotBlank() } ?: request.track.source
            } else {
                payload.source.ifBlank { request.track.source }
            },
            coverUrl = payload.coverUrl ?: request.track.coverUrl,
            durationMs = if (parts.isEmpty()) payload.durationMs ?: request.track.durationMs else request.track.durationMs,
            providerId = if (isSmartReplacementPlayback) {
                payload.originalId ?: request.track.providerId
            } else {
                request.track.providerId
            },
            providerName = if (isSmartReplacementPlayback) {
                payload.providerName ?: payload.replacementProviderName ?: request.track.providerName
            } else {
                payload.providerName ?: request.track.providerName
            },
            isSmartReplacement = isSmartReplacementPlayback,
            originalId = payload.originalId.takeIf { isSmartReplacementPlayback }
                ?: request.track.originalId.takeIf { isSmartReplacementPlayback },
            originalTitle = payload.originalTitle.takeIf { isSmartReplacementPlayback }
                ?: request.track.originalTitle.takeIf { isSmartReplacementPlayback },
            originalArtists = payload.originalArtists.takeIf { isSmartReplacementPlayback }
                ?: request.track.originalArtists.takeIf { isSmartReplacementPlayback },
            originalAlbum = payload.originalAlbum.takeIf { isSmartReplacementPlayback }
                ?: request.track.originalAlbum.takeIf { isSmartReplacementPlayback },
            originalSource = payload.originalSource.takeIf { isSmartReplacementPlayback }
                ?: request.track.originalSource.takeIf { isSmartReplacementPlayback },
            originalProviderName = payload.originalProviderName.takeIf { isSmartReplacementPlayback }
                ?: request.track.originalProviderName.takeIf { isSmartReplacementPlayback },
            originalCoverUrl = payload.originalCoverUrl.takeIf { isSmartReplacementPlayback }
                ?: request.track.originalCoverUrl.takeIf { isSmartReplacementPlayback },
            replacementId = payload.replacementId.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementId.takeIf { isSmartReplacementPlayback },
            replacementTitle = payload.replacementTitle.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementTitle.takeIf { isSmartReplacementPlayback },
            replacementArtists = payload.replacementArtists.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementArtists.takeIf { isSmartReplacementPlayback },
            replacementAlbum = payload.replacementAlbum.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementAlbum.takeIf { isSmartReplacementPlayback },
            replacementSource = payload.replacementSource.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementSource.takeIf { isSmartReplacementPlayback },
            replacementProviderName = payload.replacementProviderName.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementProviderName.takeIf { isSmartReplacementPlayback },
            replacementCoverUrl = payload.replacementCoverUrl.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementCoverUrl.takeIf { isSmartReplacementPlayback },
            replacementStrategy = payload.replacementStrategy.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementStrategy.takeIf { isSmartReplacementPlayback },
            replacementScore = payload.replacementScore.takeIf { isSmartReplacementPlayback }
                ?: request.track.replacementScore.takeIf { isSmartReplacementPlayback },
            isUnavailable = false,
        )
        val mediaItem = createMediaItem(track, payload, parts, currentPartIndex)
        return PreparedPlayback(
            request = request,
            track = track,
            payload = payload.copy(currentPartIndex = currentPartIndex),
            mediaItem = mediaItem,
            mediaSource = createMediaSource(mediaItem, payload.headers),
        )
    }

    private suspend fun resolvePlaybackPayload(request: PlaybackRequest): PlaybackPayload {
        return request.resolveTrack.localUri?.let { uri -> request.resolveTrack.toLocalPayload(uri) }
            ?: if (request.resolveOnlySelectedReplacement) {
                (application as FuoEvolveApplication).providerRepository.resolveSelectedReplacement(
                    request.resolveTrack,
                    request.smartReplacementUseOriginalMetadata,
                    request.smartReplacementUseOriginalLyrics,
                    request.smartReplacementProviderIds,
                )
            } else {
                (application as FuoEvolveApplication).providerRepository.resolve(
                    request.resolveTrack,
                    request.unavailablePolicy,
                    request.smartReplacementProviderIds,
                    request.smartReplacementMinScore,
                    request.smartReplacementUseOriginalMetadata,
                    request.smartReplacementUseOriginalLyrics,
                )
            }
    }

    private fun createMediaItem(
        track: MusicTrack,
        payload: PlaybackPayload,
        parts: List<PlaybackPart>,
        currentPartIndex: Int,
    ): MediaItem {
        val url = payload.url
        require(url.isNotBlank()) { "Playback URL is blank" }
        val platformLyrics = toPlatformTimedLyrics(payload.lyrics)
        val mediaSerial = ++itemSerial
        val extras = Bundle().apply {
            putString("source", track.source)
            putString("source_type", track.sourceType.name)
            putString("local_uri", track.localUri.orEmpty())
            putString("provider_id", track.providerId.orEmpty())
            putString("provider_name", track.providerName.orEmpty())
            putBoolean("smart_replacement", track.isSmartReplacement)
            putString("original_id", track.originalId.orEmpty())
            putString("original_title", track.originalTitle.orEmpty())
            putString("original_artists", track.originalArtists.orEmpty())
            putString("original_album", track.originalAlbum.orEmpty())
            putString("original_source", track.originalSource.orEmpty())
            putString("original_provider_name", track.originalProviderName.orEmpty())
            putString("original_cover_url", track.originalCoverUrl.orEmpty())
            putString("replacement_id", track.replacementId.orEmpty())
            putString("replacement_title", track.replacementTitle.orEmpty())
            putString("replacement_artists", track.replacementArtists.orEmpty())
            putString("replacement_album", track.replacementAlbum.orEmpty())
            putString("replacement_source", track.replacementSource.orEmpty())
            putString("replacement_provider_name", track.replacementProviderName.orEmpty())
            putString("replacement_cover_url", track.replacementCoverUrl.orEmpty())
            putString("replacement_strategy", track.replacementStrategy.orEmpty())
            putDouble("replacement_score", track.replacementScore ?: 0.0)
            putString("lyrics", payload.lyrics.orEmpty())
            putString("audio_quality", payload.audioQuality.orEmpty())
            putString("playback_parts", JSONArray().apply {
                parts.forEach { part -> put(org.json.JSONObject().put("id", part.id).put("title", part.title).put("duration_ms", part.durationMs)) }
            }.toString())
            putInt("current_part_index", currentPartIndex)
            putLong("playback_generation", activeGeneration)
            putLong("coloros_session_generation", mediaSerial)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artists)
            .setAlbumTitle(track.album)
            .setArtworkUri(track.coverUrl?.let(Uri::parse))
            .setExtras(extras)
            .build()
        val metadataWithLyrics = platformLyrics?.let { lyrics ->
            val lyricInfo = buildColorOsLyricInfo(
                packageName = packageName,
                track = track,
                lyrics = lyrics,
                generation = mediaSerial,
            )
            metadata.buildUpon()
                .setExtras(Bundle(extras).apply { putString(COLOR_OS_LYRIC_INFO_KEY, lyricInfo) })
                .build()
        }
        val selectedMetadata = if (metadataWithLyrics == null || isColorOsMetadataWithinLimit(metadataWithLyrics)) {
            metadataWithLyrics ?: metadata
        } else {
            AppLogger.w(TAG, "initial ColorOS metadata too large; skipped trackId=${track.id}")
            metadata
        }
        return MediaItem.Builder()
            .setMediaId("$activeGeneration:$mediaSerial:${track.id}")
            .setUri(url)
            .setMediaMetadata(selectedMetadata)
            .build()
    }

    private fun createMediaSource(mediaItem: MediaItem, headers: Map<String, String>): ProgressiveMediaSource {
        val url = mediaItem.localConfiguration?.uri?.toString().orEmpty()
        AppLogger.i(
            TAG,
            "play source trackId=${mediaItem.mediaId} " +
                "source=${mediaItem.mediaMetadata.extras?.getString("source").orEmpty()} url=${mediaItem.localConfiguration?.uri.toString().summarizePlaybackUrl()} " +
                "headerKeys=${headers.keys.joinToString(prefix = "[", postfix = "]")}",
        )
        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)
        val upstreamFactory = DefaultDataSource.Factory(this, httpFactory)
        val sourceFactory = if (url.isRemoteUrl()) {
            CacheDataSource.Factory()
                .setCache(AndroidResourceCache.audioCache(this))
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setEventListener(object : CacheDataSource.EventListener {
                    override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                        AppLogger.i(TAG, "audio cache read bytes=$cachedBytesRead cacheSizeBytes=$cacheSizeBytes")
                    }

                    override fun onCacheIgnored(reason: Int) {
                        AppLogger.w(TAG, "audio cache ignored reason=$reason")
                    }
                })
        } else {
            upstreamFactory
        }
        return ProgressiveMediaSource.Factory(sourceFactory).createMediaSource(mediaItem)
    }

    private fun publishPlaybackState() {
        val prepared = activePlayback ?: return
        val currentPlayer = player ?: return
        val shouldHold = shouldHoldAtCurrentEnd()
        val heldAtEnd = shouldHold && isAtCurrentPlaybackEnd()
        if (currentPlayer.playbackState == Player.STATE_ENDED && pendingPreloadError != null && !shouldHold) {
            mutablePlaybackState.value = PlaybackState(
                status = PlayerStatus.Error,
                currentTrack = prepared.track,
                positionMs = currentPlayer.currentPosition.coerceAtLeast(0L),
                durationMs = currentPlayer.duration.takeIf { it > 0L } ?: prepared.payload.durationMs ?: 0L,
                bufferedMs = currentPlayer.bufferedPosition.coerceAtLeast(0L),
                volume = appVolume,
                lyrics = prepared.payload.lyrics,
                audioQuality = prepared.payload.audioQuality,
                playbackParts = prepared.payload.parts,
                currentPartIndex = prepared.payload.currentPartIndex,
                playbackGeneration = activeGeneration,
                playbackQueueEntryId = prepared.request.queueEntryId,
                errorMessage = pendingPreloadError,
            )
            return
        }
        val status = when {
            (currentPlayer.playbackState == Player.STATE_ENDED || heldAtEnd) &&
                hasPendingOrLoadingRequest() && !shouldHold -> PlayerStatus.Loading
            currentPlayer.playbackState == Player.STATE_ENDED || heldAtEnd -> PlayerStatus.Ended
            currentPlayer.isPlaying -> PlayerStatus.Playing
            pauseRequestedDuringLoad && !currentPlayer.playWhenReady -> PlayerStatus.Paused
            currentPlayer.playbackState == Player.STATE_BUFFERING &&
                currentPlayer.playWhenReady &&
                currentPlayer.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE -> PlayerStatus.Loading
            currentPlayer.playbackState == Player.STATE_READY -> PlayerStatus.Paused
            currentPlayer.playbackState == Player.STATE_BUFFERING && activePlaybackHasReachedReady -> PlayerStatus.Paused
            currentPlayer.playbackState == Player.STATE_BUFFERING -> PlayerStatus.Loading
            else -> PlayerStatus.Idle
        }
        mutablePlaybackState.value = PlaybackState(
            status = status,
            currentTrack = prepared.track,
            positionMs = currentPlayer.currentPosition.coerceAtLeast(0L),
            durationMs = currentPlayer.duration.takeIf { it > 0L } ?: prepared.payload.durationMs ?: 0L,
            bufferedMs = currentPlayer.bufferedPosition.coerceAtLeast(0L),
            volume = appVolume,
            lyrics = prepared.payload.lyrics,
            audioQuality = prepared.payload.audioQuality,
            playbackParts = prepared.payload.parts,
            currentPartIndex = prepared.payload.currentPartIndex,
            playbackGeneration = activeGeneration,
            playbackQueueEntryId = prepared.request.queueEntryId,
        )
    }

    private fun applyLogicalTrackEndGate() {
        player?.setPauseAtEndOfMediaItems(shouldPauseAtLogicalTrackEnd())
    }

    // Keep Media3's lookahead from bypassing the shared completion handler. It decides
    // whether to finish a sleep timer or repeat the track; intermediate parts keep playing.
    private fun shouldPauseAtLogicalTrackEnd(): Boolean =
        shouldPauseAtAndroidLogicalTrackEnd(
            isFinalPart = isFinalPlaybackPart(activePlayback),
            stopAfterCurrentTrack = stopAfterCurrentTrack,
            singleTrackRepeatEnabled = singleTrackRepeatEnabled.value,
        )

    private fun shouldHoldAtCurrentEnd(): Boolean =
        pausedAtMediaItemEnd || holdAtCurrentEnd || shouldPauseAtLogicalTrackEnd()

    private fun isAtCurrentPlaybackEnd(): Boolean {
        val currentPlayer = player ?: return false
        if (pausedAtMediaItemEnd || currentPlayer.playbackState == Player.STATE_ENDED) return true
        val duration = currentPlayer.duration
        return duration > 0L && currentPlayer.currentPosition >= duration
    }

    private fun isFinalPlaybackPart(prepared: PreparedPlayback?): Boolean {
        val payload = prepared?.payload ?: return false
        if (payload.parts.isEmpty()) return true
        val partIndex = payload.currentPartIndex
        return partIndex !in payload.parts.indices || partIndex >= payload.parts.lastIndex
    }

    private fun hasPendingOrLoadingRequest(): Boolean = synchronized(pendingLock) {
        preloadingGeneration == activeGeneration || pendingRequests.isNotEmpty()
    }

    private fun PlaybackPart.toTrack(parent: MusicTrack): MusicTrack = parent.copy(
        id = id,
        title = title.ifBlank { parent.title },
        durationMs = durationMs ?: parent.durationMs,
        providerId = id,
    )

    private fun MusicTrack.toLocalPayload(uri: String): PlaybackPayload = PlaybackPayload(
        url = uri,
        title = title,
        artists = artists,
        album = album,
        source = source,
        coverUrl = coverUrl,
        durationMs = durationMs,
        lyrics = lyrics,
        providerName = providerName,
        isSmartReplacement = isSmartReplacement,
        originalId = originalId,
        originalTitle = originalTitle,
        originalArtists = originalArtists,
        originalAlbum = originalAlbum,
        originalSource = originalSource,
        originalProviderName = originalProviderName,
        originalCoverUrl = originalCoverUrl,
        replacementId = replacementId,
        replacementTitle = replacementTitle,
        replacementArtists = replacementArtists,
        replacementAlbum = replacementAlbum,
        replacementSource = replacementSource,
        replacementProviderName = replacementProviderName,
        replacementCoverUrl = replacementCoverUrl,
        replacementStrategy = replacementStrategy,
        replacementScore = replacementScore,
    )

    private fun playbackErrorMessage(error: PlaybackException): String {
        return listOf(error.errorCodeName, error.message)
            .filterNot { it.isNullOrBlank() }
            .joinToString(": ")
            .ifBlank { "播放失败" }
    }

    private fun Throwable.isMediaNotFound(): Boolean {
        var current: Throwable? = this
        while (current != null) {
            val message = current.message.orEmpty()
            if (
                message.contains("media not found", ignoreCase = true) ||
                message.contains("MediaNotFound", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private data class PreparedPlayback(
        val request: PlaybackRequest,
        val track: MusicTrack,
        val payload: PlaybackPayload,
        val mediaItem: MediaItem,
        val mediaSource: ProgressiveMediaSource,
    )

    private fun String.isRemoteUrl(): Boolean {
        val scheme = Uri.parse(this).scheme
        return scheme == "http" || scheme == "https"
    }

    private fun String.toAudioDecoderType(): AudioDecoderType {
        val codecInfo = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            .firstOrNull { it.name.equals(this, ignoreCase = true) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && codecInfo != null) {
            return if (codecInfo.isHardwareAccelerated) {
                AudioDecoderType.Hardware
            } else {
                AudioDecoderType.Software
            }
        }
        return if (
            startsWith("ffmpeg", ignoreCase = true) ||
            startsWith("omx.google.", ignoreCase = true) ||
            startsWith("c2.android.", ignoreCase = true)
        ) {
            AudioDecoderType.Software
        } else {
            AudioDecoderType.Hardware
        }
    }

    private fun Format.toAudioFormatInfo(): AudioFormatInfo {
        val average = averageBitrate.takeIf { it > 0 }?.toLong()
        val peak = peakBitrate.takeIf { it > 0 }?.toLong()
        return AudioFormatInfo(
            format = sampleMimeType ?: containerMimeType,
            codec = codecs,
            averageBitrate = average,
            peakBitrate = peak,
        )
    }

    private fun String.summarizePlaybackUrl(): String {
        val uri = runCatching { Uri.parse(this) }.getOrNull() ?: return "<invalid>"
        val scheme = uri.scheme.orEmpty()
        val host = uri.host.orEmpty()
        val path = uri.path.orEmpty()
        return if (host.isBlank()) {
            "$scheme:$path"
        } else {
            "$scheme://$host$path"
        }
    }

    @OptIn(UnstableApi::class)
    private class QueueCommandPlayer(
        player: Player,
        initialMode: PlaybackModeSnapshot,
    ) : ForwardingPlayer(player) {
        private val registeredListeners = CopyOnWriteArraySet<Player.Listener>()
        private var sessionRepeatMode: Int = initialMode.repeatMode.toMedia3RepeatMode()
        private var sessionShuffleModeEnabled: Boolean = initialMode.shuffleEnabled
        private var sessionCanChangePlaybackMode: Boolean = initialMode.canChangePlaybackMode

        override fun addListener(listener: Player.Listener) {
            registeredListeners.add(listener)
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            registeredListeners.remove(listener)
            super.removeListener(listener)
        }

        override fun getAvailableCommands(): Player.Commands {
            return queuePlayerCommands(super.getAvailableCommands(), sessionCanChangePlaybackMode)
        }

        override fun isCommandAvailable(command: Int): Boolean {
            if (command == Player.COMMAND_SET_REPEAT_MODE || command == Player.COMMAND_SET_SHUFFLE_MODE) {
                return sessionCanChangePlaybackMode
            }
            return command in forcedPlayerCommands || super.isCommandAvailable(command)
        }

        override fun getRepeatMode(): Int = sessionRepeatMode

        override fun setRepeatMode(repeatMode: Int) {
            if (!sessionCanChangePlaybackMode) return
            repeatMode.toFuoRepeatMode()?.let { transportControls?.setRepeatMode(it) }
        }

        override fun getShuffleModeEnabled(): Boolean = sessionShuffleModeEnabled

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            if (!sessionCanChangePlaybackMode) return
            transportControls?.setShuffleEnabled(shuffleModeEnabled)
        }

        fun updatePlaybackMode(snapshot: PlaybackModeSnapshot) {
            val newRepeatMode = snapshot.repeatMode.toMedia3RepeatMode()
            val newShuffle = snapshot.shuffleEnabled
            val newCanChange = snapshot.canChangePlaybackMode
            val repeatChanged = sessionRepeatMode != newRepeatMode
            val shuffleChanged = sessionShuffleModeEnabled != newShuffle
            val commandsChanged = sessionCanChangePlaybackMode != newCanChange
            if (!repeatChanged && !shuffleChanged && !commandsChanged) return

            sessionRepeatMode = newRepeatMode
            sessionShuffleModeEnabled = newShuffle
            sessionCanChangePlaybackMode = newCanChange

            val flagBuilder = FlagSet.Builder()
            if (repeatChanged) flagBuilder.add(Player.EVENT_REPEAT_MODE_CHANGED)
            if (shuffleChanged) flagBuilder.add(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
            if (commandsChanged) flagBuilder.add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
            val events = Player.Events(flagBuilder.build())
            val availableCommands = if (commandsChanged) getAvailableCommands() else null

            registeredListeners.forEach { listener ->
                if (repeatChanged) listener.onRepeatModeChanged(newRepeatMode)
                if (shuffleChanged) listener.onShuffleModeEnabledChanged(newShuffle)
                if (availableCommands != null) listener.onAvailableCommandsChanged(availableCommands)
                listener.onEvents(this, events)
            }
        }

        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in Java")
        override fun next() {
            transportControls?.next()
        }

        override fun seekToNext() {
            transportControls?.next()
        }

        override fun seekToNextMediaItem() {
            transportControls?.next()
        }

        override fun seekToPrevious() {
            transportControls?.previous()
        }

        override fun seekToPreviousMediaItem() {
            transportControls?.previous()
        }
    }

    internal data class PlaybackModeSnapshot(
        val repeatMode: RepeatMode = RepeatMode.QUEUE,
        val shuffleEnabled: Boolean = false,
        val canChangePlaybackMode: Boolean = true,
    )

    internal data class PlaybackFavoriteSnapshot(
        val isFavorite: Boolean = false,
        val canToggleFavorite: Boolean = false,
    )

    companion object {
        private const val ACTION_PLAY = "org.feeluown.mobile.action.PLAY"
        private const val ACTION_PAUSE = "org.feeluown.mobile.action.PAUSE"
        private const val ACTION_RESUME = "org.feeluown.mobile.action.RESUME"
        private const val ACTION_SET_VOLUME = "org.feeluown.mobile.action.SET_VOLUME"
        private const val ACTION_SET_STOP_AFTER_CURRENT = "org.feeluown.mobile.action.SET_STOP_AFTER_CURRENT"
        private const val ACTION_SET_COLOROS_TRANSLATION_AVAILABLE =
            "org.feeluown.mobile.action.SET_COLOROS_TRANSLATION_AVAILABLE"
        private const val ACTION_STOP = "org.feeluown.mobile.action.STOP"
        internal const val ACTION_SESSION_TOGGLE_FAVORITE = "org.feeluown.mobile.session.TOGGLE_FAVORITE"
        internal const val ACTION_SESSION_TOGGLE_REPEAT = "org.feeluown.mobile.session.TOGGLE_REPEAT"
        internal const val ACTION_SESSION_TOGGLE_SHUFFLE = "org.feeluown.mobile.session.TOGGLE_SHUFFLE"
        private const val EXTRA_PLAN = "plan"
        private const val EXTRA_VOLUME = "volume"
        private const val EXTRA_STOP_AFTER_CURRENT = "stop_after_current"
        private const val EXTRA_COLOROS_TRANSLATION_AVAILABLE = "coloros_translation_available"
        private const val PLAYBACK_RESOLVE_TIMEOUT_MS = 30_000L
        private const val TAG = "FuoPlaybackService"
        private val COLOR_OS_TRANSLATION_COMMAND = SessionCommand(
            COLOR_OS_TOGGLE_TRANSLATION_ACTION,
            Bundle.EMPTY,
        )
        private val TOGGLE_FAVORITE_COMMAND = SessionCommand(
            ACTION_SESSION_TOGGLE_FAVORITE,
            Bundle.EMPTY,
        )
        private val TOGGLE_REPEAT_COMMAND = SessionCommand(
            ACTION_SESSION_TOGGLE_REPEAT,
            Bundle.EMPTY,
        )
        private val TOGGLE_SHUFFLE_COMMAND = SessionCommand(
            ACTION_SESSION_TOGGLE_SHUFFLE,
            Bundle.EMPTY,
        )
        private val MEDIA_AUDIO_ATTRIBUTES = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        private val queueNavigationCommands = setOf(
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        )
        private val seekCommands = setOf(
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
        )
        private val forcedPlayerCommands = queueNavigationCommands + seekCommands

        @Volatile
        var transportControls: TransportControls? = null

        private val mutablePlaybackModeState = MutableStateFlow(PlaybackModeSnapshot())

        fun updatePlaybackMode(
            repeatMode: RepeatMode,
            shuffleEnabled: Boolean,
            canChangePlaybackMode: Boolean,
        ) {
            mutablePlaybackModeState.value = PlaybackModeSnapshot(
                repeatMode = repeatMode,
                shuffleEnabled = shuffleEnabled,
                canChangePlaybackMode = canChangePlaybackMode,
            )
        }

        private val mutablePlaybackFavoriteState = MutableStateFlow(PlaybackFavoriteSnapshot())

        fun updateSongFavoriteState(
            isFavorite: Boolean,
            canToggleFavorite: Boolean,
        ) {
            mutablePlaybackFavoriteState.value = PlaybackFavoriteSnapshot(
                isFavorite = isFavorite,
                canToggleFavorite = canToggleFavorite,
            )
        }

        private val mutableAudioDecoderInfo = MutableStateFlow<AudioDecoderInfo?>(null)
        val audioDecoderInfo: StateFlow<AudioDecoderInfo?> = mutableAudioDecoderInfo.asStateFlow()

        private val mutableAudioFormatInfo = MutableStateFlow<AudioFormatInfo?>(null)
        val audioFormatInfo: StateFlow<AudioFormatInfo?> = mutableAudioFormatInfo.asStateFlow()

        private val mutablePlaybackState = MutableStateFlow(PlaybackState())
        val playbackState: StateFlow<PlaybackState> = mutablePlaybackState.asStateFlow()

        fun play(context: Context, plan: String) {
            start(context, Intent(context, FuoPlaybackService::class.java).apply {
                action = ACTION_PLAY
                putExtra(EXTRA_PLAN, plan)
            })
        }

        fun pause(context: Context) {
            start(context, Intent(context, FuoPlaybackService::class.java).setAction(ACTION_PAUSE))
        }

        fun resume(context: Context) {
            start(context, Intent(context, FuoPlaybackService::class.java).setAction(ACTION_RESUME))
        }

        fun setVolume(context: Context, volume: Double) {
            if (!volume.isFinite()) return
            val normalized = normalizePlaybackVolume(volume)
            start(
                context,
                Intent(context, FuoPlaybackService::class.java).apply {
                    action = ACTION_SET_VOLUME
                    putExtra(EXTRA_VOLUME, normalized)
                },
            )
        }

        private val singleTrackRepeatEnabled = MutableStateFlow(false)

        internal fun setSingleTrackRepeatEnabled(enabled: Boolean) {
            singleTrackRepeatEnabled.value = enabled
        }

        fun setStopAfterCurrentTrack(context: Context, enabled: Boolean) {
            start(
                context,
                Intent(context, FuoPlaybackService::class.java).apply {
                    action = ACTION_SET_STOP_AFTER_CURRENT
                    putExtra(EXTRA_STOP_AFTER_CURRENT, enabled)
                },
            )
        }

        fun setColorOsTranslationAvailable(context: Context, available: Boolean) {
            start(
                context,
                Intent(context, FuoPlaybackService::class.java).apply {
                    action = ACTION_SET_COLOROS_TRANSLATION_AVAILABLE
                    putExtra(EXTRA_COLOROS_TRANSLATION_AVAILABLE, available)
                },
            )
        }

        fun stop(context: Context) {
            start(context, Intent(context, FuoPlaybackService::class.java).setAction(ACTION_STOP))
        }

        private fun start(context: Context, intent: Intent) {
            context.startService(intent)
        }

        @OptIn(UnstableApi::class)
        internal fun mediaButtonPreferences(
            includeTranslation: Boolean,
            playbackMode: PlaybackModeSnapshot = PlaybackModeSnapshot(),
            favorite: PlaybackFavoriteSnapshot = PlaybackFavoriteSnapshot(),
        ): List<CommandButton> = buildMediaButtonDescriptors(
            includeTranslation = includeTranslation,
            playbackMode = playbackMode,
            favorite = favorite,
        ).map { descriptor ->
            CommandButton.Builder(descriptor.icon).apply {
                when (descriptor.sessionAction) {
                    COLOR_OS_TOGGLE_TRANSLATION_ACTION -> setSessionCommand(COLOR_OS_TRANSLATION_COMMAND)
                    ACTION_SESSION_TOGGLE_FAVORITE -> setSessionCommand(TOGGLE_FAVORITE_COMMAND)
                    ACTION_SESSION_TOGGLE_SHUFFLE -> setSessionCommand(TOGGLE_SHUFFLE_COMMAND)
                    ACTION_SESSION_TOGGLE_REPEAT -> setSessionCommand(TOGGLE_REPEAT_COMMAND)
                    else -> descriptor.playerCommand?.let(::setPlayerCommand)
                }
                setDisplayName(descriptor.displayName)
                if (descriptor.slots.isNotEmpty()) {
                    setSlots(*descriptor.slots.toIntArray())
                }
            }.build()
        }

        @OptIn(UnstableApi::class)
        @Suppress("WrongConstant")
        internal fun queuePlayerCommands(
            commands: Player.Commands,
            canChangePlaybackMode: Boolean = true,
        ): Player.Commands {
            val builder = Player.Commands.Builder()
                .addAll(commands)
                .addAll(*forcedPlayerCommands.toIntArray())
            if (canChangePlaybackMode) {
                builder.add(Player.COMMAND_SET_REPEAT_MODE)
                builder.add(Player.COMMAND_SET_SHUFFLE_MODE)
            } else {
                builder.remove(Player.COMMAND_SET_REPEAT_MODE)
                builder.remove(Player.COMMAND_SET_SHUFFLE_MODE)
            }
            return builder.build()
        }

        internal fun RepeatMode.toMedia3RepeatMode(): Int = repeatModeToMedia3(this)

        internal fun Int.toFuoRepeatMode(): RepeatMode? = media3ToRepeatMode(this)

        internal fun nextRepeatMode(current: RepeatMode): RepeatMode = nextFuoRepeatMode(current)

        @Suppress("DEPRECATION")
        private fun handleMediaButtonEvent(intent: Intent): Boolean {
            if (intent.action != Intent.ACTION_MEDIA_BUTTON) return false
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
            return when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        transportControls?.next()
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        transportControls?.previous()
                    }
                    true
                }
                else -> false
            }
        }
    }

    interface TransportControls {
        fun toggle()
        fun play()
        fun pause()
        fun previous()
        fun next()
        fun setRepeatMode(mode: RepeatMode) = Unit
        fun setShuffleEnabled(enabled: Boolean) = Unit
        fun toggleSongFavorite() = Unit
    }
}

internal data class MediaButtonDescriptor(
    val icon: Int,
    val displayName: String,
    val sessionAction: String? = null,
    val playerCommand: Int? = null,
    val slots: List<Int> = emptyList(),
)

@OptIn(UnstableApi::class)
internal fun buildMediaButtonDescriptors(
    includeTranslation: Boolean,
    playbackMode: FuoPlaybackService.PlaybackModeSnapshot = FuoPlaybackService.PlaybackModeSnapshot(),
    favorite: FuoPlaybackService.PlaybackFavoriteSnapshot = FuoPlaybackService.PlaybackFavoriteSnapshot(),
): List<MediaButtonDescriptor> = buildList {
    if (includeTranslation) {
        add(
            MediaButtonDescriptor(
                icon = CommandButton.ICON_CLOSED_CAPTIONS,
                displayName = "翻译",
                sessionAction = COLOR_OS_TOGGLE_TRANSLATION_ACTION,
            ),
        )
    }
    add(
        MediaButtonDescriptor(
            icon = CommandButton.ICON_PREVIOUS,
            displayName = "上一首",
            playerCommand = Player.COMMAND_SEEK_TO_PREVIOUS,
            slots = listOf(CommandButton.SLOT_BACK),
        ),
    )
    add(
        MediaButtonDescriptor(
            icon = CommandButton.ICON_NEXT,
            displayName = "下一首",
            playerCommand = Player.COMMAND_SEEK_TO_NEXT,
            slots = listOf(CommandButton.SLOT_FORWARD),
        ),
    )
    if (favorite.canToggleFavorite) {
        add(
            MediaButtonDescriptor(
                icon = if (favorite.isFavorite) {
                    CommandButton.ICON_HEART_FILLED
                } else {
                    CommandButton.ICON_HEART_UNFILLED
                },
                displayName = if (favorite.isFavorite) "取消喜欢" else "喜欢",
                sessionAction = FuoPlaybackService.ACTION_SESSION_TOGGLE_FAVORITE,
                slots = listOf(
                    CommandButton.SLOT_FORWARD_SECONDARY,
                    CommandButton.SLOT_OVERFLOW,
                ),
            ),
        )
    }
    if (playbackMode.canChangePlaybackMode) {
        add(
            MediaButtonDescriptor(
                icon = if (playbackMode.shuffleEnabled) {
                    CommandButton.ICON_SHUFFLE_ON
                } else {
                    CommandButton.ICON_SHUFFLE_OFF
                },
                displayName = if (playbackMode.shuffleEnabled) "随机播放" else "顺序播放",
                sessionAction = FuoPlaybackService.ACTION_SESSION_TOGGLE_SHUFFLE,
                slots = listOf(CommandButton.SLOT_OVERFLOW),
            ),
        )
        val (repeatIcon, repeatLabel) = when (playbackMode.repeatMode) {
            RepeatMode.OFF -> CommandButton.ICON_REPEAT_OFF to "不循环"
            RepeatMode.SINGLE -> CommandButton.ICON_REPEAT_ONE to "单曲循环"
            RepeatMode.QUEUE -> CommandButton.ICON_REPEAT_ALL to "列表循环"
        }
        add(
            MediaButtonDescriptor(
                icon = repeatIcon,
                displayName = repeatLabel,
                sessionAction = FuoPlaybackService.ACTION_SESSION_TOGGLE_REPEAT,
                slots = listOf(CommandButton.SLOT_OVERFLOW),
            ),
        )
    }
}

internal fun resolvePlaybackFavoriteSnapshot(
    currentTrackId: String?,
    favoriteState: SongFavoriteUiState,
): FuoPlaybackService.PlaybackFavoriteSnapshot {
    if (currentTrackId.isNullOrBlank() || favoriteState.trackId != currentTrackId || favoriteState.isLoading) {
        return FuoPlaybackService.PlaybackFavoriteSnapshot()
    }
    val canToggleFavorite = favoriteState.canFavorite || favoriteState.canUnfavorite
    return FuoPlaybackService.PlaybackFavoriteSnapshot(
        isFavorite = canToggleFavorite && favoriteState.isFavorite,
        canToggleFavorite = canToggleFavorite,
    )
}

internal fun repeatModeToMedia3(mode: RepeatMode): Int = when (mode) {
    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
    RepeatMode.SINGLE -> Player.REPEAT_MODE_ONE
    RepeatMode.QUEUE -> Player.REPEAT_MODE_ALL
}

internal fun media3ToRepeatMode(repeatMode: Int): RepeatMode? = when (repeatMode) {
    Player.REPEAT_MODE_OFF -> RepeatMode.OFF
    Player.REPEAT_MODE_ONE -> RepeatMode.SINGLE
    Player.REPEAT_MODE_ALL -> RepeatMode.QUEUE
    else -> null
}

internal fun nextFuoRepeatMode(current: RepeatMode): RepeatMode = when (current) {
    RepeatMode.OFF -> RepeatMode.QUEUE
    RepeatMode.QUEUE -> RepeatMode.SINGLE
    RepeatMode.SINGLE -> RepeatMode.OFF
}
