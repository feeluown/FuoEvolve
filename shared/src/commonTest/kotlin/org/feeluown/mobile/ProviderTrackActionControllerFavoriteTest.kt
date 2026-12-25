package org.feeluown.mobile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProviderTrackActionControllerFavoriteTest {
    @Test
    fun loadPublishesFavoriteStateForLoggedInProviderTrack() = runTest {
        val library = FakeLibrary().apply {
            states["a"] = ProviderResourceState("netease", "a", isFavorite = true, canFavorite = false, canUnfavorite = true)
        }
        val controller = controller(library)

        controller.loadSongFavorite(track("a"))
        assertEquals(SongFavoriteUiState(trackId = "a", isLoading = true), controller.songFavoriteState.value)
        runCurrent()

        assertEquals(
            SongFavoriteUiState(trackId = "a", isFavorite = true, canFavorite = false, canUnfavorite = true, isLoaded = true),
            controller.songFavoriteState.value,
        )
        assertEquals(1, library.stateCalls)

        controller.loadSongFavorite(track("a"))
        runCurrent()
        assertEquals(1, library.stateCalls)
    }

    @Test
    fun loadResetsWithoutRequestWhenLocalLoggedOutOrUnsupported() = runTest {
        val library = FakeLibrary()
        val loggedOut = controller(library, loggedIn = false)
        val unsupported = controller(library, capabilities = ProviderCapabilities("netease", "N"))
        val local = controller(library)

        loggedOut.loadSongFavorite(track("a"))
        unsupported.loadSongFavorite(track("a"))
        local.loadSongFavorite(track("l", TrackSourceType.LocalMediaStore))
        runCurrent()

        assertEquals(SongFavoriteUiState(trackId = "a"), loggedOut.songFavoriteState.value)
        assertEquals(SongFavoriteUiState(trackId = "a"), unsupported.songFavoriteState.value)
        assertEquals(SongFavoriteUiState(trackId = "l"), local.songFavoriteState.value)
        assertEquals(0, library.stateCalls)
    }

    @Test
    fun loadFailureKeepsDefaultStateWithoutFeedback() = runTest {
        val library = FakeLibrary().apply { stateError = IllegalStateException("boom") }
        val errors = mutableListOf<Throwable>()
        val controller = controller(library, errors = errors)

        controller.loadSongFavorite(track("a"))
        runCurrent()

        assertEquals(SongFavoriteUiState(trackId = "a"), controller.songFavoriteState.value)
        assertEquals(null, controller.feedback.value)
        assertEquals(1, errors.size)
    }

    @Test
    fun toggleFavoritesTrackAndRefreshesMineContent() = runTest {
        val library = FakeLibrary()
        val refresh = Counter()
        val controller = controller(library, refresh = refresh)
        val track = track("a")

        controller.loadSongFavorite(track)
        runCurrent()
        controller.toggleSongFavorite(track)
        assertTrue(controller.songFavoriteState.value.isPending)
        assertEquals("正在添加到我喜欢的音乐", controller.feedback.value)
        runCurrent()

        assertEquals(listOf("a" to true), library.setCalls)
        assertEquals(
            SongFavoriteUiState(trackId = "a", isFavorite = true, canFavorite = false, canUnfavorite = true, isLoaded = true),
            controller.songFavoriteState.value,
        )
        assertEquals(1, refresh.count)
        assertEquals("已喜欢", controller.feedback.value)
    }

    @Test
    fun toggleUnfavoritesLoadedFavoriteTrack() = runTest {
        val library = FakeLibrary().apply {
            states["a"] = ProviderResourceState("netease", "a", isFavorite = true, canUnfavorite = true)
        }
        val controller = controller(library)
        val track = track("a")

        controller.loadSongFavorite(track)
        runCurrent()
        controller.toggleSongFavorite(track)
        assertEquals("正在取消喜欢", controller.feedback.value)
        runCurrent()

        assertEquals(listOf("a" to false), library.setCalls)
        assertEquals(
            SongFavoriteUiState(trackId = "a", isFavorite = false, canFavorite = true, canUnfavorite = false, isLoaded = true),
            controller.songFavoriteState.value,
        )
        assertEquals("已取消喜欢", controller.feedback.value)
    }

    @Test
    fun failedToggleKeepsOriginalStateAndSkipsRefresh() = runTest {
        val library = FakeLibrary().apply { result = ProviderMutationResult(false, "") }
        val refresh = Counter()
        val controller = controller(library, refresh = refresh)
        val track = track("a")

        controller.loadSongFavorite(track)
        runCurrent()
        controller.toggleSongFavorite(track)
        runCurrent()

        assertFalse(controller.songFavoriteState.value.isFavorite)
        assertFalse(controller.songFavoriteState.value.isPending)
        assertEquals(0, refresh.count)
        assertEquals("操作失败", controller.feedback.value)

        library.result = null
        library.setError = IllegalStateException("网络错误")
        controller.toggleSongFavorite(track)
        runCurrent()

        assertFalse(controller.songFavoriteState.value.isFavorite)
        assertFalse(controller.songFavoriteState.value.isPending)
        assertEquals("网络错误", controller.feedback.value)
    }

    @Test
    fun toggleDoesNotCallRepositoryWhenLoggedOutUnsupportedOrLocal() = runTest {
        val library = FakeLibrary()
        val loggedOut = controller(library, loggedIn = false)
        val unsupported = controller(library, capabilities = ProviderCapabilities("netease", "N"))
        val local = controller(library)

        loggedOut.toggleSongFavorite(track("a"))
        assertEquals("请先登录", loggedOut.feedback.value)
        unsupported.toggleSongFavorite(track("a"))
        assertEquals("当前音源不支持红心操作", unsupported.feedback.value)
        local.toggleSongFavorite(track("l", TrackSourceType.LocalMediaStore))
        assertEquals("当前音源不支持红心操作", local.feedback.value)
        runCurrent()

        assertFalse(loggedOut.canToggleSongFavorite(track("a")))
        assertFalse(unsupported.canToggleSongFavorite(track("a")))
        assertFalse(local.canToggleSongFavorite(track("l", TrackSourceType.LocalMediaStore)))
        assertTrue(library.setCalls.isEmpty())
        assertEquals(0, library.stateCalls)
    }

    @Test
    fun rapidTogglesAreIgnoredWhilePending() = runTest {
        val library = FakeLibrary().apply { gate = CompletableDeferred() }
        val controller = controller(library)
        val track = track("a")

        controller.loadSongFavorite(track)
        runCurrent()
        controller.toggleSongFavorite(track)
        controller.toggleSongFavorite(track)
        runCurrent()
        assertEquals(1, library.setCalls.size)
        assertTrue(controller.songFavoriteState.value.isPending)

        library.gate!!.complete(Unit)
        runCurrent()
        assertFalse(controller.songFavoriteState.value.isPending)
        assertTrue(controller.songFavoriteState.value.isFavorite)
    }

    @Test
    fun staleLoadResultDoesNotOverwriteNewTrackState() = runTest {
        val gateA = CompletableDeferred<Unit>()
        val library = FakeLibrary().apply {
            gates["a"] = gateA
            states["a"] = ProviderResourceState("netease", "a", isFavorite = true, canUnfavorite = true)
            states["b"] = ProviderResourceState("netease", "b", isFavorite = false, canFavorite = true)
        }
        val controller = controller(library)

        controller.loadSongFavorite(track("a"))
        runCurrent()
        controller.loadSongFavorite(track("b"))
        runCurrent()
        gateA.complete(Unit)
        runCurrent()

        assertEquals(
            SongFavoriteUiState(trackId = "b", isFavorite = false, canFavorite = true, canUnfavorite = false, isLoaded = true),
            controller.songFavoriteState.value,
        )
    }

    @Test
    fun staleToggleResultDoesNotPolluteNewTrackStateButStillRefreshes() = runTest {
        val library = FakeLibrary().apply {
            gate = CompletableDeferred()
            states["b"] = ProviderResourceState("netease", "b", isFavorite = false, canFavorite = true)
        }
        val refresh = Counter()
        val controller = controller(library, refresh = refresh)
        val a = track("a")

        controller.loadSongFavorite(a)
        runCurrent()
        controller.toggleSongFavorite(a)
        runCurrent()
        controller.loadSongFavorite(track("b"))
        runCurrent()
        library.gate!!.complete(Unit)
        runCurrent()

        assertEquals(
            SongFavoriteUiState(trackId = "b", isFavorite = false, canFavorite = true, canUnfavorite = false, isLoaded = true),
            controller.songFavoriteState.value,
        )
        assertEquals(1, refresh.count)
    }

    @Test
    fun loginAfterColdStartTriggersAutomaticLoadAndLogoutClearsState() = runTest {
        val library = FakeLibrary().apply {
            states["a"] = ProviderResourceState("netease", "a", isFavorite = true, canUnfavorite = true)
        }
        var loggedIn = false
        val context = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val controller = controller(library, loggedInProvider = { loggedIn }, contextUpdates = context)
        val track = track("a")

        controller.loadSongFavorite(track)
        runCurrent()
        assertEquals(SongFavoriteUiState(trackId = "a"), controller.songFavoriteState.value)
        assertEquals(0, library.stateCalls)

        loggedIn = true
        context.emit(Unit)
        runCurrent()
        assertEquals(1, library.stateCalls)
        assertEquals(
            SongFavoriteUiState(trackId = "a", isFavorite = true, canUnfavorite = true, isLoaded = true),
            controller.songFavoriteState.value,
        )

        loggedIn = false
        context.emit(Unit)
        runCurrent()
        assertEquals(SongFavoriteUiState(trackId = "a", isFavorite = false, isLoaded = false), controller.songFavoriteState.value)
        assertEquals(1, library.stateCalls)
    }

    @Test
    fun loadResultArrivingAfterLogoutDoesNotRestoreState() = runTest {
        val gate = CompletableDeferred<Unit>()
        val library = FakeLibrary().apply {
            gates["a"] = gate
            states["a"] = ProviderResourceState("netease", "a", isFavorite = true, canUnfavorite = true)
        }
        var loggedIn = true
        val context = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val controller = controller(library, loggedInProvider = { loggedIn }, contextUpdates = context)

        controller.loadSongFavorite(track("a"))
        runCurrent()
        loggedIn = false
        context.emit(Unit)
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(SongFavoriteUiState(trackId = "a"), controller.songFavoriteState.value)
    }

    @Test
    fun toggleAfterLoadFailureRefetchesInsteadOfWriting() = runTest {
        val library = FakeLibrary().apply {
            stateError = IllegalStateException("boom")
            states["a"] = ProviderResourceState("netease", "a", isFavorite = true, canUnfavorite = true)
        }
        val controller = controller(library)
        val track = track("a")

        controller.loadSongFavorite(track)
        runCurrent()
        assertFalse(controller.songFavoriteState.value.isLoaded)

        library.stateError = null
        controller.toggleSongFavorite(track)
        runCurrent()

        assertTrue(library.setCalls.isEmpty())
        assertEquals(2, library.stateCalls)
        assertEquals(
            SongFavoriteUiState(trackId = "a", isFavorite = true, canUnfavorite = true, isLoaded = true),
            controller.songFavoriteState.value,
        )
    }

    @Test
    fun toggleRejectedWhenLoadedStateSupportsNeitherDirection() = runTest {
        val library = FakeLibrary().apply {
            states["a"] = ProviderResourceState("netease", "a", isFavorite = false, canFavorite = false, canUnfavorite = false)
        }
        val controller = controller(library)
        val track = track("a")

        controller.loadSongFavorite(track)
        runCurrent()
        controller.toggleSongFavorite(track)
        runCurrent()

        assertTrue(library.setCalls.isEmpty())
        assertEquals("当前音源不支持红心操作", controller.feedback.value)
    }

    private fun TestScope.controller(
        library: FakeLibrary,
        loggedIn: Boolean = true,
        capabilities: ProviderCapabilities = ProviderCapabilities(
            providerId = "netease",
            providerName = "网易云音乐",
            canFavoriteSong = true,
            canUnfavoriteSong = true,
        ),
        refresh: Counter = Counter(),
        errors: MutableList<Throwable> = mutableListOf(),
        loggedInProvider: () -> Boolean = { loggedIn },
        capabilitiesProvider: () -> ProviderCapabilities = { capabilities },
        contextUpdates: Flow<Unit> = emptyFlow(),
    ): ProviderTrackActionController = ProviderTrackActionController(
        providerCatalogRepository = FakeCatalog,
        providerLibrary = library,
        scope = backgroundScope,
        navigation = FakeNavigation,
        providerCapabilities = { mapOf("netease" to capabilitiesProvider()) },
        isProviderLoggedIn = { loggedInProvider() },
        openMediaItem = {},
        openTrackDetail = {},
        searchTrackText = { _, _ -> },
        removeDislikedTrack = {},
        refreshMineContent = { refresh.count += 1 },
        setLoading = {},
        setMessage = {},
        onError = { errors += it },
        providerContextUpdates = contextUpdates,
    )

    private fun track(id: String, sourceType: TrackSourceType = TrackSourceType.Provider) = MusicTrack(
        id = id,
        title = id,
        artists = "Artist",
        album = "Album",
        source = if (sourceType == TrackSourceType.Provider) "netease" else "",
        sourceType = sourceType,
        providerId = id,
    )

    private class Counter { var count = 0 }

    private class FakeLibrary : ProviderLibraryRepository {
        val states = mutableMapOf<String, ProviderResourceState>()
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val setCalls = mutableListOf<Pair<String, Boolean>>()
        var stateCalls = 0
        var stateError: Throwable? = null
        var setError: Throwable? = null
        var result: ProviderMutationResult? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun songFavoriteState(track: MusicTrack): ProviderResourceState {
            stateCalls += 1
            gates[track.id]?.await()
            stateError?.let { throw it }
            return states[track.id]
                ?: ProviderResourceState("netease", track.id, isFavorite = false, canFavorite = true, canUnfavorite = false)
        }

        override suspend fun setSongFavorite(track: MusicTrack, favorite: Boolean): ProviderMutationResult {
            setCalls += track.id to favorite
            gate?.await()
            setError?.let { throw it }
            return result ?: ProviderMutationResult(true, "")
        }
    }

    private object FakeCatalog : ProviderCatalogRepository {
        override suspend fun features(): List<ProviderFeature> = emptyList()
        override suspend fun loadFeature(feature: ProviderFeature): ProviderContentSection = ProviderContentSection(feature)
        override suspend fun playlistTracks(playlist: ProviderPlaylist): List<MusicTrack> = emptyList()
        override suspend fun mediaItemTracks(item: MediaRef): List<MusicTrack> = emptyList()
    }

    private object FakeNavigation : PlaybackNavigationPort {
        override val isFullPlayerOpen: Boolean = false
        override val isQueueOpen: Boolean = false
        override fun openFullPlayer() = Unit
        override fun closeFullPlayer() = Unit
        override fun toggleQueue() = Unit
    }
}
