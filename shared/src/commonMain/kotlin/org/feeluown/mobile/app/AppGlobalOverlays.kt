package org.feeluown.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

internal fun playerTravelPx(height: Float, anchor: Int): Float =
    (height - anchor).coerceAtLeast(height * 0.25f).coerceAtLeast(1f)

internal fun shouldDismissPlayer(fraction: Float): Boolean = fraction >= 0.25f

private class PlayerDrag(val initial: Float) {
    var fraction by mutableFloatStateOf(initial)
    var released by mutableStateOf(false)
}

@Composable
internal fun AppGlobalOverlays(uiGraph: AppUiGraph, anchorHeightPx: Int) {
    val playback = uiGraph.playback
    val layoutInfo = LocalAppLayoutInfo.current
    val motion = FuoMotion.defaultSpatialSpec<Float>()
    val open = playback.isFullPlayerOpen
    val queueOpen = playback.navigation.isQueueOpen
    val collapse = remember { Animatable(1f) }
    var drag by remember { mutableStateOf<PlayerDrag?>(null) }
    val transitioning by remember { derivedStateOf { collapse.isRunning || collapse.value < 1f } }
    val anchor by rememberUpdatedState(anchorHeightPx)
    val close by rememberUpdatedState(playback.navigation::closeFullPlayer)

    LaunchedEffect(open, drag, drag?.released, queueOpen) {
        val gesture = drag
        if (gesture != null && !gesture.released && open && !queueOpen) return@LaunchedEffect
        if (gesture != null) {
            collapse.snapTo(gesture.fraction)
            drag = null
            // Clearing the gesture restarts this effect with the latest navigation target.
            return@LaunchedEffect
        }
        collapse.animateTo(if (open) 0f else 1f, motion)
    }

    PlatformBackHandler(
        enabled = playback.isFullPlayerOpen && !playback.navigation.isQueueOpen,
        onBack = playback.navigation::closeFullPlayer,
    )

    if (open || transitioning || drag != null) {
        CompositionLocalProvider(
            LocalAppLayoutInfo provides layoutInfo.copy(isLandscape = layoutInfo.useFullPlayerTwoPane),
        ) {
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(open, queueOpen) {
                        if (!open || queueOpen) return@pointerInput
                        detectVerticalDragGestures(
                            onDragStart = {
                                drag = PlayerDrag(drag?.fraction ?: collapse.value.coerceIn(0f, 1f))
                            },
                            onDragCancel = { drag?.released = true },
                            onDragEnd = {
                                drag?.let {
                                    if (shouldDismissPlayer(it.fraction - it.initial)) close()
                                    it.released = true
                                }
                            },
                        ) { _, delta ->
                            drag?.let {
                                val travel = playerTravelPx(size.height.toFloat(), anchor)
                                it.fraction = (it.fraction + delta / travel).coerceIn(0f, 1f)
                            }
                        }
                    }
                    .graphicsLayer {
                        val t = drag?.fraction ?: collapse.value.coerceIn(0f, 1f)
                        translationY = playerTravelPx(size.height, anchor) * t
                        alpha = 1f - t * t
                        scaleX = 1f - 0.04f * t
                        shape = RoundedCornerShape(28.dp * t)
                        clip = t > 0f
                    },
            ) {
                RuntimeFullPlayer()
            }
        }
    }
    LocalMetadataDialog()
    PlaylistTargetFeatureDialog(
        actions = playback.playlists,
        localPlaylist = uiGraph.localPlaylist,
    )
    TrackArtistTargetFeatureDialog(playback.providerTrackActions)
}
