package org.feeluown.mobile

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaylistTrackQueryTest {
    private fun track(
        id: String,
        title: String,
        artists: String = "",
        album: String = "",
    ) = MusicTrack(
        id = id,
        title = title,
        artists = artists,
        album = album,
        source = "netease",
        sourceType = TrackSourceType.Provider,
    )

    private val tracks = listOf(
        track("1", "Wish You Were Here", "Pink Floyd", "Wish You Were Here"),
        track("2", "Hotel California", "Eagles", "Hotel California"),
        track("3", "Bohemian Rhapsody", "Queen", "A Night at the Opera"),
        track("4", "Another Brick in the Wall", "Pink Floyd", "The Wall"),
    )

    @Test
    fun filtersByTitleArtistAndAlbumAcrossWhitespaceSeparatedTokens() {
        assertEquals(
            listOf("1", "4"),
            filterAndSortPlaylistTracks(tracks, "pink", PlaylistTrackSortOption.Original).map { it.id },
        )
        assertEquals(
            listOf("1", "4"),
            filterAndSortPlaylistTracks(tracks, "  PINK   floyd ", PlaylistTrackSortOption.Original).map { it.id },
        )
        assertEquals(
            listOf("3"),
            filterAndSortPlaylistTracks(tracks, "opera", PlaylistTrackSortOption.Original).map { it.id },
        )
        assertEquals(
            emptyList(),
            filterAndSortPlaylistTracks(tracks, "missing", PlaylistTrackSortOption.Original),
        )
        assertEquals(
            tracks,
            filterAndSortPlaylistTracks(tracks, "   ", PlaylistTrackSortOption.Original),
        )
    }

    @Test
    fun sortsByTitleAndArtistWithGracefulTieBreaking() {
        assertEquals(
            listOf("4", "3", "2", "1"),
            filterAndSortPlaylistTracks(tracks, "", PlaylistTrackSortOption.TitleAscending).map { it.id },
        )
        assertEquals(
            listOf("1", "2", "3", "4"),
            filterAndSortPlaylistTracks(tracks, "", PlaylistTrackSortOption.TitleDescending).map { it.id },
        )
        assertEquals(
            listOf("2", "1", "4", "3"),
            filterAndSortPlaylistTracks(tracks, "", PlaylistTrackSortOption.ArtistAscending).map { it.id },
        )
        assertEquals(
            listOf("3", "1", "4", "2"),
            filterAndSortPlaylistTracks(tracks, "", PlaylistTrackSortOption.ArtistDescending).map { it.id },
        )
        // Equal keys keep their original relative order in both directions.
        val tied = listOf(
            track("a", "Same", "Artist"),
            track("b", "Same", "Artist"),
            track("c", "Same", "Artist"),
        )
        assertEquals(
            listOf("a", "b", "c"),
            filterAndSortPlaylistTracks(tied, "", PlaylistTrackSortOption.TitleAscending).map { it.id },
        )
        assertEquals(
            listOf("a", "b", "c"),
            filterAndSortPlaylistTracks(tied, "", PlaylistTrackSortOption.TitleDescending).map { it.id },
        )
        assertEquals(
            listOf("4", "3", "2", "1"),
            filterAndSortPlaylistTracks(tracks, "", PlaylistTrackSortOption.OriginalDescending).map { it.id },
        )
    }

    @Test
    fun sortingAppliesToFilteredResults() {
        assertEquals(
            listOf("4", "1"),
            filterAndSortPlaylistTracks(tracks, "pink", PlaylistTrackSortOption.TitleAscending).map { it.id },
        )
    }
}
