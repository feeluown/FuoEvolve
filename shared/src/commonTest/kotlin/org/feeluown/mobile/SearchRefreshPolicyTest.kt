@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.feeluown.mobile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SearchRefreshPolicyTest {
    @Test
    fun historySuggestionsPrioritizePrefixMatchesCaseInsensitively() {
        val history = listOf(
            "我的Jay歌单",
            "jay chou",
            "JJ Lin",
            "Jay Live",
            "周杰伦",
        )

        assertEquals(
            listOf("jay chou", "Jay Live", "我的Jay歌单"),
            filterSearchHistorySuggestions("  JAY ", history),
        )
    }

    @Test
    fun historySuggestionsExcludeExactMatchDeduplicateAndRespectLimit() {
        val history = listOf(
            "Jay",
            "jay",
            "Jay 1",
            "JAY 1",
            "Jay 2",
            "Jay 3",
            "Jay 4",
        )

        assertEquals(
            listOf("Jay 1", "Jay 2"),
            filterSearchHistorySuggestions("jay", history, limit = 2),
        )
    }

    @Test
    fun historySuggestionsReturnEmptyForBlankQueryOrNonPositiveLimit() {
        val history = listOf("Jay", "林俊杰")
        assertEquals(emptyList(), filterSearchHistorySuggestions("", history))
        assertEquals(emptyList(), filterSearchHistorySuggestions("   ", history))
        assertEquals(emptyList(), filterSearchHistorySuggestions("j", history, limit = 0))
    }

    @Test
    fun bindingsPreserveProviderResultsWithFailureAndClearOnZeroSuccess() = runTest {
        val controller = createController(
            scope = this,
            providerSearch = { keyword, _ ->
                when (keyword) {
                    "ok" -> ProviderSearchResults(tracks = listOf(track("kept")))
                    "boom" -> throw IllegalStateException("network down")
                    else -> ProviderSearchResults()
                }
            },
        )

        controller.dispatch(SearchAction.QueryChanged("ok"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(listOf("kept"), controller.uiState.value.searchResults.map { it.id })
        assertNull(controller.uiState.value.providerSearchResults.failure)

        controller.dispatch(SearchAction.QueryChanged("boom"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(listOf("kept"), controller.uiState.value.searchResults.map { it.id })
        assertEquals(listOf("kept"), controller.uiState.value.providerSearchResults.tracks.map { it.id })
        assertNotNull(controller.uiState.value.providerSearchResults.failure)

        controller.dispatch(SearchAction.QueryChanged("none"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(emptyList(), controller.uiState.value.searchResults)
        assertEquals(emptyList(), controller.uiState.value.providerSearchResults.tracks)
        assertNull(controller.uiState.value.providerSearchResults.failure)
    }

    private fun createController(
        scope: CoroutineScope,
        providerSearch: suspend (String, String?) -> ProviderSearchResults,
    ): SearchFeatureController = createSearchFeatureController(
        providerRepository = object : ProviderSearchRepository {
            override suspend fun search(keyword: String, providerId: String?): List<MusicTrack> =
                providerSearch(keyword, providerId).tracks

            override suspend fun searchAll(keyword: String, providerId: String?): ProviderSearchResults =
                providerSearch(keyword, providerId)
        },
        localRepository = object : LocalMusicRepository {
            override suspend fun updateScanSettings(settings: LocalMusicScanSettings) = Unit
            override suspend fun directories(): List<LocalMusicDirectory> = emptyList()
            override suspend fun tracks(): List<MusicTrack> = emptyList()
            override suspend fun refreshDatabase(): List<MusicTrack> = emptyList()
            override suspend fun search(keyword: String): List<MusicTrack> = emptyList()
        },
        scope = scope,
        providerIdsForSearch = { listOf("netease") },
        providerExists = { it == "netease" },
        openSearch = {},
        onPreferencesChanged = { _, _ -> },
    )

    private fun track(id: String): MusicTrack = MusicTrack(
        id = id,
        title = id,
        artists = "Artist",
        album = "Album",
        source = "netease",
        sourceType = TrackSourceType.Provider,
        providerId = id,
        providerName = "网易云音乐",
    )
}
