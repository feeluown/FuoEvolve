package org.feeluown.mobile

import kotlin.math.abs

const val DEFAULT_LOCAL_MUSIC_LYRICS_MATCH_MIN_SCORE = 0.70

/** Progress and result of one local-library lyrics matching run. */
data class LocalMusicLyricsMatchState(
    val isRunning: Boolean = false,
    val total: Int = 0,
    val processed: Int = 0,
    val matched: Int = 0,
    val failed: Int = 0,
    val currentTitle: String? = null,
    val message: String? = null,
) {
    val isFinished: Boolean
        get() = !isRunning && total > 0 && processed >= total
}

internal fun buildLocalMusicLyricsSearchKeyword(
    title: String,
    artists: String,
    album: String,
): String = listOf(title, artists, album)
    .map(String::trim)
    .filter(String::isNotBlank)
    .distinctBy { it.lowercase() }
    .joinToString(" ")

internal fun <Track> rankLocalMusicLyricsCandidates(
    title: String,
    artists: String,
    album: String,
    durationMs: Long?,
    candidates: List<Track>,
    candidateTitle: (Track) -> String,
    candidateArtists: (Track) -> String,
    candidateAlbum: (Track) -> String,
    candidateDurationMs: (Track) -> Long?,
    candidateId: (Track) -> String,
    minScore: Double = DEFAULT_LOCAL_MUSIC_LYRICS_MATCH_MIN_SCORE,
): List<Pair<Track, Double>> = candidates
    .asSequence()
    .map { candidate ->
        candidate to localMusicLyricsMatchScore(
            title = title,
            artists = artists,
            album = album,
            durationMs = durationMs,
            candidateTitle = candidateTitle(candidate),
            candidateArtists = candidateArtists(candidate),
            candidateAlbum = candidateAlbum(candidate),
            candidateDurationMs = candidateDurationMs(candidate),
        )
    }
    .filter { (_, score) -> score >= minScore }
    .sortedWith(
        compareByDescending<Pair<Track, Double>> { it.second }
            .thenBy { (candidate, _) -> candidateId(candidate) },
    )
    .distinctBy { (candidate, _) -> candidateId(candidate) }
    .toList()

internal fun localMusicLyricsMatchScore(
    title: String,
    artists: String,
    album: String,
    durationMs: Long?,
    candidateTitle: String,
    candidateArtists: String,
    candidateAlbum: String,
    candidateDurationMs: Long?,
): Double {
    val normalizedTitle = normalizeLocalMusicLyricsText(title)
    val normalizedCandidateTitle = normalizeLocalMusicLyricsText(candidateTitle)
    if (normalizedTitle.isBlank() || normalizedCandidateTitle.isBlank()) return 0.0
    val titleScore = when {
        normalizedTitle == normalizedCandidateTitle -> 1.0
        normalizedTitle.length >= 2 &&
            normalizedCandidateTitle.length >= 2 &&
            (normalizedTitle.contains(normalizedCandidateTitle) ||
                normalizedCandidateTitle.contains(normalizedTitle)) -> 0.85
        else -> localMusicLyricsTextSimilarity(normalizedTitle, normalizedCandidateTitle)
    }
    val artistsScore = localMusicArtistsMatchScore(artists, candidateArtists)
    val albumScore = localMusicAlbumMatchScore(album, candidateAlbum)
    val durationScore = localMusicDurationMatchScore(durationMs, candidateDurationMs)
    return (titleScore * 0.60 + artistsScore * 0.25 + albumScore * 0.10 + durationScore * 0.05)
        .coerceIn(0.0, 1.0)
}

private fun localMusicArtistsMatchScore(artists: String, candidateArtists: String): Double {
    if (isUnknownLocalMusicArtist(artists) || isUnknownLocalMusicArtist(candidateArtists)) return 0.5
    val left = normalizeLocalMusicLyricsText(artists)
    val right = normalizeLocalMusicLyricsText(candidateArtists)
    if (left.isBlank() || right.isBlank()) return 0.5
    if (left == right) return 1.0
    if (left.length >= 2 && right.length >= 2 && (left.contains(right) || right.contains(left))) {
        return 0.85
    }
    val leftArtists = splitLocalMusicArtists(artists)
    val rightArtists = splitLocalMusicArtists(candidateArtists)
    if (leftArtists.isNotEmpty() && rightArtists.isNotEmpty()) {
        val intersection = leftArtists.intersect(rightArtists)
        if (intersection.isNotEmpty()) {
            return intersection.size.toDouble() / leftArtists.union(rightArtists).size.toDouble()
        }
    }
    return localMusicLyricsTextSimilarity(left, right)
}

private fun isUnknownLocalMusicArtist(value: String): Boolean =
    value.trim().lowercase() in UNKNOWN_LOCAL_MUSIC_ARTISTS

private fun splitLocalMusicArtists(value: String): Set<String> {
    val expanded = LOCAL_MUSIC_FEAT_PATTERN.replace(value, "/")
    return LOCAL_MUSIC_ARTIST_SEPARATOR_PATTERN
        .split(expanded)
        .map(::normalizeLocalMusicLyricsText)
        .filter(String::isNotBlank)
        .toSet()
}

private fun localMusicAlbumMatchScore(album: String, candidateAlbum: String): Double {
    val left = normalizeLocalMusicLyricsText(album)
    val right = normalizeLocalMusicLyricsText(candidateAlbum)
    if (left.isBlank() || right.isBlank()) return 0.5
    if (left == right) return 1.0
    if (left.length >= 2 && right.length >= 2 && (left.contains(right) || right.contains(left))) {
        return 0.85
    }
    return localMusicLyricsTextSimilarity(left, right) * 0.8
}

private fun localMusicDurationMatchScore(durationMs: Long?, candidateDurationMs: Long?): Double {
    val left = durationMs?.takeIf { it > 0 } ?: return 0.5
    val right = candidateDurationMs?.takeIf { it > 0 } ?: return 0.5
    return when (abs(left - right)) {
        in 0L..3_000L -> 1.0
        in 3_001L..10_000L -> 0.7
        in 10_001L..30_000L -> 0.3
        else -> 0.0
    }
}

private fun localMusicLyricsTextSimilarity(left: String, right: String): Double {
    if (left.isBlank() || right.isBlank()) return 0.0
    if (left == right) return 1.0
    val leftChars = left.toSet()
    val rightChars = right.toSet()
    val common = leftChars.intersect(rightChars).size.toDouble()
    return common / maxOf(leftChars.size, rightChars.size).toDouble()
}

private fun normalizeLocalMusicLyricsText(value: String): String =
    value.lowercase().replace(LOCAL_MUSIC_NON_TEXT_PATTERN, "")

private val UNKNOWN_LOCAL_MUSIC_ARTISTS = setOf(
    "",
    "未知歌手",
    "未知艺术家",
    "unknown",
    "unknown artist",
    "unknownartists",
    "variousartists",
)
private val LOCAL_MUSIC_NON_TEXT_PATTERN = Regex("[^\\p{L}\\p{N}]")
private val LOCAL_MUSIC_FEAT_PATTERN = Regex("(?i)\\b(feat|featuring|ft|with)\\b\\.?")
private val LOCAL_MUSIC_ARTIST_SEPARATOR_PATTERN =
    Regex("\\s*(?:/|、|,|，|;|；|&|\\+|＋|×)\\s*")
