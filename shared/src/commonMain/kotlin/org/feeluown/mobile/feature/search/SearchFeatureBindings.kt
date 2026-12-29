package org.feeluown.mobile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow

typealias SearchFeatureController = SearchFeatureOwner<MusicTrack, ProviderSearchResults>
typealias SearchUiState = SearchFeatureState<MusicTrack, ProviderSearchResults>

/** Preserves the existing application-facing state constructor while ownership lives in :feature:search. */
@Suppress("FunctionName")
fun SearchUiState(
    query: String = "",
    searchScope: SearchScope = SearchScope.All,
    selectedSearchProviderId: String? = null,
    searchResults: List<MusicTrack> = emptyList(),
    providerSearchResults: ProviderSearchResults = ProviderSearchResults(),
    providerSearchTab: ProviderSearchTab = ProviderSearchTab.Comprehensive,
    isLoading: Boolean = false,
    message: String? = null,
): SearchUiState = SearchFeatureState(
    providerSearchResults = providerSearchResults,
    query = query,
    searchScope = searchScope,
    selectedSearchProviderId = selectedSearchProviderId,
    searchResults = searchResults,
    providerSearchTab = providerSearchTab,
    isLoading = isLoading,
    message = message,
)

/** Composition-root binding from application repositories to the physical Search feature module. */
fun createSearchFeatureController(
    providerRepository: ProviderSearchRepository,
    localRepository: LocalMusicRepository,
    scope: CoroutineScope,
    providerIdsForSearch: () -> List<String>,
    providerExists: (String) -> Boolean,
    openSearch: () -> Unit,
    onPreferencesChanged: (SearchScope, String?) -> Unit,
    initialState: SearchUiState = SearchUiState(),
): SearchFeatureController = wrapSearchFeatureControllerWithResultRetention(
    delegate = createSearchFeatureOwner(
        providerRepository = SearchProviderRepository { keyword, providerId ->
            providerRepository.searchAll(keyword, providerId)
        },
        localRepository = SearchLocalRepository(localRepository::search),
        resultOperations = AppSearchResultOperations,
        scope = scope,
        providerIdsForSearch = providerIdsForSearch,
        providerExists = providerExists,
        openSearch = openSearch,
        onPreferencesChanged = onPreferencesChanged,
        failureMessage = { throwable, providerId ->
            throwable.providerFailureOrNull(providerId)?.userMessage
                ?: throwable.message
                ?: throwable::class.simpleName.orEmpty()
        },
        initialState = initialState,
    ),
)

/**
 * Keeps previous search results visible when editing/clearing cancels an in-flight query
 * or when a newer request fails, while still allowing genuine zero-result completions and
 * explicit [SearchFeatureOwner.clearResults] calls to clear results.
 */
internal fun wrapSearchFeatureControllerWithResultRetention(
    delegate: SearchFeatureController,
): SearchFeatureController = RetainingSearchFeatureController(delegate)

private data class RetainedSearchResults(
    val searchResults: List<MusicTrack>,
    val providerSearchResults: ProviderSearchResults,
)

private fun SearchUiState.hasSearchContent(): Boolean =
    searchResults.isNotEmpty() ||
        providerSearchResults.tracks.isNotEmpty() ||
        providerSearchResults.playlists.isNotEmpty() ||
        providerSearchResults.artists.isNotEmpty() ||
        providerSearchResults.albums.isNotEmpty() ||
        providerSearchResults.videos.isNotEmpty() ||
        providerSearchResults.bestMatches.isNotEmpty()

private class RetainingSearchFeatureController(
    private val delegate: SearchFeatureController,
) : SearchFeatureController {
    private var retained: RetainedSearchResults? = delegate.uiState.value
        .takeIf(SearchUiState::hasSearchContent)
        ?.let { RetainedSearchResults(it.searchResults, it.providerSearchResults) }

    override val uiState: StateFlow<SearchUiState> = object : StateFlow<SearchUiState> {
        override val replayCache: List<SearchUiState>
            get() = listOf(value)

        override val value: SearchUiState
            get() = reconcile(delegate.uiState.value)

        override suspend fun collect(collector: FlowCollector<SearchUiState>): Nothing {
            delegate.uiState.collect { raw ->
                collector.emit(reconcile(raw))
            }
        }
    }

    override fun dispatch(action: SearchAction) {
        val current = delegate.uiState.value
        when (action) {
            is SearchAction.QueryChanged -> {
                if (current.isLoading && action.value != current.query) {
                    captureRetainedIfPresent(current)
                    // Cancel the stale in-flight request before applying the edited text.
                    delegate.clearResults()
                }
            }
            SearchAction.Submit -> {
                captureRetainedIfPresent(current)
                if (current.isLoading && current.query.trim().isEmpty()) {
                    delegate.clearResults()
                }
            }
            is SearchAction.ScopeChanged,
            is SearchAction.ProviderChanged,
            is SearchAction.ProviderTabChanged -> {
                captureRetainedIfPresent(current)
            }
        }
        delegate.dispatch(action)
    }

    override fun clearResults() {
        retained = null
        delegate.clearResults()
    }

    override fun applyPreferences(
        searchScope: SearchScope,
        selectedSearchProviderId: String?,
    ) {
        delegate.applyPreferences(searchScope, selectedSearchProviderId)
    }

    override fun normalizeProviderSelection(providerIds: Set<String>) {
        delegate.normalizeProviderSelection(providerIds)
    }

    override fun searchRecognitionResult(title: String, artists: List<String>) {
        captureRetainedIfPresent(delegate.uiState.value)
        delegate.searchRecognitionResult(title, artists)
    }

    override fun searchText(text: String, providerId: String?) {
        captureRetainedIfPresent(delegate.uiState.value)
        delegate.searchText(text, providerId)
    }

    private fun captureRetainedIfPresent(state: SearchUiState) {
        if (state.hasSearchContent()) {
            retained = RetainedSearchResults(state.searchResults, state.providerSearchResults)
        }
    }

    private fun reconcile(raw: SearchUiState): SearchUiState {
        if (raw.hasSearchContent()) {
            retained = RetainedSearchResults(raw.searchResults, raw.providerSearchResults)
            return raw
        }
        val saved = retained ?: return raw
        if (raw.isLoading) {
            return raw.copy(
                searchResults = saved.searchResults,
                providerSearchResults = saved.providerSearchResults,
            )
        }
        val failure = raw.providerSearchResults.failure
        if (failure != null) {
            return raw.copy(
                searchResults = saved.searchResults,
                providerSearchResults = saved.providerSearchResults.copy(failure = failure),
            )
        }
        if (raw.message == "没有搜索结果") {
            retained = null
            return raw
        }
        return raw.copy(
            searchResults = saved.searchResults,
            providerSearchResults = saved.providerSearchResults,
        )
    }
}

/** Keeps Recognition -> Search integration primitive at the physical feature boundary. */
fun SearchFeatureController.searchRecognizedSong(song: RecognizedSong) {
    searchRecognitionResult(song.title, song.artists)
}

private object AppSearchResultOperations : SearchResultOperations<MusicTrack, ProviderSearchResults> {
    override fun empty(errorMessage: String?): ProviderSearchResults = ProviderSearchResults(errorMessage = errorMessage)

    override fun tracks(results: ProviderSearchResults): List<MusicTrack> =
        buildList {
            results.bestMatches.forEach { hit ->
                if (hit is ProviderSearchHit.Track) add(hit.value)
            }
            addAll(results.tracks)
        }.distinctBy { it.id }

    override fun merge(results: List<ProviderSearchResults>): ProviderSearchResults = ProviderSearchResults(
        tracks = roundRobin(results.map { it.tracks }).distinctBy { it.id },
        playlists = roundRobin(results.map { it.playlists }).distinctBy { it.id },
        artists = roundRobin(results.map { it.artists }).distinctBy { it.id },
        albums = roundRobin(results.map { it.albums }).distinctBy { it.id },
        videos = roundRobin(results.map { it.videos }).distinctBy { it.id },
        bestMatches = results.flatMap { it.bestMatches }.distinctBy(::searchHitKey),
        errorMessage = results.firstNotNullOfOrNull { it.errorMessage },
    )

    override fun totalCount(results: ProviderSearchResults): Int =
        tracks(results).size +
            results.playlists.size +
            results.artists.size +
            results.albums.size +
            results.videos.size

    override fun errorMessage(results: ProviderSearchResults): String? = results.errorMessage

    override fun trackId(track: MusicTrack): String = track.id
}

private fun <T> roundRobin(groups: List<List<T>>): List<T> {
    if (groups.isEmpty()) return emptyList()
    val maxSize = groups.maxOfOrNull { it.size } ?: 0
    return buildList {
        repeat(maxSize) { index ->
            groups.forEach { group -> group.getOrNull(index)?.let(::add) }
        }
    }
}

private fun searchHitKey(hit: ProviderSearchHit): String = when (hit) {
    is ProviderSearchHit.Track -> "track:${hit.value.id}"
    is ProviderSearchHit.Artist -> "artist:${hit.value.id}"
    is ProviderSearchHit.Album -> "album:${hit.value.id}"
    is ProviderSearchHit.Playlist -> "playlist:${hit.value.id}"
    is ProviderSearchHit.Video -> "video:${hit.value.id}"
}
