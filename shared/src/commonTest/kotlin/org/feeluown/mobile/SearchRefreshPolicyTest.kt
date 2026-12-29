@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.feeluown.mobile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
    fun editingQueryWhileLoadingCancelsStaleRequestAndPreservesPreviousResults() = runTest {
        val secondStarted = CompletableDeferred<Unit>()
        var cancelledSecond = false
        var calls = 0
        val controller = createController(
            scope = this,
            providerSearch = { keyword, _ ->
                calls += 1
                if (keyword == "first") {
                    ProviderSearchResults(tracks = listOf(track("t1")))
                } else {
                    secondStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelledSecond = true
                    }
                }
            },
        )

        controller.dispatch(SearchAction.QueryChanged("first"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(listOf("t1"), controller.uiState.value.searchResults.map { it.id })

        controller.dispatch(SearchAction.QueryChanged("second"))
        controller.dispatch(SearchAction.Submit)
        runCurrent()
        secondStarted.await()
        assertTrue(controller.uiState.value.isLoading)

        controller.dispatch(SearchAction.QueryChanged("second edited"))
        runCurrent()

        assertTrue(cancelledSecond)
        assertFalse(controller.uiState.value.isLoading)
        assertEquals("second edited", controller.uiState.value.query)
        assertEquals(listOf("t1"), controller.uiState.value.searchResults.map { it.id })
        assertEquals(2, calls)
    }

    @Test
    fun submittingNewSearchWhileLoadingPreventsOutOfOrderOverwrite() = runTest {
        val firstGate = CompletableDeferred<ProviderSearchResults>()
        val secondGate = CompletableDeferred<ProviderSearchResults>()
        val controller = createController(
            scope = this,
            providerSearch = { keyword, _ ->
                if (keyword == "old") firstGate.await() else secondGate.await()
            },
        )

        controller.dispatch(SearchAction.QueryChanged("old"))
        controller.dispatch(SearchAction.Submit)
        runCurrent()

        controller.dispatch(SearchAction.QueryChanged("new"))
        controller.dispatch(SearchAction.Submit)
        runCurrent()

        firstGate.complete(ProviderSearchResults(tracks = listOf(track("stale"))))
        secondGate.complete(ProviderSearchResults(tracks = listOf(track("fresh"))))
        advanceUntilIdle()

        assertEquals(listOf("fresh"), controller.uiState.value.searchResults.map { it.id })
        assertFalse(controller.uiState.value.isLoading)
    }

    @Test
    fun failedSearchPreservesPreviousResultsAndSurfacesFailure() = runTest {
        val controller = createController(
            scope = this,
            providerSearch = { keyword, _ ->
                if (keyword == "ok") {
                    ProviderSearchResults(tracks = listOf(track("kept")))
                } else {
                    throw IllegalStateException("network down")
                }
            },
        )

        controller.dispatch(SearchAction.QueryChanged("ok"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        controller.dispatch(SearchAction.QueryChanged("boom"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(listOf("kept"), controller.uiState.value.searchResults.map { it.id })
        assertEquals("network down", controller.uiState.value.message)
        assertFalse(controller.uiState.value.isLoading)
    }

    @Test
    fun successfulZeroResultSearchClearsPreviousResults() = runTest {
        val controller = createController(
            scope = this,
            providerSearch = { keyword, _ ->
                if (keyword == "ok") {
                    ProviderSearchResults(tracks = listOf(track("old")))
                } else {
                    ProviderSearchResults()
                }
            },
        )

        controller.dispatch(SearchAction.QueryChanged("ok"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(listOf("old"), controller.uiState.value.searchResults.map { it.id })

        controller.dispatch(SearchAction.QueryChanged("none"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(emptyList(), controller.uiState.value.searchResults)
        assertEquals("没有搜索结果", controller.uiState.value.message)
    }

    @Test
    fun clearingQueryOrSubmittingBlankPreservesResultsWhileExplicitClearDropsThem() = runTest {
        val controller = createController(
            scope = this,
            providerSearch = { _, _ -> ProviderSearchResults(tracks = listOf(track("kept"))) },
        )

        controller.dispatch(SearchAction.QueryChanged("song"))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        controller.dispatch(SearchAction.QueryChanged(""))
        controller.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(listOf("kept"), controller.uiState.value.searchResults.map { it.id })
        assertEquals("请输入关键词", controller.uiState.value.message)

        controller.clearResults()

        assertEquals(emptyList(), controller.uiState.value.searchResults)
        assertFalse(controller.uiState.value.isLoading)
    }

    private fun createController(
        scope: CoroutineScope,
        localSearch: suspend (String) -> List<MusicTrack> = { emptyList() },
        providerSearch: suspend (String, String?) -> ProviderSearchResults = { _, _ -> ProviderSearchResults() },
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
            override suspend fun search(keyword: String): List<MusicTrack> = localSearch(keyword)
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
