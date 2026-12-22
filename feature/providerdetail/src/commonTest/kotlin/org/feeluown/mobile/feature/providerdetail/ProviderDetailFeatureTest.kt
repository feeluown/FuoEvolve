package org.feeluown.mobile.feature.providerdetail

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ProviderDetailFeatureTest {
    @Test
    fun featureDetailPrefetchMergesPagesAndPlayAllUsesCompleteQueue() = runTest {
        val port = FeaturePort()
        val owner = createProviderFeatureDetailFeatureOwner(port, backgroundScope)
        val feature = FakeFeature("daily", "每日推荐", "netease")

        owner.activate(feature)
        runCurrent()
        assertEquals(listOf("a", "b"), owner.state.value.tracks.map(FakeTrack::id))
        assertTrue(owner.state.value.hasMore)

        owner.prefetchIfNeeded(1)
        runCurrent()
        assertEquals(listOf("a", "b", "c"), owner.state.value.tracks.map(FakeTrack::id))
        assertFalse(owner.state.value.hasMore)

        owner.playAll()
        runCurrent()
        assertEquals(listOf("a", "b", "c"), port.played.map(FakeTrack::id))
    }

    @Test
    fun playlistPermissionsAndRemovalStayOwnedByFeature() = runTest {
        val port = PlaylistPort()
        val owner = createProviderPlaylistDetailFeatureOwner(port, backgroundScope)
        val playlist = FakePlaylist("p1", "我的歌单", "qqmusic")
        val track = FakeTrack("t1", "歌曲", "qqmusic")

        owner.activate(playlist, FakeCategory.Mine)
        runCurrent()

        assertTrue(owner.canRemove(track))
        assertTrue(owner.canDelete())

        owner.remove(track)
        runCurrent()

        assertTrue(owner.state.value.tracks.isEmpty())
        assertEquals(listOf("qqmusic"), port.mutations)
    }

    @Test
    fun playlistFavoriteStateAndMutationStayOwnedByFeature() = runTest {
        val port = PlaylistPort()
        val owner = createProviderPlaylistDetailFeatureOwner(port, backgroundScope)
        val playlist = FakePlaylist("p1", "收藏歌单", "qqmusic")

        owner.activate(playlist, FakeCategory.Other)
        runCurrent()

        assertTrue(owner.canToggleFavorite())
        assertFalse(owner.state.value.favoriteState.isFavorite)

        owner.toggleFavorite()
        runCurrent()

        assertTrue(owner.state.value.favoriteState.isFavorite)
        assertEquals(listOf(true), port.favoriteMutations)
        assertEquals(listOf("qqmusic"), port.mutations)
    }

    @Test
    fun playlistRefreshDoesNotCancelFavoriteMutation() = runTest {
        val port = PlaylistPort()
        val owner = createProviderPlaylistDetailFeatureOwner(port, backgroundScope)
        val playlist = FakePlaylist("p1", "收藏歌单", "qqmusic")
        val gate = CompletableDeferred<Unit>()
        port.favoriteGate = gate

        owner.activate(playlist, FakeCategory.Other)
        runCurrent()

        owner.toggleFavorite()
        runCurrent()
        assertTrue(owner.state.value.isFavoriteLoading)

        owner.refresh()
        runCurrent()

        assertTrue(owner.state.value.isFavoriteLoading)
        assertEquals(listOf(true), port.favoriteMutations)

        gate.complete(Unit)
        runCurrent()

        assertTrue(owner.state.value.favoriteState.isFavorite)
        assertFalse(owner.state.value.isFavoriteLoading)
        assertEquals(listOf("qqmusic"), port.mutations)
    }

    @Test
    fun playlistQueryUpdatesReloadFromProviderWithQuery() = runTest {
        val port = PlaylistPort()
        val playlist = FakePlaylist("p1", "歌单", "netease")
        port.pageProvider = { offset, query ->
            if (query == null) {
                ProviderPlaylistDetailPage(
                    playlist = playlist,
                    tracks = listOf(FakeTrack("t1", "默认", "netease")),
                    nextOffset = 1,
                    hasMore = false,
                )
            } else {
                ProviderPlaylistDetailPage(
                    playlist = playlist,
                    tracks = listOf(FakeTrack("t2", "结果", "netease")),
                    nextOffset = 1,
                    hasMore = false,
                )
            }
        }
        val owner = createProviderPlaylistDetailFeatureOwner(port, backgroundScope)

        owner.activate(playlist, FakeCategory.Other)
        runCurrent()
        assertEquals(listOf("t1"), owner.state.value.tracks.map(FakeTrack::id))
        assertEquals(listOf<FakeQuery?>(null), port.loadedQueries)

        val query = FakeQuery(keyword = "结果", sort = "view")
        owner.updateQuery(query)
        runCurrent()

        assertEquals(listOf("t2"), owner.state.value.tracks.map(FakeTrack::id))
        assertEquals(listOf(null, query), port.loadedQueries)

        owner.play(0)
        runCurrent()
        assertEquals(1, port.recordedPlaybackCount)
        assertEquals(listOf("t2"), port.playedSelections.single().first.map(FakeTrack::id))
        assertEquals(0, port.playedSelections.single().second)
    }

    @Test
    fun mediaItemFavoriteStateAndMutationStayOwnedByFeature() = runTest {
        val port = MediaPort()
        val owner = createProviderMediaItemDetailFeatureOwner(port, backgroundScope)
        val item = FakeMediaItem("artist:qqmusic:mid", "歌手", "qqmusic")

        owner.activate(item)
        runCurrent()

        assertTrue(owner.canToggleFavorite())
        owner.toggleFavorite()
        runCurrent()

        assertTrue(owner.state.value.favoriteState.isFavorite)
        assertEquals(listOf(true), port.favoriteMutations)
        assertEquals(listOf("qqmusic"), port.mutations)
    }

    @Test
    fun videoFullscreenIsFeatureLocalState() = runTest {
        val port = VideoPort()
        val owner = createProviderVideoDetailFeatureOwner(port, backgroundScope)
        val video = FakeVideo("v1", "MV", "netease")

        owner.activate(video)
        runCurrent()
        assertEquals("stream:v1", owner.state.value.payload)

        owner.toggleFullscreen()
        assertTrue(owner.state.value.isFullscreen)
    }

    private data class FakeFeature(val id: String, val title: String, val providerId: String)
    private data class FakeTrack(val id: String, val title: String = id, val source: String = "")
    private data class FakeQuery(val keyword: String = "", val sort: String = "")
    private data class FakeContent(
        val tracks: List<FakeTrack>,
        val nextOffset: Int,
        val hasMore: Boolean,
    )
    private data class FakePlaylist(val id: String, val title: String, val providerId: String)
    private data class FakeMediaItem(val id: String, val title: String, val providerId: String)
    private enum class FakeCategory { Mine, Other }
    private data class FakeVideo(val id: String, val title: String, val providerId: String)

    private class FeaturePort : ProviderFeatureDetailPort<FakeFeature, FakeContent, FakeTrack> {
        var played = emptyList<FakeTrack>()

        override suspend fun loadPage(feature: FakeFeature, offset: Int): FakeContent = when (offset) {
            0 -> FakeContent(listOf(FakeTrack("a"), FakeTrack("b")), nextOffset = 2, hasMore = true)
            else -> FakeContent(listOf(FakeTrack("b"), FakeTrack("c")), nextOffset = 4, hasMore = false)
        }

        override fun featureId(feature: FakeFeature) = feature.id
        override fun featureTitle(feature: FakeFeature) = feature.title
        override fun featureProviderId(feature: FakeFeature) = feature.providerId
        override fun isDynamicQueueFeature(feature: FakeFeature) = false
        override fun contentTracks(content: FakeContent) = content.tracks
        override fun contentNextOffset(content: FakeContent) = content.nextOffset
        override fun contentHasMore(content: FakeContent) = content.hasMore
        override fun contentIsLoginRequired(content: FakeContent) = false
        override fun contentErrorMessage(content: FakeContent): String? = null
        override fun contentProviderName(content: FakeContent) = "测试来源"
        override fun contentCount(content: FakeContent) = content.tracks.size
        override fun mergeContent(current: FakeContent?, page: FakeContent): FakeContent {
            if (current == null) return page
            val seen = current.tracks.mapTo(mutableSetOf(), FakeTrack::id)
            return page.copy(tracks = current.tracks + page.tracks.filter { seen.add(it.id) })
        }
        override fun errorMessage(throwable: Throwable, fallback: String, providerId: String?) =
            throwable.message ?: fallback
        override fun open(feature: FakeFeature) = Unit
        override fun close() = Unit
        override fun playFeatureTracks(tracks: List<FakeTrack>, index: Int, feature: FakeFeature) {
            played = tracks
        }
        override fun playTracks(tracks: List<FakeTrack>, index: Int) {
            played = tracks
        }
    }

    private class PlaylistPort : ProviderPlaylistDetailPort<FakePlaylist, FakeCategory, FakeTrack, FakeQuery> {
        val mutations = mutableListOf<String>()
        val favoriteMutations = mutableListOf<Boolean>()
        var favoriteGate: CompletableDeferred<Unit>? = null
        var recordedPlaybackCount = 0
        val loadedQueries = mutableListOf<FakeQuery?>()
        val playedSelections = mutableListOf<Pair<List<FakeTrack>, Int>>()
        val playedAllSelections = mutableListOf<List<FakeTrack>>()
        var pageProvider: (suspend (Int, FakeQuery?) -> ProviderPlaylistDetailPage<FakePlaylist, FakeTrack>)? = null

        override suspend fun loadPage(
            playlist: FakePlaylist,
            offset: Int,
            query: FakeQuery?,
        ): ProviderPlaylistDetailPage<FakePlaylist, FakeTrack> {
            loadedQueries += query
            return pageProvider?.invoke(offset, query) ?: ProviderPlaylistDetailPage(
                playlist = playlist,
                tracks = listOf(FakeTrack("t1", "歌曲", playlist.providerId)),
                nextOffset = 1,
                hasMore = false,
            )
        }

        override suspend fun removeTrack(playlist: FakePlaylist, track: FakeTrack) =
            ProviderDetailMutationResult(true, "已移除")
        override suspend fun deletePlaylist(playlist: FakePlaylist) = ProviderDetailMutationResult(true)
        override suspend fun loadFavoriteState(playlist: FakePlaylist) =
            ProviderDetailFavoriteState(canFavorite = true)
        override suspend fun setFavorite(playlist: FakePlaylist, favorite: Boolean): ProviderDetailMutationResult {
            favoriteMutations += favorite
            favoriteGate?.await()
            return ProviderDetailMutationResult(true, if (favorite) "收藏成功" else "已取消收藏")
        }
        override suspend fun recordPlayback(playlist: FakePlaylist) {
            recordedPlaybackCount += 1
        }
        override fun playlistId(playlist: FakePlaylist) = playlist.id
        override fun playlistTitle(playlist: FakePlaylist) = playlist.title
        override fun playlistProviderId(playlist: FakePlaylist) = playlist.providerId
        override fun trackId(track: FakeTrack) = track.id
        override fun trackTitle(track: FakeTrack) = track.title
        override fun trackBelongsToProvider(track: FakeTrack, providerId: String) = track.source == providerId
        override fun isMinePlaylistCategory(category: FakeCategory?) = category == FakeCategory.Mine
        override fun isLoggedIn(providerId: String) = true
        override fun canRemoveSongFromPlaylist(providerId: String) = true
        override fun canDeletePlaylist(providerId: String) = true
        override fun errorMessage(throwable: Throwable, fallback: String, providerId: String?) =
            throwable.message ?: fallback
        override fun open(playlist: FakePlaylist, category: FakeCategory?) = Unit
        override fun close() = Unit
        override fun playPlaylistTracks(tracks: List<FakeTrack>, index: Int, playlistId: String) {
            playedSelections += tracks to index
        }
        override fun playAllPlaylistTracks(tracks: List<FakeTrack>, playlistId: String) {
            playedAllSelections += tracks
        }
        override fun appendPlaylistTracks(playlistId: String, tracks: List<FakeTrack>) = Unit
        override fun onProviderMutation(providerId: String) {
            mutations += providerId
        }
    }

    private class MediaPort : ProviderMediaItemDetailPort<FakeMediaItem, FakeTrack> {
        val mutations = mutableListOf<String>()
        val favoriteMutations = mutableListOf<Boolean>()

        override suspend fun loadPage(
            item: FakeMediaItem,
            tracksOffset: Int,
            albumsOffset: Int,
        ) = ProviderMediaItemDetailPage(
            item = item,
            tracks = emptyList<FakeTrack>(),
            albums = emptyList<FakeMediaItem>(),
            tracksNextOffset = 0,
            tracksHasMore = false,
            albumsNextOffset = 0,
            albumsHasMore = false,
        )

        override suspend fun loadFavoriteState(item: FakeMediaItem) =
            ProviderDetailFavoriteState(canFavorite = true)

        override suspend fun setFavorite(item: FakeMediaItem, favorite: Boolean): ProviderDetailMutationResult {
            favoriteMutations += favorite
            return ProviderDetailMutationResult(true, if (favorite) "收藏成功" else "已取消收藏")
        }

        override fun itemId(item: FakeMediaItem) = item.id
        override fun itemTitle(item: FakeMediaItem) = item.title
        override fun itemProviderId(item: FakeMediaItem) = item.providerId
        override fun trackId(track: FakeTrack) = track.id
        override fun errorMessage(throwable: Throwable, fallback: String, providerId: String?) = fallback
        override fun open(item: FakeMediaItem) = Unit
        override fun close() = Unit
        override fun playTracks(tracks: List<FakeTrack>, index: Int) = Unit
        override fun onProviderMutation(providerId: String) {
            mutations += providerId
        }
    }

    private class VideoPort : ProviderVideoDetailPort<FakeVideo, String> {
        override suspend fun loadPlayback(video: FakeVideo) = ProviderVideoPlaybackResult(video, "stream:${video.id}")
        override fun videoId(video: FakeVideo) = video.id
        override fun videoTitle(video: FakeVideo) = video.title
        override fun videoProviderId(video: FakeVideo) = video.providerId
        override fun errorMessage(throwable: Throwable, fallback: String, providerId: String?) = fallback
        override fun open(video: FakeVideo) = Unit
        override fun close() = Unit
    }
}
