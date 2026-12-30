package org.feeluown.mobile

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

internal data class PlayerArtworkFrame(val url: String?, val image: ImageBitmap?)

@Composable
internal fun rememberPlayerArtwork(url: String?, sizePx: Int, loading: Boolean): PlayerArtworkFrame {
    val image = rememberPlatformCoverImage(url, maxSizePx = sizePx)
    // Reuse the mini player's cached thumbnail until the full resolution image arrives.
    val preview = if (sizePx > 128 && image == null) rememberPlatformCoverImage(url, 128) else null
    val bitmap = image ?: preview
    var frame by remember { mutableStateOf(PlayerArtworkFrame(url, bitmap)) }
    LaunchedEffect(url, bitmap, loading) {
        // A missing or failed image must not leave the previous song on screen indefinitely.
        if (bitmap == null && frame.image != null && (loading || !url.isNullOrBlank())) delay(450)
        frame = PlayerArtworkFrame(url, bitmap)
    }
    return frame
}

@Composable
internal fun PlayerArtwork(frame: PlayerArtworkFrame, title: String, modifier: Modifier) {
    if (frame.image != null) {
        Image(frame.image, title, modifier, contentScale = ContentScale.Crop)
    } else {
        PlatformCoverArt(title, null, modifier, CoverPlaceholder.Song)
    }
}

@Composable
fun PlayerCover(
    track: MusicTrack,
    transitionDirection: TrackChangeDirection = TrackChangeDirection.Next,
    isLoading: Boolean = false,
    cornerRadius: androidx.compose.ui.unit.Dp = 12.dp,
    modifier: Modifier = Modifier,
) {
    if (materialExploreFeatureIcon(track) != null) {
        CoverBox(track, cornerRadius, modifier)
        return
    }
    val artwork = rememberPlayerArtwork(track.coverUrl, 768, isLoading)
    val coverSpatialSpec = FuoMotion.defaultSpatialSpec<IntOffset>()
    val coverEffectsSpec = FuoMotion.defaultEffectsSpec<Float>()
    Box(modifier = modifier) {
        AnimatedContent(
            targetState = artwork,
            transitionSpec = { playerCoverTransition(transitionDirection, coverSpatialSpec, coverEffectsSpec) },
            modifier = Modifier.fillMaxSize(),
            contentKey = { it.url },
            label = "player cover transition",
        ) { frame ->
            PlayerArtwork(frame, track.title, Modifier.fillMaxSize().clip(RoundedCornerShape(cornerRadius)))
        }
    }
}

/** Motion tokens are read in composition, then passed into the non-composable transition lambda. */
private fun playerCoverTransition(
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

enum class PlayerVisualTab(val title: String) {
    Cover("封面"),
    Lyrics("歌词"),
}

@Composable
fun QueueRepeatModeHeader(isFmQueue: Boolean, repeatMode: RepeatMode, onRepeat: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "播放模式",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(FuoSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isFmQueue) FmModeBadge() else RepeatModeTextButton(repeatMode, onRepeat)
        }
    }
}

@Composable
fun FmModeBadge() {
    Surface(
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        tonalElevation = FuoElevation.content,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Text(
            text = "FM",
            modifier = Modifier.padding(horizontal = FuoSpacing.md, vertical = FuoSpacing.sm),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}

@Composable
fun RepeatModeTextButton(repeatMode: RepeatMode, onRepeat: () -> Unit) {
    val repeatIcon = when (repeatMode) {
        RepeatMode.OFF -> Icons.Filled.Repeat
        RepeatMode.QUEUE -> Icons.Filled.Repeat
        RepeatMode.SINGLE -> Icons.Filled.RepeatOne
    }
    FilterChip(
        selected = repeatMode != RepeatMode.OFF,
        onClick = onRepeat,
        label = { Text(repeatMode.label, maxLines = 1) },
        leadingIcon = { Icon(repeatIcon, contentDescription = null, modifier = Modifier.size(18.dp)) },
    )
}

fun emptyDisplayTrack() = MusicTrack(
    id = "empty",
    title = "FeelUOwn",
    artists = "",
    album = "",
    source = "",
    sourceType = TrackSourceType.LocalMediaStore,
)

@Composable
fun PlayerControls(
    state: PlaybackState,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    dense: Boolean = false,
    shuffleEnabled: Boolean = false,
    repeatMode: RepeatMode = RepeatMode.QUEUE,
    shuffleAvailable: Boolean = true,
    onShuffle: (() -> Unit)? = null,
    onRepeat: (() -> Unit)? = null,
    favoriteAction: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.animateContentSize(animationSpec = FuoMotion.defaultSpatialSpec()),
        horizontalArrangement = if (compact) Arrangement.spacedBy(FuoSpacing.sm) else Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!compact && onShuffle != null) {
            RoundControlButton(
                imageVector = Icons.Filled.Shuffle,
                contentDescription = if (shuffleAvailable) "随机播放" else "私人 FM 使用顺序播放",
                onClick = onShuffle,
                size = 48.dp,
                iconSize = 24.dp,
                selected = shuffleEnabled,
                enabled = shuffleAvailable,
            )
        }
        RoundControlButton(
            imageVector = Icons.Filled.SkipPrevious,
            contentDescription = "上一首",
            onClick = onPrevious,
            size = 48.dp,
            iconSize = if (compact) 24.dp else 26.dp,
        )
        PlayPauseButton(
            isPlaying = state.status == PlayerStatus.Playing,
            isLoading = state.status == PlayerStatus.Loading,
            onClick = onToggle,
            size = when {
                compact -> 48.dp
                dense -> 56.dp
                else -> 64.dp
            },
            iconSize = when {
                compact -> 26.dp
                dense -> 30.dp
                else -> 34.dp
            },
            prominent = !compact,
        )
        RoundControlButton(
            imageVector = Icons.Filled.SkipNext,
            contentDescription = "下一首",
            onClick = onNext,
            size = 48.dp,
            iconSize = if (compact) 24.dp else 26.dp,
        )
        if (!compact) {
            favoriteAction?.invoke()
            if (onRepeat != null) RepeatModeTextButton(repeatMode, onRepeat)
        }
    }
}

@Composable
fun RoundControlButton(
    imageVector: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp = 48.dp,
    iconSize: androidx.compose.ui.unit.Dp = 26.dp,
    prominent: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    val buttonSize = if (size < FuoMinimumTouchTarget) FuoMinimumTouchTarget else size
    val interactionSource = remember { MutableInteractionSource() }
    val effectsSpec = FuoMotion.fastEffectsSpec<androidx.compose.ui.graphics.Color>()
    val containerColor by animateColorAsState(
        targetValue = if (prominent || selected) {
            MaterialTheme.colorScheme.primary
        } else {
            FuoSurfaceColors.selected(MaterialTheme.colorScheme)
        },
        animationSpec = effectsSpec,
        label = "round control button container color",
    )
    val contentColor by animateColorAsState(
        targetValue = if (prominent || selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        animationSpec = effectsSpec,
        label = "round control button content color",
    )
    IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        ),
        modifier = Modifier
            .size(buttonSize)
            .fuoPressFeedback(interactionSource = interactionSource, enabled = enabled),
    ) {
        Icon(imageVector, contentDescription = contentDescription, modifier = Modifier.size(iconSize))
    }
}

/** The primary playback affordance has a rounded-square silhouette; small controls stay round. */
@Composable
fun PlayPauseButton(
    isPlaying: Boolean,
    isLoading: Boolean,
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp = 52.dp,
    iconSize: androidx.compose.ui.unit.Dp = 28.dp,
    prominent: Boolean = false,
) {
    val buttonSize = if (size < FuoMinimumTouchTarget) FuoMinimumTouchTarget else size
    val shape = if (prominent) FuoVisualTokens.floating else MaterialTheme.shapes.extraLarge
    val interactionSource = remember { MutableInteractionSource() }
    val effectsSpec = FuoMotion.fastEffectsSpec<androidx.compose.ui.graphics.Color>()
    val iconFadeSpec = FuoMotion.fastEffectsSpec<Float>()
    val containerColor by animateColorAsState(
        targetValue = if (prominent) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        animationSpec = effectsSpec,
        label = "play pause button container color",
    )
    val contentColor by animateColorAsState(
        targetValue = if (prominent) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        animationSpec = effectsSpec,
        label = "play pause button content color",
    )
    Surface(
        modifier = Modifier
            .size(buttonSize)
            .clip(shape)
            .fuoPressFeedback(
                interactionSource = interactionSource,
                enabled = !isLoading,
                pressedScale = FuoMotion.prominentPressedScale,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = if (isLoading) null else LocalIndication.current,
                enabled = !isLoading,
                role = Role.Button,
                onClick = onClick,
            ),
        color = containerColor,
        contentColor = contentColor,
        tonalElevation = FuoElevation.content,
        shape = shape,
    ) {
        Box(contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = isLoading,
                transitionSpec = {
                    fadeIn(animationSpec = iconFadeSpec) togetherWith fadeOut(animationSpec = iconFadeSpec)
                },
                label = "play pause loading transition",
            ) { loading ->
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(iconSize)
                            .semantics { contentDescription = "正在加载" },
                        strokeWidth = 2.dp,
                        color = contentColor,
                    )
                } else {
                    PlayPauseMorphIcon(isPlaying = isPlaying, modifier = Modifier.size(iconSize))
                }
            }
        }
    }
}

@Composable
private fun PlayPauseMorphIcon(isPlaying: Boolean, modifier: Modifier = Modifier) {
    val morphProgress by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = FuoMotion.defaultSpatialSpec(),
        label = "play pause icon morph",
    )
    val color = LocalContentColor.current
    val description = if (isPlaying) "暂停" else "播放"
    Canvas(modifier = modifier.semantics { contentDescription = description }) {
        val scaleX = size.width / 24f
        val scaleY = size.height / 24f
        fun lerp(start: Float, end: Float): Float = start + (end - start) * morphProgress
        fun drawMorphPolygon(play: FloatArray, pause: FloatArray) {
            val path = Path()
            path.moveTo(lerp(play[0], pause[0]) * scaleX, lerp(play[1], pause[1]) * scaleY)
            var index = 2
            while (index < play.size) {
                path.lineTo(
                    lerp(play[index], pause[index]) * scaleX,
                    lerp(play[index + 1], pause[index + 1]) * scaleY,
                )
                index += 2
            }
            path.close()
            drawPath(path = path, color = color)
        }
        drawMorphPolygon(
            play = floatArrayOf(7f, 4.5f, 18.5f, 12f, 7f, 12f, 7f, 4.5f),
            pause = floatArrayOf(6.5f, 5f, 10.5f, 5f, 10.5f, 19f, 6.5f, 19f),
        )
        drawMorphPolygon(
            play = floatArrayOf(7f, 12f, 18.5f, 12f, 7f, 19.5f, 7f, 12f),
            pause = floatArrayOf(13.5f, 5f, 17.5f, 5f, 17.5f, 19f, 13.5f, 19f),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlaybackProgressIndicator(
    progress: () -> Float,
    isPlaying: Boolean,
    waveformAnimationDisabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (waveformAnimationDisabled) {
        LinearProgressIndicator(progress = progress, modifier = modifier)
    } else {
        LinearWavyProgressIndicator(
            progress = progress,
            modifier = modifier,
            amplitude = { value ->
                if (isPlaying) WavyProgressIndicatorDefaults.indicatorAmplitude(value) else 0f
            },
        )
    }
}

@Composable
fun ProgressBlock(
    state: PlaybackState,
    onSeek: (Long) -> Unit,
    waveformAnimationDisabled: Boolean = false,
) {
    val duration = state.durationMs.takeIf { it > 0 } ?: 1L
    val canSeek = state.currentTrack != null &&
        state.durationMs > 0 &&
        state.status != PlayerStatus.Idle &&
        state.status != PlayerStatus.Loading &&
        state.status != PlayerStatus.Error
    var isSeeking by remember(state.currentTrack?.id) { mutableStateOf(false) }
    var seekPosition by remember(state.currentTrack?.id) {
        mutableStateOf(state.positionMs.coerceIn(0, duration).toFloat())
    }
    val animatedSeekPosition by key(state.currentTrack?.id, duration) {
        animateFloatAsState(
            targetValue = seekPosition.coerceIn(0f, duration.toFloat()),
            animationSpec = FuoMotion.fastEffectsSpec(),
            label = "player progress",
        )
    }
    val displayedSeekPosition = if (isSeeking) seekPosition else animatedSeekPosition

    LaunchedEffect(state.positionMs, duration, isSeeking, canSeek) {
        if (!isSeeking || !canSeek) {
            seekPosition = state.positionMs.coerceIn(0, duration).toFloat()
            if (!canSeek) isSeeking = false
        }
    }

    key(state.currentTrack?.id, duration) {
        val sliderState = rememberSliderState(
            value = displayedSeekPosition.coerceIn(0f, duration.toFloat()),
            trackRange = 0f..duration.toFloat(),
        )
        sliderState.value = displayedSeekPosition.coerceIn(0f, duration.toFloat())
        Slider(
            state = sliderState,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            onValueChange = {
                sliderState.value = it
                isSeeking = true
                seekPosition = it
            },
            onValueChangeFinished = {
                if (isSeeking && canSeek) {
                    onSeek(seekPosition.toLong().coerceIn(0, duration))
                    isSeeking = false
                }
            },
            enabled = canSeek,
            track = { trackState ->
                PlaybackProgressIndicator(
                    progress = { trackState.value / duration.toFloat() },
                    isPlaying = canSeek && state.status == PlayerStatus.Playing,
                    waveformAnimationDisabled = waveformAnimationDisabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            formatMs(if (isSeeking) seekPosition.toLong() else state.positionMs),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            formatMs(state.durationMs),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun PlaybackPartList(
    parts: List<PlaybackPart>,
    currentPartIndex: Int,
    onPartClick: (Int) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 56.dp, bottom = FuoSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(FuoSpacing.xs),
    ) {
        Text(
            text = "分 P 列表",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        parts.forEachIndexed { index, part ->
            val selected = index == currentPartIndex
            val interactionSource = remember { MutableInteractionSource() }
            val colorSpec = FuoMotion.fastEffectsSpec<androidx.compose.ui.graphics.Color>()
            val containerColor by animateColorAsState(
                targetValue = if (selected) {
                    FuoSurfaceColors.selected(MaterialTheme.colorScheme)
                } else {
                    FuoSurfaceColors.section(MaterialTheme.colorScheme)
                },
                animationSpec = colorSpec,
                label = "playback part container color",
            )
            val contentColor by animateColorAsState(
                targetValue = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                animationSpec = colorSpec,
                label = "playback part content color",
            )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(FuoVisualTokens.content)
                    .fuoInteractive()
                    .fuoPressFeedback(interactionSource = interactionSource)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = LocalIndication.current,
                        role = Role.Button,
                    ) { onPartClick(index) },
                color = containerColor,
                contentColor = contentColor,
                shape = FuoVisualTokens.content,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = FuoSpacing.md, vertical = FuoSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(FuoSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "P${index + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                        text = part.title.ifBlank { "未命名分段" },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    part.durationMs?.takeIf { it > 0 }?.let {
                        Text(text = formatMs(it), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
