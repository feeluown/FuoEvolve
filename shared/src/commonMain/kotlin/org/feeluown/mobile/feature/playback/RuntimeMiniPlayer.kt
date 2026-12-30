package org.feeluown.mobile

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.feeluown.mobile.core.model.TrackRef
import org.feeluown.mobile.playback.api.PlaybackSession
import org.feeluown.mobile.playback.api.PlaybackSessionState
import org.feeluown.mobile.playback.api.PlaybackSessionStatus

private val MiniPlayerPreviousControlBreakpoint = 420.dp

/** Compact, elevated playback surface; playback state and track-cover motion remain authoritative. */
@Composable
internal fun RuntimeMiniPlayer(
    playbackSession: PlaybackSession,
    transitionDirection: TrackChangeDirection,
    waveformAnimationDisabled: Boolean,
    onOpenFullPlayer: () -> Unit,
) {
    val state by playbackSession.state.collectAsStateWithLifecycle()
    val isLoadingAudio = state.status == PlaybackSessionStatus.Loading
    val isWideLayout = LocalAppLayoutInfo.current.useWideLayout
    val openPlayerInteractionSource = remember { MutableInteractionSource() }
    val contentSizeSpec = FuoMotion.defaultSpatialSpec<IntSize>()
    val controlFadeSpec = FuoMotion.fastEffectsSpec<Float>()
    val containerShape = if (isWideLayout) FuoVisualTokens.group else FuoVisualTokens.floating
    val subtitleColor by animateColorAsState(
        targetValue = if (isLoadingAudio) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = FuoMotion.fastEffectsSpec(),
        label = "mini player subtitle color",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = if (isWideLayout) 0.dp else FuoSpacing.sm,
                vertical = if (isWideLayout) 0.dp else FuoSpacing.xs,
            ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(containerShape)
                .fuoInteractive()
                .fuoPressFeedback(
                    interactionSource = openPlayerInteractionSource,
                    pressedScale = FuoMotion.prominentPressedScale,
                )
                .clickable(
                    interactionSource = openPlayerInteractionSource,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onOpenFullPlayer,
                ),
            shape = containerShape,
            color = FuoSurfaceColors.floating(MaterialTheme.colorScheme),
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = FuoElevation.floating,
        ) {
            Column {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val showPrevious = shouldShowMiniPlayerPreviousControl(maxWidth, isWideLayout)
                    Row(
                        modifier = Modifier.padding(
                            horizontal = FuoSpacing.lg,
                            vertical = FuoSpacing.sm,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(FuoSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        state.currentTrack?.let { track ->
                            RuntimeMiniPlayerCover(
                                track = track,
                                transitionDirection = transitionDirection,
                                isLoading = isLoadingAudio,
                                modifier = Modifier.size(if (isWideLayout) 48.dp else 56.dp),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(FuoSpacing.xs),
                        ) {
                            AnimatedContent(
                                targetState = state.currentTrack,
                                contentKey = { it?.id },
                                transitionSpec = {
                                    fadeIn(controlFadeSpec) togetherWith fadeOut(controlFadeSpec)
                                },
                                label = "mini player metadata",
                            ) { track ->
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(FuoSpacing.xs),
                                ) {
                                    Text(
                                        text = track?.title ?: "未播放",
                                        style = if (isWideLayout) {
                                            MaterialTheme.typography.titleSmall
                                        } else {
                                            MaterialTheme.typography.titleMedium
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (isLoadingAudio) {
                                            "正在加载音频"
                                        } else {
                                            track?.let(::runtimeArtistAlbumLabel) ?: "选择一首音乐开始播放"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = subtitleColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            key(state.currentTrack?.id) { RuntimeMiniPlayerLyricLine(state) }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(FuoSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AnimatedVisibility(
                                visible = showPrevious,
                                enter = fadeIn(controlFadeSpec) + expandHorizontally(contentSizeSpec),
                                exit = fadeOut(controlFadeSpec) + shrinkHorizontally(contentSizeSpec),
                            ) {
                                RoundControlButton(
                                    imageVector = Icons.Filled.SkipPrevious,
                                    contentDescription = "上一首",
                                    onClick = playbackSession::previous,
                                    size = 48.dp,
                                    iconSize = 24.dp,
                                )
                            }
                            PlayPauseButton(
                                isPlaying = state.status == PlaybackSessionStatus.Playing,
                                isLoading = state.status == PlaybackSessionStatus.Loading,
                                onClick = playbackSession::toggle,
                                size = if (isWideLayout) 48.dp else 56.dp,
                                iconSize = if (isWideLayout) 26.dp else 30.dp,
                                prominent = !isWideLayout,
                            )
                            RoundControlButton(
                                imageVector = Icons.Filled.SkipNext,
                                contentDescription = "下一首",
                                onClick = playbackSession::next,
                                size = 48.dp,
                                iconSize = 24.dp,
                            )
                        }
                    }
                }
                RuntimeMiniPlayerProgress(
                    state = state,
                    isLoadingAudio = isLoadingAudio,
                    waveformAnimationDisabled = waveformAnimationDisabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FuoSpacing.lg)
                        .padding(bottom = FuoSpacing.sm),
                )
            }
        }
    }
}

internal fun shouldShowMiniPlayerPreviousControl(maxWidth: Dp, isWideLayout: Boolean): Boolean =
    isWideLayout || maxWidth >= MiniPlayerPreviousControlBreakpoint

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RuntimeMiniPlayerProgress(
    state: PlaybackSessionState,
    isLoadingAudio: Boolean,
    waveformAnimationDisabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val progressFadeSpec = FuoMotion.fastEffectsSpec<Float>()
    val duration = state.durationMs.takeIf { it > 0 }
    val showDeterminate = !isLoadingAudio && duration != null
    if (!isLoadingAudio && duration == null) {
        Box(modifier.height(5.dp))
        return
    }
    val targetProgress = if (duration != null) {
        state.positionMs.coerceIn(0, duration).toFloat() / duration
    } else {
        0f
    }
    val progress by key(state.currentTrack?.id) {
        animateFloatAsState(
            targetValue = targetProgress,
            animationSpec = progressFadeSpec,
            label = "mini player progress",
        )
    }
    AnimatedContent(
        targetState = showDeterminate,
        transitionSpec = {
            fadeIn(animationSpec = progressFadeSpec) togetherWith fadeOut(animationSpec = progressFadeSpec)
        },
        modifier = modifier.height(5.dp),
        label = "mini player progress mode",
    ) { determinate ->
        if (determinate) {
            PlaybackProgressIndicator(
                progress = { progress },
                isPlaying = state.status == PlaybackSessionStatus.Playing,
                waveformAnimationDisabled = waveformAnimationDisabled,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp))
            }
        }
    }
}

@Composable
private fun RuntimeMiniPlayerLyricLine(state: PlaybackSessionState) {
    val lines = remember(state.lyrics) { parseLyrics(state.lyrics) }
    val currentIndex = currentLyricIndex(lines, state.lyricsPositionMs)
    val currentLine = lines.getOrNull(currentIndex)?.text.orEmpty()
    val lyricSpatialSpec = FuoMotion.defaultSpatialSpec<IntOffset>()
    val lyricEffectsSpec = FuoMotion.fastEffectsSpec<Float>()

    AnimatedContent(
        targetState = RuntimeMiniPlayerLyricState(currentIndex, currentLine),
        transitionSpec = {
            val direction = if (targetState.index >= initialState.index) 1 else -1
            val enterOffset: (Int) -> Int = { height -> if (direction > 0) height else -height }
            val exitOffset: (Int) -> Int = { height -> if (direction > 0) -height else height }
            (slideInVertically(
                animationSpec = lyricSpatialSpec,
                initialOffsetY = enterOffset,
            ) + fadeIn(animationSpec = lyricEffectsSpec)) togetherWith
                (slideOutVertically(
                    animationSpec = lyricSpatialSpec,
                    targetOffsetY = exitOffset,
                ) + fadeOut(animationSpec = lyricEffectsSpec))
        },
        modifier = Modifier.fillMaxWidth(),
        label = "mini player lyric line",
    ) { lyric ->
        Text(
            text = lyric.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private data class RuntimeMiniPlayerLyricState(val index: Int, val text: String)

@Composable
private fun RuntimeMiniPlayerCover(
    track: TrackRef,
    transitionDirection: TrackChangeDirection,
    isLoading: Boolean,
    modifier: Modifier,
) {
    val artwork = rememberPlayerArtwork(track.coverUrl, 128, isLoading)
    val coverSpatialSpec = FuoMotion.defaultSpatialSpec<IntOffset>()
    val coverEffectsSpec = FuoMotion.defaultEffectsSpec<Float>()
    Box(modifier = modifier) {
        AnimatedContent(
            targetState = artwork,
            transitionSpec = {
                runtimeMiniPlayerCoverTransition(
                    direction = transitionDirection,
                    spatialSpec = coverSpatialSpec,
                    effectsSpec = coverEffectsSpec,
                )
            },
            modifier = Modifier.fillMaxSize(),
            contentKey = { it.url },
            label = "player cover transition",
        ) { frame ->
            PlayerArtwork(frame, track.title, Modifier.fillMaxSize().clip(FuoVisualTokens.artwork))
        }
    }
}

private fun runtimeMiniPlayerCoverTransition(
    direction: TrackChangeDirection,
    spatialSpec: FiniteAnimationSpec<IntOffset>,
    effectsSpec: FiniteAnimationSpec<Float>,
): ContentTransform {
    val directionMultiplier = if (direction == TrackChangeDirection.Next) 1 else -1
    return (
        slideInHorizontally(
            initialOffsetX = { width -> width * directionMultiplier },
            animationSpec = spatialSpec,
        ) + fadeIn(animationSpec = effectsSpec)
        ) togetherWith (
        slideOutHorizontally(
            targetOffsetX = { width -> -width * directionMultiplier },
            animationSpec = spatialSpec,
        ) + fadeOut(animationSpec = effectsSpec)
        )
}

private fun runtimeArtistAlbumLabel(track: TrackRef): String =
    listOf(track.artists, track.album)
        .filter(String::isNotBlank)
        .joinToString(" · ")
