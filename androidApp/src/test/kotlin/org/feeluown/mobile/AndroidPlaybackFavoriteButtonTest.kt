package org.feeluown.mobile

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class AndroidPlaybackFavoriteButtonTest {
    @Test
    fun favoriteButtonOmittedWhenCannotToggle() {
        val buttons = buildMediaButtonDescriptors(
            includeTranslation = false,
            playbackMode = FuoPlaybackService.PlaybackModeSnapshot(canChangePlaybackMode = true),
            favorite = FuoPlaybackService.PlaybackFavoriteSnapshot(isFavorite = true, canToggleFavorite = false),
        )

        assertNull(buttons.firstOrNull { it.sessionAction == FuoPlaybackService.ACTION_SESSION_TOGGLE_FAVORITE })
    }

    @Test
    fun unfavoritedButtonUsesUnfilledHeartAndPreferredSlots() {
        val buttons = buildMediaButtonDescriptors(
            includeTranslation = false,
            playbackMode = FuoPlaybackService.PlaybackModeSnapshot(canChangePlaybackMode = true),
            favorite = FuoPlaybackService.PlaybackFavoriteSnapshot(isFavorite = false, canToggleFavorite = true),
        )

        val favoriteIndex = buttons.indexOfFirst { it.sessionAction == FuoPlaybackService.ACTION_SESSION_TOGGLE_FAVORITE }
        val nextIndex = buttons.indexOfFirst { it.icon == CommandButton.ICON_NEXT }
        val shuffleIndex = buttons.indexOfFirst { it.sessionAction == FuoPlaybackService.ACTION_SESSION_TOGGLE_SHUFFLE }
        assertTrue(favoriteIndex > nextIndex)
        assertTrue(favoriteIndex < shuffleIndex)

        val favoriteButton = buttons[favoriteIndex]
        assertEquals(CommandButton.ICON_HEART_UNFILLED, favoriteButton.icon)
        assertEquals("喜欢", favoriteButton.displayName)
        assertEquals(FuoPlaybackService.ACTION_SESSION_TOGGLE_FAVORITE, favoriteButton.sessionAction)
        assertEquals(
            listOf(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW),
            favoriteButton.slots,
        )
    }

    @Test
    fun favoritedButtonUsesFilledHeartAndUnlikeLabel() {
        val buttons = buildMediaButtonDescriptors(
            includeTranslation = true,
            playbackMode = FuoPlaybackService.PlaybackModeSnapshot(canChangePlaybackMode = false),
            favorite = FuoPlaybackService.PlaybackFavoriteSnapshot(isFavorite = true, canToggleFavorite = true),
        )

        val favoriteButton = buttons.single { it.sessionAction == FuoPlaybackService.ACTION_SESSION_TOGGLE_FAVORITE }
        assertEquals(CommandButton.ICON_HEART_FILLED, favoriteButton.icon)
        assertEquals("取消喜欢", favoriteButton.displayName)
        assertEquals(
            listOf(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW),
            favoriteButton.slots,
        )
    }

    @Test
    fun favoriteSnapshotGuardsAgainstStaleOrLoadingState() {
        val loading = resolvePlaybackFavoriteSnapshot(
            currentTrackId = "track-1",
            favoriteState = SongFavoriteUiState(
                trackId = "track-1",
                isFavorite = true,
                canUnfavorite = true,
                isLoading = true,
            ),
        )
        assertFalse(loading.canToggleFavorite)
        assertFalse(loading.isFavorite)

        val mismatched = resolvePlaybackFavoriteSnapshot(
            currentTrackId = "track-2",
            favoriteState = SongFavoriteUiState(
                trackId = "track-1",
                isFavorite = true,
                canUnfavorite = true,
            ),
        )
        assertFalse(mismatched.canToggleFavorite)
        assertFalse(mismatched.isFavorite)

        val matched = resolvePlaybackFavoriteSnapshot(
            currentTrackId = "track-1",
            favoriteState = SongFavoriteUiState(
                trackId = "track-1",
                isFavorite = true,
                canUnfavorite = true,
            ),
        )
        assertTrue(matched.canToggleFavorite)
        assertTrue(matched.isFavorite)

        val noTrack = resolvePlaybackFavoriteSnapshot(
            currentTrackId = null,
            favoriteState = SongFavoriteUiState(
                trackId = "track-1",
                isFavorite = true,
                canUnfavorite = true,
            ),
        )
        assertFalse(noTrack.canToggleFavorite)
        assertFalse(noTrack.isFavorite)

        val readOnly = resolvePlaybackFavoriteSnapshot(
            currentTrackId = "track-1",
            favoriteState = SongFavoriteUiState(
                trackId = "track-1",
                isFavorite = true,
                canFavorite = false,
                canUnfavorite = false,
            ),
        )
        assertFalse(readOnly.canToggleFavorite)
        assertFalse(readOnly.isFavorite)
    }
}
