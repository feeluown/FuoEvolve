package org.feeluown.mobile

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppShellPolicyTest {
    @Test
    fun playerTravelFollowsMeasuredAnchorAcrossResizes() {
        assertEquals(720f, playerTravelPx(840f, 120))
        assertEquals(300f, playerTravelPx(420f, 120))
        assertEquals(420f, playerTravelPx(420f, 0))
        assertEquals(20f, playerTravelPx(80f, 120))
        assertEquals(1f, playerTravelPx(0f, 0))
    }

    @Test
    fun shortPlayerDragReboundsAndQuarterTravelCloses() {
        assertFalse(shouldDismissPlayer(0.249f))
        assertTrue(shouldDismissPlayer(0.25f))
        assertTrue(shouldDismissPlayer(1f))
    }

    @Test
    fun homeNeedsCurrentTrackForMiniPlayer() {
        assertTrue(AppRoute.Home.showsMiniPlayer(hasCurrentTrack = true, hasQueueTrack = false))
        assertFalse(AppRoute.Home.showsMiniPlayer(hasCurrentTrack = false, hasQueueTrack = true))
    }

    @Test
    fun detailRoutesUseQueueTrack() {
        val route = AppRoute.TrackDetail(
            NavigationTrack(
                id = "netease:1",
                title = "Song",
                artists = "Artist",
                album = "Album",
                source = "netease",
                sourceType = TrackSourceType.Provider.name,
            )
        )

        assertTrue(route.showsMiniPlayer(hasCurrentTrack = false, hasQueueTrack = true))
        assertFalse(route.showsMiniPlayer(hasCurrentTrack = true, hasQueueTrack = false))
    }

    @Test
    fun playlistMigrationDetailUsesQueueTrack() {
        val route = AppRoute.PlaylistMigrationDetail(
            taskId = "migration-123",
            target = PlaylistMigrationOpenTarget.Review,
        )

        assertTrue(route.showsMiniPlayer(hasCurrentTrack = false, hasQueueTrack = true))
        assertFalse(route.showsMiniPlayer(hasCurrentTrack = true, hasQueueTrack = false))
    }

    @Test
    fun playbackHistoryUsesQueueTrack() {
        assertTrue(AppRoute.PlaybackHistory.showsMiniPlayer(hasCurrentTrack = false, hasQueueTrack = true))
        assertFalse(AppRoute.PlaybackHistory.showsMiniPlayer(hasCurrentTrack = true, hasQueueTrack = false))
    }

    @Test
    fun videoDetailNeverShowsMiniPlayer() {
        val route = AppRoute.VideoDetail(
            NavigationVideo(
                id = "bilibili:BV1",
                title = "Video",
                artists = "Uploader",
                providerId = "bilibili:BV1",
                providerName = "哔哩哔哩",
            )
        )

        assertFalse(route.showsMiniPlayer(hasCurrentTrack = false, hasQueueTrack = true))
        assertFalse(route.showsMiniPlayer(hasCurrentTrack = false, hasQueueTrack = false))
    }

    @Test
    fun utilityRoutesNeverShowMiniPlayer() {
        listOf(
            AppRoute.Search,
            AppRoute.AudioRecognition,
            AppRoute.Settings,
            AppRoute.DebugLogs,
            AppRoute.DownloadManager,
        ).forEach { route ->
            assertFalse(route.showsMiniPlayer(hasCurrentTrack = true, hasQueueTrack = true))
        }
    }

    @Test
    fun miniPlayerInsetTracksActualHeightAndVisibility() {
        assertEquals(112.dp, miniPlayerContentPadding(visible = true, measuredHeight = 112.dp))
        assertEquals(80.dp, miniPlayerContentPadding(visible = true, measuredHeight = 80.dp))
        assertEquals(0.dp, miniPlayerContentPadding(visible = false, measuredHeight = 112.dp))
        assertEquals(0.dp, miniPlayerContentPadding(visible = true, measuredHeight = (-1).dp))
    }
}
