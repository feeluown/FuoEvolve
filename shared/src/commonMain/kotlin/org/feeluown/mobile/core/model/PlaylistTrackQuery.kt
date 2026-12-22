package org.feeluown.mobile

/** Client-side ordering options for the tracks shown inside a playlist. */
enum class PlaylistTrackSortOption {
    Original,
    OriginalDescending,
    TitleAscending,
    TitleDescending,
    ArtistAscending,
    ArtistDescending,
}

/**
 * Filters and sorts an already-loaded playlist snapshot.
 *
 * Provider playlist APIs expose different paging and ordering parameters, and none of the
 * currently integrated providers exposes a consistent in-playlist search or arbitrary sort.
 * Keeping the transformation client-side gives every source (local and provider) the same
 * behavior once the complete playlist has been loaded.
 */
fun filterAndSortPlaylistTracks(
    tracks: List<MusicTrack>,
    query: String,
    sortOption: PlaylistTrackSortOption,
): List<MusicTrack> {
    val tokens = query
        .trim()
        .lowercase()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
    val filtered = if (tokens.isEmpty()) {
        tracks
    } else {
        tracks.filter { track ->
            val searchable = buildString {
                append(track.title)
                append(' ')
                append(track.artists)
                append(' ')
                append(track.album)
            }.lowercase()
            tokens.all(searchable::contains)
        }
    }
    return when (sortOption) {
        PlaylistTrackSortOption.Original -> filtered
        PlaylistTrackSortOption.OriginalDescending -> filtered.asReversed()
        PlaylistTrackSortOption.TitleAscending -> filtered.sortedStably(descending = false) { it.title }
        PlaylistTrackSortOption.TitleDescending -> filtered.sortedStably(descending = true) { it.title }
        PlaylistTrackSortOption.ArtistAscending -> filtered.sortedStably(descending = false) { it.artists }
        PlaylistTrackSortOption.ArtistDescending -> filtered.sortedStably(descending = true) { it.artists }
    }
}

private fun List<MusicTrack>.sortedStably(
    descending: Boolean,
    selector: (MusicTrack) -> String,
): List<MusicTrack> = withIndex().sortedWith { left, right ->
    val compared = compareSearchText(selector(left.value), selector(right.value))
    when {
        compared != 0 -> if (descending) -compared else compared
        else -> left.index.compareTo(right.index)
    }
}.map { it.value }

private fun compareSearchText(left: String, right: String): Int {
    val trimmedLeft = left.trim()
    val trimmedRight = right.trim()
    val primary = trimmedLeft.compareTo(trimmedRight, ignoreCase = true)
    return if (primary != 0) primary else trimmedLeft.compareTo(trimmedRight)
}
