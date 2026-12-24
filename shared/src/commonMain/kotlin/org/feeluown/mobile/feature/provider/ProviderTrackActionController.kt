package org.feeluown.mobile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Provider-track actions shared by now playing and feature/detail surfaces. */
internal class ProviderTrackActionController(
    private val providerCatalogRepository: ProviderCatalogRepository,
    private val providerLibrary: ProviderLibraryRepository,
    private val scope: CoroutineScope,
    private val navigation: PlaybackNavigationPort,
    private val providerCapabilities: () -> Map<String, ProviderCapabilities>,
    private val isProviderLoggedIn: (String) -> Boolean,
    private val openMediaItem: (ProviderMediaItem) -> Unit,
    private val openTrackDetail: (MusicTrack) -> Unit,
    private val searchTrackText: (String, String?) -> Unit,
    private val removeDislikedTrack: (MusicTrack) -> Unit,
    private val refreshMineContent: () -> Unit,
    private val setLoading: (Boolean) -> Unit,
    private val setMessage: (String) -> Unit,
    private val onError: (Throwable) -> Unit,
    /** Emits whenever provider login/capability context may have changed. */
    private val providerContextUpdates: Flow<Unit> = emptyFlow(),
) : ProviderTrackActionPort {
    private val mutableArtistTargetPickerState = MutableStateFlow(ArtistTargetPickerUiState())
    override val artistTargetPickerState: StateFlow<ArtistTargetPickerUiState> = mutableArtistTargetPickerState.asStateFlow()
    private val mutableFeedback = MutableStateFlow<String?>(null)
    override val feedback: StateFlow<String?> = mutableFeedback.asStateFlow()
    private val mutableSongFavoriteState = MutableStateFlow(SongFavoriteUiState())
    override val songFavoriteState: StateFlow<SongFavoriteUiState> = mutableSongFavoriteState.asStateFlow()
    private val pendingFavoriteTrackIds = mutableSetOf<String>()
    private val activeFavoriteTrack = MutableStateFlow<MusicTrack?>(null)
    private var favoriteLoadGeneration = 0

    init {
        scope.launch {
            providerContextUpdates.collect {
                val track = activeFavoriteTrack.value ?: return@collect
                if (!canToggleSongFavorite(track)) {
                    resetSongFavorite(track)
                } else {
                    val current = mutableSongFavoriteState.value
                    if (current.trackId != track.id || !(current.isLoaded || current.isLoading || current.isPending)) {
                        loadSongFavorite(track)
                    }
                }
            }
        }
    }

    override fun openTrackArtist(track: MusicTrack) { openTrackArtist(track, loadDetailWhenMissing = true) }
    override fun closeArtistTargetPicker() { mutableArtistTargetPickerState.value = ArtistTargetPickerUiState() }
    override fun openArtistTarget(target: TrackArtistTarget) {
        val track = mutableArtistTargetPickerState.value.track ?: return
        closeArtistTargetPicker()
        navigation.closeFullPlayer()
        target.mediaItem?.let(openMediaItem) ?: searchTrackText(target.name, track.source.takeIf { it.isNotBlank() })
    }
    override fun openTrackAlbum(track: MusicTrack) { openTrackAlbum(track, loadDetailWhenMissing = true) }
    override fun openOriginalTrackDetail(track: MusicTrack) {
        navigation.closeFullPlayer()
        openTrackDetail(track.originalDetailTrackForNavigation())
    }

    override fun canSetSongDisliked(track: MusicTrack): Boolean = canSetSongDisliked(track, true)
    fun canSetSongDisliked(track: MusicTrack, disliked: Boolean): Boolean {
        val providerId = trackProviderId(track) ?: return false
        val capabilities = providerCapabilities()[providerId] ?: return false
        return track.sourceType == TrackSourceType.Provider &&
            isProviderLoggedIn(providerId) &&
            if (disliked) capabilities.canAddDislikedSong else capabilities.canRemoveDislikedSong
    }

    override fun setSongDisliked(track: MusicTrack) = setSongDisliked(track, true)
    fun setSongDisliked(track: MusicTrack, disliked: Boolean) {
        if (!canSetSongDisliked(track, disliked)) return
        scope.launch {
            setLoading(true)
            publishFeedback(if (disliked) "正在设为不喜欢" else "正在取消不喜欢")
            runCatching { providerLibrary.setSongDisliked(track, disliked) }
                .onSuccess { result ->
                    if (result.success) {
                        if (disliked) removeDislikedTrack(track) else refreshMineContent()
                        publishFeedback(result.message.ifBlank { if (disliked) "已设为不喜欢" else "已取消不喜欢" })
                    } else publishFeedback(result.message.ifBlank { "操作失败" })
                }
                .onFailure(::publishFailure)
            setLoading(false)
        }
    }

    override fun canToggleSongFavorite(track: MusicTrack): Boolean {
        if (track.sourceType != TrackSourceType.Provider) return false
        val providerId = trackProviderId(track) ?: return false
        val capabilities = providerCapabilities()[providerId] ?: return false
        return isProviderLoggedIn(providerId) && (capabilities.canFavoriteSong || capabilities.canUnfavoriteSong)
    }

    override fun loadSongFavorite(track: MusicTrack) {
        activeFavoriteTrack.value = track
        if (!canToggleSongFavorite(track)) {
            resetSongFavorite(track)
            return
        }
        val current = mutableSongFavoriteState.value
        if (current.trackId == track.id && (current.isLoaded || current.isLoading || current.isPending)) return
        val generation = ++favoriteLoadGeneration
        mutableSongFavoriteState.value = SongFavoriteUiState(
            trackId = track.id,
            isLoading = true,
            isPending = track.id in pendingFavoriteTrackIds,
        )
        scope.launch {
            runCatching { providerLibrary.songFavoriteState(track) }
                .onSuccess { resource ->
                    if (generation != favoriteLoadGeneration) return@onSuccess
                    updateSongFavoriteIfCurrent(track.id) {
                        // A toggle in flight owns the final value; it will overwrite this on completion.
                        if (it.isPending) it.copy(isLoading = false)
                        else it.copy(
                            isFavorite = resource.isFavorite,
                            canFavorite = resource.canFavorite,
                            canUnfavorite = resource.canUnfavorite,
                            isLoading = false,
                            isLoaded = true,
                        )
                    }
                }
                .onFailure { throwable ->
                    if (generation == favoriteLoadGeneration) {
                        updateSongFavoriteIfCurrent(track.id) { it.copy(isLoading = false, isLoaded = false) }
                    }
                    onError(throwable)
                }
        }
    }

    override fun toggleSongFavorite(track: MusicTrack) {
        if (!canToggleSongFavorite(track)) {
            publishFeedback(songFavoriteUnavailableMessage(track))
            return
        }
        val current = mutableSongFavoriteState.value.takeIf { it.trackId == track.id }
        if (current == null || !current.isLoaded) {
            // State unknown (never loaded or load failed): refetch instead of writing blindly.
            loadSongFavorite(track)
            return
        }
        if (current.isLoading || current.isPending || track.id in pendingFavoriteTrackIds) return
        val desired = !current.isFavorite
        val allowed = if (desired) current.canFavorite else current.canUnfavorite
        if (!allowed) {
            publishFeedback("当前音源不支持红心操作")
            return
        }
        pendingFavoriteTrackIds += track.id
        mutableSongFavoriteState.value = current.copy(isPending = true)
        publishFeedback(if (desired) "正在添加到我喜欢的音乐" else "正在取消喜欢")
        scope.launch {
            runCatching { providerLibrary.setSongFavorite(track, desired) }
                .onSuccess { result ->
                    if (result.success) {
                        updateSongFavoriteIfCurrent(track.id) {
                            // Signed out / capability removed meanwhile: keep the reset state.
                            if (canToggleSongFavorite(track)) {
                                it.copy(isFavorite = desired, canFavorite = !desired, canUnfavorite = desired, isLoaded = true)
                            } else it
                        }
                        refreshMineContent()
                        publishFeedback(result.message.ifBlank { if (desired) "已喜欢" else "已取消喜欢" })
                    } else publishFeedback(result.message.ifBlank { "操作失败" })
                }
                .onFailure(::publishFailure)
            pendingFavoriteTrackIds -= track.id
            updateSongFavoriteIfCurrent(track.id) { it.copy(isPending = false) }
        }
    }

    override fun dismissFeedback(feedback: String) {
        if (mutableFeedback.value == feedback) mutableFeedback.value = null
    }

    private fun openTrackArtist(track: MusicTrack, loadDetailWhenMissing: Boolean) {
        val targets = track.artistNavigationTargets()
        if (loadDetailWhenMissing && targets.any { it.mediaItem == null } && track.canLoadProviderDetail()) {
            scope.launch {
                setLoading(true)
                val detail = runCatching { providerCatalogRepository.trackDetail(track.providerTrackId()) }
                setLoading(false)
                detail.onSuccess { openTrackArtist(it, false) }.onFailure { openTrackArtist(track, false) }
            }
            return
        }
        if (targets.size > 1) {
            mutableArtistTargetPickerState.value = ArtistTargetPickerUiState(track = track, targets = targets)
            return
        }
        targets.singleOrNull()?.mediaItem?.let {
            navigation.closeFullPlayer()
            openMediaItem(it)
            return
        }
        val target = targets.singleOrNull()?.name.orEmpty().ifBlank { track.artists.trim() }
        navigation.closeFullPlayer()
        searchTrackText(target, track.source.takeIf { it.isNotBlank() })
    }

    private fun openTrackAlbum(track: MusicTrack, loadDetailWhenMissing: Boolean) {
        val albumName = track.album.trim()
        val providerId = track.source.takeIf { it.isNotBlank() }
        val providerName = track.providerName ?: providerId.orEmpty()
        val itemId = track.albumItemId
        if (!itemId.isNullOrBlank() && providerId != null && albumName.isNotBlank()) {
            navigation.closeFullPlayer()
            openMediaItem(ProviderMediaItem(itemId, albumName, providerId, providerName, ProviderMediaItemType.Album))
            return
        }
        if (loadDetailWhenMissing && track.canLoadProviderDetail()) {
            scope.launch {
                setLoading(true)
                val detail = runCatching { providerCatalogRepository.trackDetail(track.providerTrackId()) }
                setLoading(false)
                detail.onSuccess { openTrackAlbum(it, false) }.onFailure { openTrackAlbum(track, false) }
            }
            return
        }
        navigation.closeFullPlayer()
        searchTrackText(albumName, providerId)
    }

    private fun MusicTrack.artistNavigationTargets(): List<TrackArtistTarget> {
        if (artistItems.isNotEmpty()) return artistItems.distinctBy { it.id }.map { TrackArtistTarget(it.title, it) }
        val names = artists.split(" / ", "/", "·", ",", "，", "、").map(String::trim).filter(String::isNotBlank).distinct()
        val providerId = source.takeIf { it.isNotBlank() }
        val itemId = artistItemId
        val firstItem = if (!itemId.isNullOrBlank() && providerId != null && names.isNotEmpty()) {
            ProviderMediaItem(itemId, names.first(), providerId, providerName ?: providerId, ProviderMediaItemType.Artist)
        } else null
        return names.mapIndexed { index, name -> TrackArtistTarget(name, firstItem.takeIf { index == 0 }) }
    }

    private fun updateSongFavoriteIfCurrent(trackId: String, transform: (SongFavoriteUiState) -> SongFavoriteUiState) {
        mutableSongFavoriteState.update { if (it.trackId == trackId) transform(it) else it }
    }

    private fun resetSongFavorite(track: MusicTrack) {
        favoriteLoadGeneration++
        mutableSongFavoriteState.value = SongFavoriteUiState(
            trackId = track.id,
            isLoaded = false,
            isPending = track.id in pendingFavoriteTrackIds,
        )
    }

    private fun songFavoriteUnavailableMessage(track: MusicTrack): String {
        val providerId = trackProviderId(track)
        val supported = track.sourceType == TrackSourceType.Provider && providerId != null &&
            providerCapabilities()[providerId]?.let { it.canFavoriteSong || it.canUnfavoriteSong } == true
        return if (supported && providerId != null && !isProviderLoggedIn(providerId)) "请先登录" else "当前音源不支持红心操作"
    }

    private fun publishFeedback(message: String) { mutableFeedback.value = message; setMessage(message) }
    private fun publishFailure(throwable: Throwable) {
        publishFeedback(throwable.message ?: throwable::class.simpleName.orEmpty().ifBlank { "操作失败" })
        onError(throwable)
    }
    private fun MusicTrack.canLoadProviderDetail() = sourceType != TrackSourceType.LocalMediaStore && providerTrackId().isNotBlank()
    private fun MusicTrack.providerTrackId() = providerId?.takeIf { it.isNotBlank() } ?: id
    private fun trackProviderId(track: MusicTrack): String? =
        track.source.takeIf { it.isNotBlank() } ?: track.providerId?.substringBefore(":")?.takeIf { it.isNotBlank() }
}
