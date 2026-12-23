@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.feeluown.mobile

import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalMusicLyricsMatchingTest {
    @Test
    fun matchMissingLyricsSearchesMetadataAndSavesMatchedLyrics() = runTest {
        val missingLyrics = track(
            id = "local:1",
            title = "晴天",
            artists = "周杰伦",
            album = "叶惠美",
            durationMs = 269_000L,
        )
        val existingLyrics = track(
            id = "local:2",
            title = "七里香",
            artists = "周杰伦",
            album = "七里香",
            lyrics = "[00:00.00]已有歌词",
        )
        val providerTrack = track(
            id = "netease:1",
            title = "晴天",
            artists = "周杰伦",
            album = "叶惠美",
            durationMs = 270_000L,
            isProvider = true,
        )
        val mismatchedProviderTrack = providerTrack.copy(
            id = "netease:2",
            artists = "其他歌手",
            album = "其他专辑",
        )
        val repository = FakeRepository(listOf(missingLyrics, existingLyrics))
        val providerRepository = FakeProvider { keyword ->
            assertEquals("晴天 周杰伦 叶惠美", keyword)
            listOf(mismatchedProviderTrack, providerTrack)
        }.apply {
            lyricsById = mapOf(providerTrack.id to "[00:00.00]故事的小黄花")
        }
        val updates = mutableListOf<Pair<String, Track>>()
        val owner = owner(
            repository = repository,
            providerRepository = providerRepository,
            providers = listOf(Provider("netease")),
            onTrackUpdated = { trackId, updated -> updates += trackId to updated },
            scope = this,
        )

        owner.onPermissionChange(true)
        owner.refresh(forceRefresh = true, showLoading = false)
        advanceUntilIdle()
        owner.matchMissingLyrics()
        advanceUntilIdle()

        val state = owner.uiState.value
        assertEquals("[00:00.00]故事的小黄花", state.tracks.first { it.id == missingLyrics.id }.lyrics)
        assertEquals("[00:00.00]已有歌词", state.tracks.first { it.id == existingLyrics.id }.lyrics)
        assertEquals(listOf(missingLyrics.id), repository.savedLyrics.map { it.first })
        assertEquals(listOf(missingLyrics.id to "[00:00.00]故事的小黄花"), updates.map { it.first to it.second.lyrics })
        assertEquals(1, state.lyricsMatch.matched)
        assertEquals(0, state.lyricsMatch.failed)
        assertEquals(1, state.lyricsMatch.total)
        assertFalse(state.lyricsMatch.isRunning)
        assertEquals("已匹配 1 首歌词", state.lyricsMatch.message)
    }

    @Test
    fun matchMissingLyricsFallsBackToOtherProvidersWithoutSaveWhenNoLyrics() = runTest {
        val localTrack = track(
            id = "local:1",
            title = "稻香",
            artists = "周杰伦",
            album = "魔杰座",
            durationMs = 223_000L,
        )
        val neteaseTrack = track(
            id = "netease:1",
            title = "稻香",
            artists = "周杰伦",
            album = "魔杰座",
            durationMs = 223_000L,
            isProvider = true,
        )
        val qqTrack = track(
            id = "qqmusic:1",
            title = "稻香",
            artists = "周杰伦",
            album = "魔杰座",
            durationMs = 223_000L,
            isProvider = true,
        )
        val repository = FakeRepository(listOf(localTrack))
        val searchedProviders = mutableListOf<String>()
        val providerRepository = FakeProvider { keyword ->
            assertEquals("稻香 周杰伦 魔杰座", keyword)
            emptyList()
        }.apply {
            searchResultsByProvider = mapOf(
                "netease" to listOf(neteaseTrack),
                "qqmusic" to listOf(qqTrack),
            )
            lyricsById = mapOf(qqTrack.id to "[00:00.00]还记得你说家是唯一的城堡")
            onSearch = { keyword, providerId -> searchedProviders += providerId }
        }
        val owner = owner(
            repository = repository,
            providerRepository = providerRepository,
            providers = listOf(Provider("netease"), Provider("qqmusic")),
            scope = this,
        )

        owner.onPermissionChange(true)
        owner.refresh(forceRefresh = true, showLoading = false)
        advanceUntilIdle()
        owner.matchMissingLyrics()
        advanceUntilIdle()

        assertEquals(listOf("netease", "qqmusic"), searchedProviders)
        assertEquals(listOf(localTrack.id), repository.savedLyrics.map { it.first })
        assertEquals(
            "[00:00.00]还记得你说家是唯一的城堡",
            owner.uiState.value.tracks.single().lyrics,
        )
    }

    @Test
    fun matchMissingLyricsDoesNotUseMismatchedSearchResults() = runTest {
        val localTrack = track(
            id = "local:1",
            title = "晴天",
            artists = "周杰伦",
            album = "叶惠美",
            durationMs = 269_000L,
        )
        val mismatched = track(
            id = "netease:1",
            title = "晴天",
            artists = "其他歌手",
            album = "其他专辑",
            durationMs = 269_000L,
            isProvider = true,
        )
        val repository = FakeRepository(listOf(localTrack))
        var lyricsRequested = false
        val providerRepository = FakeProvider { emptyList() }.apply {
            searchResultsByProvider = mapOf("netease" to listOf(mismatched))
            onLyrics = { lyricsRequested = true }
        }
        val owner = owner(
            repository = repository,
            providerRepository = providerRepository,
            providers = listOf(Provider("netease")),
            scope = this,
        )

        owner.onPermissionChange(true)
        owner.refresh(forceRefresh = true, showLoading = false)
        advanceUntilIdle()
        owner.matchMissingLyrics()
        advanceUntilIdle()

        assertFalse(lyricsRequested)
        assertTrue(repository.savedLyrics.isEmpty())
        assertEquals(0, owner.uiState.value.lyricsMatch.matched)
        assertEquals(1, owner.uiState.value.lyricsMatch.failed)
        assertEquals("未找到可匹配的歌词", owner.uiState.value.lyricsMatch.message)
    }

    @Test
    fun matchMissingLyricsSkipsProviderTracksAndReportsNoMissingLyrics() = runTest {
        val localWithLyrics = track(
            id = "local:1",
            title = "晴天",
            artists = "周杰伦",
            album = "叶惠美",
            lyrics = "[00:00.00]已有歌词",
        )
        val providerTrack = track(
            id = "netease:1",
            title = "稻香",
            artists = "周杰伦",
            album = "魔杰座",
            isProvider = true,
        )
        val repository = FakeRepository(listOf(localWithLyrics, providerTrack))
        val owner = owner(
            repository = repository,
            providerRepository = FakeProvider { emptyList() },
            providers = listOf(Provider("netease")),
            scope = this,
        )

        owner.onPermissionChange(true)
        owner.refresh(forceRefresh = true, showLoading = false)
        advanceUntilIdle()
        owner.matchMissingLyrics()
        advanceUntilIdle()

        assertEquals("本地歌曲均已有歌词", owner.uiState.value.lyricsMatch.message)
        assertTrue(repository.savedLyrics.isEmpty())
    }

    @Test
    fun lyricsScoreRanksExactMatchAboveMismatchedArtist() {
        val candidates = listOf(
            track(id = "other", title = "晴天", artists = "其他歌手", album = "其他专辑", isProvider = true),
            track(id = "exact", title = "晴天", artists = "周杰伦", album = "叶惠美", durationMs = 269_000L, isProvider = true),
        )
        val ranked = rankLocalMusicLyricsCandidates(
            title = "晴天",
            artists = "周杰伦",
            album = "叶惠美",
            durationMs = 269_000L,
            candidates = candidates,
            candidateTitle = { it.title },
            candidateArtists = { it.artists },
            candidateAlbum = { it.album },
            candidateDurationMs = { it.durationMs },
            candidateId = { it.id },
        )

        assertEquals(listOf("exact"), ranked.map { it.first.id })
        assertTrue(ranked.single().second > 0.95)
    }

    private data class Track(
        val id: String,
        val title: String,
        val artists: String,
        val album: String,
        val lyrics: String? = null,
        val durationMs: Long? = null,
        val isProvider: Boolean = false,
    )

    private data class Provider(val id: String)
    private data class Directory(val id: String)
    private data class Selection(val mode: Mode, val key: String)
    private enum class Mode { All, Artist, Album }

    private fun track(
        id: String,
        title: String,
        artists: String,
        album: String,
        lyrics: String? = null,
        durationMs: Long? = null,
        isProvider: Boolean = false,
    ) = Track(id, title, artists, album, lyrics, durationMs, isProvider)

    private class FakeRepository(initialTracks: List<Track>) : LocalMusicRepositoryPort<Track, Directory> {
        private var storedTracks = initialTracks
        val savedLyrics = mutableListOf<Pair<String, String>>()
        override val mediaChangeEvents = emptyFlow<Unit>()
        override suspend fun updateScanSettings(excludedDirectoryIds: Set<String>, minDurationSeconds: Int) = Unit
        override suspend fun isDatabaseReady() = true
        override suspend fun isDatabaseStale() = false
        override suspend fun refreshDatabase() = storedTracks
        override suspend fun tracks() = storedTracks
        override suspend fun directories() = emptyList<Directory>()
        override suspend fun updateMetadata(track: Track, title: String, artists: String, album: String) = Unit
        override suspend fun saveLyrics(track: Track, lyrics: String) {
            savedLyrics += track.id to lyrics
            storedTracks = storedTracks.map { item ->
                if (item.id == track.id) item.copy(lyrics = lyrics) else item
            }
        }
    }

    private class FakeProvider(
        private val defaultSearch: (String) -> List<Track>,
    ) : LocalMusicProviderPort<Track> {
        var searchResultsByProvider: Map<String, List<Track>> = emptyMap()
        var lyricsById: Map<String, String> = emptyMap()
        var onSearch: (String, String) -> Unit = { _, _ -> }
        var onLyrics: () -> Unit = {}
        override suspend fun search(keyword: String, providerId: String): List<Track> {
            onSearch(keyword, providerId)
            return searchResultsByProvider[providerId] ?: defaultSearch(keyword)
        }

        override suspend fun lyrics(track: Track): String? {
            onLyrics()
            return lyricsById[track.id]
        }
    }

    private object Operations : LocalMusicFeatureOperations<Track, Provider, Directory, Mode, Selection> {
        override fun trackId(track: Track) = track.id
        override fun trackTitle(track: Track) = track.title
        override fun trackArtists(track: Track) = track.artists
        override fun trackAlbum(track: Track) = track.album
        override fun trackLyrics(track: Track) = track.lyrics
        override fun trackDurationMs(track: Track) = track.durationMs
        override fun isProviderTrack(track: Track) = track.isProvider
        override fun providerTrackId(track: Track): String? = null
        override fun withProviderTrackId(track: Track, providerTrackId: String) = track
        override fun withMetadata(track: Track, title: String, artists: String, album: String) =
            track.copy(title = title, artists = artists, album = album)
        override fun withLyrics(track: Track, lyrics: String) = track.copy(lyrics = lyrics)
        override fun providerId(provider: Provider) = provider.id
        override fun directoryId(directory: Directory) = directory.id
        override fun defaultViewMode() = Mode.All
        override fun isAllViewMode(viewMode: Mode) = viewMode == Mode.All
        override fun collection(viewMode: Mode, key: String) = Selection(viewMode, key)
    }

    private fun owner(
        repository: FakeRepository,
        providerRepository: FakeProvider,
        providers: List<Provider>,
        scope: kotlinx.coroutines.CoroutineScope,
        onTrackUpdated: (String, Track) -> Unit = { _, _ -> },
    ) = createLocalMusicFeatureOwner(
        repository = repository,
        providerRepository = providerRepository,
        operations = Operations,
        providers = { providers },
        selectedSearchProviderId = { null },
        isLocalMusicSectionActive = { true },
        scope = scope,
        openCollectionRoute = {},
        closeCollectionRoute = {},
        persistSettings = { _, _, _ -> },
        onTrackUpdated = onTrackUpdated,
    )
}
