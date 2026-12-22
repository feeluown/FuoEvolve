package org.feeluown.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow

@Composable
internal fun PlaylistTrackSearchSortBar(
    query: String,
    onQueryChange: (String) -> Unit,
    sortOption: PlaylistTrackSortOption,
    onSortOptionChange: (PlaylistTrackSortOption) -> Unit,
    defaultOrderLabel: String,
    visibleCount: Int,
    totalCount: Int,
    isLoadingAll: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val sortOptions = remember {
        listOf(
            PlaylistTrackSortOption.Original,
            PlaylistTrackSortOption.OriginalDescending,
            PlaylistTrackSortOption.TitleAscending,
            PlaylistTrackSortOption.TitleDescending,
            PlaylistTrackSortOption.ArtistAscending,
            PlaylistTrackSortOption.ArtistDescending,
        )
    }
    val sortLabel = sortOption.playlistTrackSortLabel(defaultOrderLabel)
    val statusText = when {
        isLoadingAll -> "正在加载全部歌曲，已加载 $totalCount 首…"
        query.isNotBlank() && sortOption != PlaylistTrackSortOption.Original ->
            "找到 $visibleCount 首（共 $totalCount 首）· 已按${sortLabel}排序"
        query.isNotBlank() -> "找到 $visibleCount 首（共 $totalCount 首）"
        sortOption != PlaylistTrackSortOption.Original -> "共 $visibleCount 首 · 已按${sortLabel}排序"
        else -> null
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(FuoSpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FuoSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlaylistSearchField(
                query = query,
                onQueryChange = onQueryChange,
                modifier = Modifier.weight(1f),
            )
            Box {
                TextButton(onClick = { sortMenuExpanded = true }) {
                    Text(
                        text = "排序：$sortLabel",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false },
                ) {
                    sortOptions.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.playlistTrackSortLabel(defaultOrderLabel)) },
                            onClick = {
                                sortMenuExpanded = false
                                onSortOptionChange(option)
                            },
                        )
                    }
                }
            }
        }
        if (statusText != null) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ProviderPlaylistTrackQueryBar(
    query: String,
    onQueryChange: (String) -> Unit,
    showSearch: Boolean,
    sortOptions: List<ProviderPlaylistTrackSort>,
    selectedSort: ProviderPlaylistTrackSort,
    onSortChange: (ProviderPlaylistTrackSort) -> Unit,
    isLoading: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val sortLabel = selectedSort.providerPlaylistTrackSortLabel()
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(FuoSpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FuoSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showSearch) {
                PlaylistSearchField(
                    query = query,
                    onQueryChange = onQueryChange,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (sortOptions.isNotEmpty()) {
                Box {
                    TextButton(onClick = { sortMenuExpanded = true }) {
                        Text(
                            text = "排序：$sortLabel",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                    ) {
                        sortOptions.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.providerPlaylistTrackSortLabel()) },
                                onClick = {
                                    sortMenuExpanded = false
                                    onSortChange(option)
                                },
                            )
                        }
                    }
                }
            }
        }
        if (isLoading) {
            Text(
                text = "正在从音源加载…",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlaylistSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier,
        singleLine = true,
        placeholder = {
            Text(
                text = "搜索歌单内歌曲",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Filled.Close, contentDescription = "清除搜索")
                }
            }
        } else {
            null
        },
        textStyle = MaterialTheme.typography.bodyMedium,
    )
}

internal fun PlaylistTrackSortOption.playlistTrackSortLabel(defaultOrderLabel: String): String =
    when (this) {
        PlaylistTrackSortOption.Original -> defaultOrderLabel
        PlaylistTrackSortOption.OriginalDescending -> "倒序"
        PlaylistTrackSortOption.TitleAscending -> "标题 A-Z"
        PlaylistTrackSortOption.TitleDescending -> "标题 Z-A"
        PlaylistTrackSortOption.ArtistAscending -> "歌手 A-Z"
        PlaylistTrackSortOption.ArtistDescending -> "歌手 Z-A"
    }

internal fun ProviderPlaylistTrackSort.providerPlaylistTrackSortLabel(): String =
    when (this) {
        ProviderPlaylistTrackSort.Default -> "默认排序"
        ProviderPlaylistTrackSort.AddedTime -> "收藏时间"
        ProviderPlaylistTrackSort.PlayCount -> "播放量"
        ProviderPlaylistTrackSort.PublishedTime -> "投稿时间"
    }
