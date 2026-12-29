package org.feeluown.mobile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable

@Serializable
enum class SearchScope {
    Local,
    Provider,
    All,
}

@Serializable
enum class ProviderSearchTab {
    Comprehensive,
    Songs,
    Artists,
    Albums,
    Playlists,
    Videos,
}

sealed interface SearchAction {
    data class QueryChanged(val value: String) : SearchAction
    data class ScopeChanged(val value: SearchScope) : SearchAction
    data class ProviderChanged(val providerId: String) : SearchAction
    data class ProviderTabChanged(val value: ProviderSearchTab) : SearchAction
    data object Submit : SearchAction
}

data class SearchFeatureState<Track, ProviderResults>(
    val providerSearchResults: ProviderResults,
    val query: String = "",
    val searchScope: SearchScope = SearchScope.All,
    val selectedSearchProviderId: String? = null,
    val searchResults: List<Track> = emptyList(),
    val providerSearchTab: ProviderSearchTab = ProviderSearchTab.Comprehensive,
    val isLoading: Boolean = false,
    val message: String? = null,
)

/**
 * Provider-facing search capability owned by the Search feature boundary.
 *
 * The concrete provider graph is adapted by the application composition layer. Keeping the
 * result type generic lets this module own search orchestration without depending on :shared.
 */
fun interface SearchProviderRepository<ProviderResults> {
    suspend fun searchAll(keyword: String, providerId: String?): ProviderResults
}

/** Local-library capability required by Search. */
fun interface SearchLocalRepository<Track> {
    suspend fun search(keyword: String): List<Track>
}

/** Operations Search needs to inspect provider results without knowing application domain models. */
interface SearchResultOperations<Track, ProviderResults> {
    fun empty(errorMessage: String? = null): ProviderResults
    fun withErrorMessage(results: ProviderResults, errorMessage: String?): ProviderResults =
        empty(errorMessage = errorMessage)
    fun tracks(results: ProviderResults): List<Track>
    fun merge(results: List<ProviderResults>): ProviderResults
    fun totalCount(results: ProviderResults): Int
    fun errorMessage(results: ProviderResults): String?
    fun trackId(track: Track): String
}

/** Search state/actions exposed to the app shell. */
interface SearchFeatureOwner<Track, ProviderResults> {
    val uiState: StateFlow<SearchFeatureState<Track, ProviderResults>>

    fun dispatch(action: SearchAction)

    fun clearResults()

    fun applyPreferences(
        searchScope: SearchScope,
        selectedSearchProviderId: String?,
    )

    fun normalizeProviderSelection(providerIds: Set<String>)

    fun searchRecognitionResult(title: String, artists: List<String>)

    fun searchText(text: String, providerId: String?)
}

fun <Track, ProviderResults> createSearchFeatureOwner(
    providerRepository: SearchProviderRepository<ProviderResults>,
    localRepository: SearchLocalRepository<Track>,
    resultOperations: SearchResultOperations<Track, ProviderResults>,
    scope: CoroutineScope,
    providerIdsForSearch: () -> List<String>,
    providerExists: (String) -> Boolean,
    openSearch: () -> Unit,
    onPreferencesChanged: (SearchScope, String?) -> Unit,
    failureMessage: (Throwable, String?) -> String,
    initialState: SearchFeatureState<Track, ProviderResults>,
): SearchFeatureOwner<Track, ProviderResults> = SearchController(
    providerRepository = providerRepository,
    localRepository = localRepository,
    resultOperations = resultOperations,
    scope = scope,
    state = SearchControllerState(initialState),
    providerIdsForSearch = providerIdsForSearch,
    providerExists = providerExists,
    openSearch = openSearch,
    onPreferencesChanged = onPreferencesChanged,
    failureMessage = failureMessage,
)

private class SearchControllerState<Track, ProviderResults>(
    initialState: SearchFeatureState<Track, ProviderResults>,
) {
    private val mutableUiState = MutableStateFlow(initialState)
    val uiState: StateFlow<SearchFeatureState<Track, ProviderResults>> = mutableUiState.asStateFlow()

    fun update(transform: (SearchFeatureState<Track, ProviderResults>) -> SearchFeatureState<Track, ProviderResults>) {
        mutableUiState.value = transform(mutableUiState.value)
    }
}

/** Owns search state and search-specific orchestration. */
private class SearchController<Track, ProviderResults>(
    private val providerRepository: SearchProviderRepository<ProviderResults>,
    private val localRepository: SearchLocalRepository<Track>,
    private val resultOperations: SearchResultOperations<Track, ProviderResults>,
    private val scope: CoroutineScope,
    private val state: SearchControllerState<Track, ProviderResults>,
    private val providerIdsForSearch: () -> List<String>,
    private val providerExists: (String) -> Boolean,
    private val openSearch: () -> Unit,
    private val onPreferencesChanged: (SearchScope, String?) -> Unit,
    private val failureMessage: (Throwable, String?) -> String,
) : SearchFeatureOwner<Track, ProviderResults> {
    override val uiState: StateFlow<SearchFeatureState<Track, ProviderResults>> = state.uiState

    private var searchJob: Job? = null
    private var searchGeneration = 0L

    override fun dispatch(action: SearchAction) {
        when (action) {
            is SearchAction.QueryChanged -> onQueryChange(action.value)
            is SearchAction.ScopeChanged -> onScopeChange(action.value)
            is SearchAction.ProviderChanged -> onProviderChange(action.providerId)
            is SearchAction.ProviderTabChanged -> onProviderTabChange(action.value)
            SearchAction.Submit -> search()
        }
    }

    override fun applyPreferences(
        searchScope: SearchScope,
        selectedSearchProviderId: String?,
    ) {
        state.update { current ->
            current.copy(
                searchScope = searchScope,
                selectedSearchProviderId = selectedSearchProviderId,
            )
        }
    }

    override fun clearResults() {
        searchGeneration += 1L
        searchJob?.cancel()
        searchJob = null
        state.update {
            it.copy(
                searchResults = emptyList(),
                providerSearchResults = resultOperations.empty(),
                isLoading = false,
                message = null,
            )
        }
    }

    override fun normalizeProviderSelection(providerIds: Set<String>) {
        val current = state.uiState.value
        if (current.selectedSearchProviderId !in providerIds) {
            val previousScope = current.searchScope
            val previousProviderId = current.selectedSearchProviderId
            state.update {
                it.copy(
                    selectedSearchProviderId = null,
                    searchScope = if (it.searchScope == SearchScope.Provider) SearchScope.All else it.searchScope,
                )
            }
            val updated = state.uiState.value
            if (
                previousScope != updated.searchScope ||
                previousProviderId != updated.selectedSearchProviderId
            ) {
                notifyPreferencesChanged()
            }
        }
    }

    private fun onQueryChange(value: String) {
        val current = state.uiState.value
        if (current.isLoading && value != current.query) {
            searchGeneration += 1L
            searchJob?.cancel()
            searchJob = null
            state.update {
                it.copy(
                    query = value,
                    isLoading = false,
                    message = null,
                )
            }
            return
        }
        state.update { it.copy(query = value) }
    }

    private fun onScopeChange(value: SearchScope) {
        state.update { current ->
            current.copy(
                searchScope = value,
                selectedSearchProviderId = current.selectedSearchProviderId.takeIf { value == SearchScope.Provider },
            )
        }
        notifyPreferencesChanged()
        if (state.uiState.value.query.isNotBlank()) search()
    }

    private fun onProviderChange(providerId: String) {
        state.update {
            it.copy(
                searchScope = SearchScope.Provider,
                selectedSearchProviderId = providerId,
            )
        }
        notifyPreferencesChanged()
        if (state.uiState.value.query.isNotBlank()) search()
    }

    private fun onProviderTabChange(value: ProviderSearchTab) {
        state.update { it.copy(providerSearchTab = value) }
    }

    override fun searchRecognitionResult(title: String, artists: List<String>) {
        state.update {
            it.copy(
                query = buildList {
                    title.trim().takeIf(String::isNotBlank)?.let(::add)
                    artists.joinToString(" / ").trim().takeIf(String::isNotBlank)?.let(::add)
                }.joinToString(" "),
                searchScope = SearchScope.All,
                selectedSearchProviderId = null,
                providerSearchTab = ProviderSearchTab.Comprehensive,
            )
        }
        notifyPreferencesChanged()
        openSearch()
        search()
    }

    override fun searchText(text: String, providerId: String?) {
        val keyword = text.trim()
        if (keyword.isBlank()) {
            state.update { it.copy(message = "没有可搜索的信息") }
            return
        }
        state.update { current ->
            if (providerId != null && providerExists(providerId)) {
                current.copy(
                    query = keyword,
                    searchScope = SearchScope.Provider,
                    selectedSearchProviderId = providerId,
                )
            } else {
                current.copy(query = keyword)
            }
        }
        notifyPreferencesChanged()
        openSearch()
        search()
    }

    private fun search() {
        val generation = ++searchGeneration
        searchJob?.cancel()
        searchJob = null
        val keyword = state.uiState.value.query.trim()
        if (keyword.isEmpty()) {
            state.update {
                it.copy(
                    isLoading = false,
                    message = "请输入关键词",
                )
            }
            return
        }

        val requestScope = state.uiState.value.searchScope
        val requestProviderId = state.uiState.value.selectedSearchProviderId
        searchJob = scope.launch {
            if (generation != searchGeneration) return@launch
            state.update { it.copy(isLoading = true, message = "正在搜索：$keyword") }
            try {
                val (results, providerResults) = withTimeout(25_000) {
                    when (requestScope) {
                        SearchScope.Local -> {
                            localRepository.search(keyword) to resultOperations.empty()
                        }

                        SearchScope.Provider -> {
                            val provider = providerRepository.searchAll(keyword, requestProviderId)
                            resultOperations.tracks(provider) to provider
                        }

                        SearchScope.All -> coroutineScope {
                            val localDeferred = async { localRepository.search(keyword) }
                            val providerDeferreds = providerIdsForSearch().map { providerId ->
                                async { providerRepository.searchAll(keyword, providerId) }
                            }
                            val local = localDeferred.await()
                            val provider = resultOperations.merge(providerDeferreds.awaitAll())
                            mergeResults(local, resultOperations.tracks(provider)) to provider
                        }
                    }
                }
                if (generation == searchGeneration) {
                    state.update { current ->
                        val providerTracks = resultOperations.tracks(providerResults)
                        val total = when (requestScope) {
                            SearchScope.Local -> results.size
                            SearchScope.Provider -> resultOperations.totalCount(providerResults)
                            SearchScope.All -> resultOperations.totalCount(providerResults) +
                                localOnlyCount(results, providerTracks)
                        }
                        val providerError = resultOperations.errorMessage(providerResults)
                        if (total == 0 && providerError != null) {
                            current.copy(
                                providerSearchResults = resultOperations.withErrorMessage(
                                    current.providerSearchResults,
                                    providerError,
                                ),
                                message = providerError,
                            )
                        } else {
                            current.copy(
                                searchResults = results,
                                providerSearchResults = providerResults,
                                message = if (total == 0) "没有搜索结果" else "搜索到 $total 项",
                            )
                        }
                    }
                }
            } catch (timeout: TimeoutCancellationException) {
                if (generation == searchGeneration) {
                    val failure = failureMessage(timeout, requestProviderId)
                    state.update { current ->
                        current.copy(
                            providerSearchResults = resultOperations.withErrorMessage(
                                current.providerSearchResults,
                                failure,
                            ),
                            message = failure,
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: Exception) {
                if (generation == searchGeneration) {
                    val failure = failureMessage(exception, requestProviderId)
                    state.update { current ->
                        current.copy(
                            providerSearchResults = resultOperations.withErrorMessage(
                                current.providerSearchResults,
                                failure,
                            ),
                            message = failure,
                        )
                    }
                }
            } finally {
                if (generation == searchGeneration) {
                    searchJob = null
                    state.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    private fun notifyPreferencesChanged() {
        val current = state.uiState.value
        onPreferencesChanged(current.searchScope, current.selectedSearchProviderId)
    }

    private fun mergeResults(local: List<Track>, provider: List<Track>): List<Track> {
        val seen = linkedSetOf<String>()
        return (local + provider).filter { seen.add(resultOperations.trackId(it)) }
    }

    private fun localOnlyCount(allTracks: List<Track>, providerTracks: List<Track>): Int {
        if (providerTracks.isEmpty()) return allTracks.size
        val providerIds = providerTracks.map(resultOperations::trackId).toSet()
        return allTracks.count { resultOperations.trackId(it) !in providerIds }
    }
}
