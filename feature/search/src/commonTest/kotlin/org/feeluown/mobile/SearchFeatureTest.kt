@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.feeluown.mobile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchFeatureTest {
    @Test
    fun ownerOwnsUiStateAndDispatchesSearchActions() = runTest {
        val persistedPreferences = mutableListOf<Pair<SearchScope, String?>>()
        val owner = createOwner(
            scope = this,
            onPreferencesChanged = { searchScope, providerId -> persistedPreferences += searchScope to providerId },
        )

        assertEquals(ProviderSearchTab.Comprehensive, owner.uiState.value.providerSearchTab)

        owner.dispatch(SearchAction.ScopeChanged(SearchScope.Local))
        owner.dispatch(SearchAction.ProviderChanged("netease"))
        owner.dispatch(SearchAction.QueryChanged("hello"))
        owner.dispatch(SearchAction.ProviderTabChanged(ProviderSearchTab.Albums))

        assertEquals("hello", owner.uiState.value.query)
        assertEquals(SearchScope.Provider, owner.uiState.value.searchScope)
        assertEquals("netease", owner.uiState.value.selectedSearchProviderId)
        assertEquals(ProviderSearchTab.Albums, owner.uiState.value.providerSearchTab)
        assertEquals(
            listOf(
                SearchScope.Local to null,
                SearchScope.Provider to "netease",
            ),
            persistedPreferences,
        )
    }

    @Test
    fun applyingPersistedPreferencesDoesNotWriteThemBack() = runTest {
        var writes = 0
        val owner = createOwner(
            scope = this,
            onPreferencesChanged = { _, _ -> writes += 1 },
        )

        owner.applyPreferences(SearchScope.Provider, "netease")

        assertEquals(SearchScope.Provider, owner.uiState.value.searchScope)
        assertEquals("netease", owner.uiState.value.selectedSearchProviderId)
        assertEquals(0, writes)
    }

    @Test
    fun globalSearchMergesLocalAndProviderTracksByIdentity() = runTest {
        val local = listOf(TestTrack("local:1"), TestTrack("shared"))
        val provider = TestProviderResults(
            tracks = listOf(TestTrack("shared"), TestTrack("netease:2")),
            playlistCount = 1,
        )
        val owner = createOwner(
            scope = this,
            localSearch = { local },
            providerSearch = { _, _ -> provider },
        )

        owner.dispatch(SearchAction.QueryChanged("song"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(listOf("local:1", "shared", "netease:2"), owner.uiState.value.searchResults.map { it.id })
        assertEquals(provider, owner.uiState.value.providerSearchResults)
        assertEquals("搜索到 4 项", owner.uiState.value.message)
        assertFalse(owner.uiState.value.isLoading)
    }

    @Test
    fun clearResultsDropsLoadedResults() = runTest {
        val owner = createOwner(
            scope = this,
            localSearch = { listOf(TestTrack("local:1")) },
            providerSearch = { _, _ -> TestProviderResults(listOf(TestTrack("provider:1"))) },
        )

        owner.dispatch(SearchAction.QueryChanged("song"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        owner.clearResults()

        assertEquals(emptyList(), owner.uiState.value.searchResults)
        assertEquals(TestProviderResults(), owner.uiState.value.providerSearchResults)
        assertFalse(owner.uiState.value.isLoading)
    }

    @Test
    fun clearResultsPreventsCancelledSearchFromRepublishing() = runTest {
        var started = false
        val owner = createOwner(
            scope = this,
            providerSearch = { _, _ ->
                started = true
                awaitCancellation()
            },
        )

        owner.dispatch(SearchAction.QueryChanged("song"))
        owner.dispatch(SearchAction.Submit)
        runCurrent()
        assertTrue(started)

        owner.clearResults()
        advanceUntilIdle()

        assertEquals(emptyList(), owner.uiState.value.searchResults)
        assertEquals(TestProviderResults(), owner.uiState.value.providerSearchResults)
        assertFalse(owner.uiState.value.isLoading)
    }

    @Test
    fun recognitionResultResetsScopeAndBuildsSearchQuery() = runTest {
        var opened = 0
        val owner = createOwner(
            scope = this,
            openSearch = { opened += 1 },
        )
        owner.applyPreferences(SearchScope.Provider, "netease")
        owner.dispatch(SearchAction.ProviderTabChanged(ProviderSearchTab.Playlists))

        owner.searchRecognitionResult("Song", listOf("Artist A", "Artist B"))
        advanceUntilIdle()

        assertEquals("Song Artist A / Artist B", owner.uiState.value.query)
        assertEquals(SearchScope.All, owner.uiState.value.searchScope)
        assertEquals(null, owner.uiState.value.selectedSearchProviderId)
        assertEquals(ProviderSearchTab.Comprehensive, owner.uiState.value.providerSearchTab)
        assertEquals(1, opened)
    }

    @Test
    fun editingQueryWhileLoadingCancelsInFlightRequestAtomicallyAndPreservesResults() = runTest {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        val owner = createOwner(
            scope = this,
            providerSearch = { keyword, _ ->
                if (keyword == "first") {
                    TestProviderResults(tracks = listOf(TestTrack("t1")), playlistCount = 2)
                } else {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
            },
        )

        owner.dispatch(SearchAction.QueryChanged("first"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        owner.dispatch(SearchAction.QueryChanged("second"))
        owner.dispatch(SearchAction.Submit)
        runCurrent()
        started.await()
        assertTrue(owner.uiState.value.isLoading)

        owner.dispatch(SearchAction.QueryChanged("edited"))
        assertEquals("edited", owner.uiState.value.query)
        assertFalse(owner.uiState.value.isLoading)
        assertNull(owner.uiState.value.message)
        assertEquals(listOf("t1"), owner.uiState.value.searchResults.map { it.id })
        assertEquals(2, owner.uiState.value.providerSearchResults.playlistCount)

        runCurrent()
        assertTrue(cancelled)
    }

    @Test
    fun submittingNewSearchWhileLoadingIgnoresStaleCompletion() = runTest {
        val firstGate = CompletableDeferred<TestProviderResults>()
        val secondGate = CompletableDeferred<TestProviderResults>()
        val owner = createOwner(
            scope = this,
            providerSearch = { keyword, _ ->
                if (keyword == "old") firstGate.await() else secondGate.await()
            },
        )

        owner.dispatch(SearchAction.QueryChanged("old"))
        owner.dispatch(SearchAction.Submit)
        runCurrent()

        owner.dispatch(SearchAction.QueryChanged("new"))
        owner.dispatch(SearchAction.Submit)
        runCurrent()

        firstGate.complete(TestProviderResults(tracks = listOf(TestTrack("stale"))))
        secondGate.complete(TestProviderResults(tracks = listOf(TestTrack("fresh"))))
        advanceUntilIdle()

        assertEquals(listOf("fresh"), owner.uiState.value.searchResults.map { it.id })
        assertFalse(owner.uiState.value.isLoading)
    }

    @Test
    fun failedAndTimedOutSearchesPreservePreviousResultsAndAttachError() = runTest {
        val owner = createOwner(
            scope = this,
            providerSearch = { keyword, _ ->
                when (keyword) {
                    "ok" -> TestProviderResults(tracks = listOf(TestTrack("kept")), playlistCount = 1)
                    "timeout" -> {
                        delay(30_000)
                        TestProviderResults()
                    }
                    else -> throw IllegalStateException("network down")
                }
            },
        )

        owner.dispatch(SearchAction.QueryChanged("ok"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        owner.dispatch(SearchAction.QueryChanged("boom"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(listOf("kept"), owner.uiState.value.searchResults.map { it.id })
        assertEquals(1, owner.uiState.value.providerSearchResults.playlistCount)
        assertEquals("network down", owner.uiState.value.providerSearchResults.errorMessage)
        assertEquals("network down", owner.uiState.value.message)
        assertFalse(owner.uiState.value.isLoading)

        owner.dispatch(SearchAction.QueryChanged("timeout"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(listOf("kept"), owner.uiState.value.searchResults.map { it.id })
        assertEquals(1, owner.uiState.value.providerSearchResults.playlistCount)
        assertFalse(owner.uiState.value.isLoading)
        assertTrue(owner.uiState.value.providerSearchResults.errorMessage != null)
    }

    @Test
    fun providerErrorWithZeroResultsPreservesPreviousResultsWhileZeroSuccessClears() = runTest {
        val owner = createOwner(
            scope = this,
            providerSearch = { keyword, _ ->
                when (keyword) {
                    "ok" -> TestProviderResults(tracks = listOf(TestTrack("old")), playlistCount = 1)
                    "err" -> TestProviderResults(errorMessage = "upstream error")
                    else -> TestProviderResults()
                }
            },
        )

        owner.dispatch(SearchAction.QueryChanged("ok"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        owner.dispatch(SearchAction.QueryChanged("err"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(listOf("old"), owner.uiState.value.searchResults.map { it.id })
        assertEquals("upstream error", owner.uiState.value.providerSearchResults.errorMessage)
        assertEquals("upstream error", owner.uiState.value.message)

        owner.dispatch(SearchAction.QueryChanged("none"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(emptyList(), owner.uiState.value.searchResults)
        assertEquals(TestProviderResults(), owner.uiState.value.providerSearchResults)
        assertEquals("没有搜索结果", owner.uiState.value.message)
    }

    @Test
    fun blankSubmitPreservesExistingResults() = runTest {
        val owner = createOwner(
            scope = this,
            providerSearch = { _, _ -> TestProviderResults(tracks = listOf(TestTrack("kept"))) },
        )

        owner.dispatch(SearchAction.QueryChanged("song"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        owner.dispatch(SearchAction.QueryChanged(""))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()

        assertEquals(listOf("kept"), owner.uiState.value.searchResults.map { it.id })
        assertEquals("请输入关键词", owner.uiState.value.message)
    }

    @Test
    fun clearResultsUpdatesStateAndFreshCollectorAfterPreviousCollectorCancelled() = runTest {
        val owner = createOwner(
            scope = this,
            providerSearch = { _, _ -> TestProviderResults(tracks = listOf(TestTrack("t1"))) },
        )

        val firstObserved = mutableListOf<List<String>>()
        val firstCollector = launch {
            owner.uiState.collect { state -> firstObserved += state.searchResults.map { it.id } }
        }
        runCurrent()

        owner.dispatch(SearchAction.QueryChanged("song"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(listOf("t1"), owner.uiState.value.searchResults.map { it.id })

        firstCollector.cancel()
        runCurrent()

        owner.clearResults()
        assertEquals(emptyList(), owner.uiState.value.searchResults)
        assertEquals(TestProviderResults(), owner.uiState.value.providerSearchResults)
        assertFalse(owner.uiState.value.isLoading)
        assertNull(owner.uiState.value.message)

        val freshObserved = mutableListOf<List<String>>()
        val freshCollector = launch {
            owner.uiState.collect { state -> freshObserved += state.searchResults.map { it.id } }
        }
        runCurrent()
        freshCollector.cancel()

        assertEquals(listOf(emptyList<String>()), freshObserved)
        assertTrue(firstObserved.contains(listOf("t1")))
    }

    @Test
    fun localScopeSearchClearsProviderResultsOnlyOnSuccess() = runTest {
        val owner = createOwner(
            scope = this,
            localSearch = { keyword ->
                if (keyword == "fail") throw IllegalStateException("local failed")
                listOf(TestTrack("local:1"))
            },
            providerSearch = { _, _ ->
                TestProviderResults(tracks = listOf(TestTrack("p1")), playlistCount = 2)
            },
        )

        owner.dispatch(SearchAction.QueryChanged("song"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(2, owner.uiState.value.providerSearchResults.playlistCount)

        owner.dispatch(SearchAction.QueryChanged("fail"))
        owner.dispatch(SearchAction.ScopeChanged(SearchScope.Local))
        advanceUntilIdle()
        assertEquals(listOf("local:1", "p1"), owner.uiState.value.searchResults.map { it.id })
        assertEquals(2, owner.uiState.value.providerSearchResults.playlistCount)
        assertEquals("local failed", owner.uiState.value.providerSearchResults.errorMessage)

        owner.dispatch(SearchAction.QueryChanged("ok"))
        owner.dispatch(SearchAction.Submit)
        advanceUntilIdle()
        assertEquals(listOf("local:1"), owner.uiState.value.searchResults.map { it.id })
        assertEquals(TestProviderResults(), owner.uiState.value.providerSearchResults)
    }

    private fun createOwner(
        scope: CoroutineScope,
        localSearch: suspend (String) -> List<TestTrack> = { emptyList() },
        providerSearch: suspend (String, String?) -> TestProviderResults = { _, _ -> TestProviderResults() },
        openSearch: () -> Unit = {},
        onPreferencesChanged: (SearchScope, String?) -> Unit = { _, _ -> },
    ): SearchFeatureOwner<TestTrack, TestProviderResults> = createSearchFeatureOwner(
        providerRepository = SearchProviderRepository(providerSearch),
        localRepository = SearchLocalRepository(localSearch),
        resultOperations = TestResultOperations,
        scope = scope,
        providerIdsForSearch = { listOf("netease") },
        providerExists = { it == "netease" },
        openSearch = openSearch,
        onPreferencesChanged = onPreferencesChanged,
        failureMessage = { throwable, _ -> throwable.message ?: "search failed" },
        initialState = SearchFeatureState(providerSearchResults = TestProviderResults()),
    )
}

private data class TestTrack(val id: String)

private data class TestProviderResults(
    val tracks: List<TestTrack> = emptyList(),
    val playlistCount: Int = 0,
    val errorMessage: String? = null,
)

private object TestResultOperations : SearchResultOperations<TestTrack, TestProviderResults> {
    override fun empty(errorMessage: String?): TestProviderResults = TestProviderResults(errorMessage = errorMessage)

    override fun withErrorMessage(
        results: TestProviderResults,
        errorMessage: String?,
    ): TestProviderResults = results.copy(errorMessage = errorMessage)

    override fun tracks(results: TestProviderResults): List<TestTrack> = results.tracks

    override fun merge(results: List<TestProviderResults>): TestProviderResults = TestProviderResults(
        tracks = results.flatMap { it.tracks }.distinctBy { it.id },
        playlistCount = results.sumOf { it.playlistCount },
        errorMessage = results.firstNotNullOfOrNull { it.errorMessage },
    )

    override fun totalCount(results: TestProviderResults): Int = results.tracks.size + results.playlistCount

    override fun errorMessage(results: TestProviderResults): String? = results.errorMessage

    override fun trackId(track: TestTrack): String = track.id
}
