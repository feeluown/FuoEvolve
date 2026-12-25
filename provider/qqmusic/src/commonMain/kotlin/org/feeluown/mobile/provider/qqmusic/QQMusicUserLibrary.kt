package org.feeluown.mobile.provider.qqmusic

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import org.feeluown.mobile.MusicTrack
import org.feeluown.mobile.ProviderContentSection
import org.feeluown.mobile.ProviderFailureKind
import org.feeluown.mobile.ProviderFeature
import org.feeluown.mobile.ProviderMediaItem
import org.feeluown.mobile.ProviderMediaItemType
import org.feeluown.mobile.ProviderMutationResult
import org.feeluown.mobile.ProviderPlaylist
import org.feeluown.mobile.ProviderResourceState
import org.feeluown.mobile.providerBusinessException
import org.feeluown.mobile.providerContractException
import org.feeluown.mobile.providerFailureOrNull
import org.feeluown.mobile.provider.core.ProviderCredentialStore
import org.feeluown.mobile.provider.core.array
import org.feeluown.mobile.provider.core.asObject
import org.feeluown.mobile.provider.core.boolean
import org.feeluown.mobile.provider.core.cookieHeader
import org.feeluown.mobile.provider.core.int
import org.feeluown.mobile.provider.core.long
import org.feeluown.mobile.provider.core.md5Hex
import org.feeluown.mobile.provider.core.mediaItemKey
import org.feeluown.mobile.provider.core.obj
import org.feeluown.mobile.provider.core.parseCookies
import org.feeluown.mobile.provider.core.playlistKey
import org.feeluown.mobile.provider.core.providerJson
import org.feeluown.mobile.provider.core.splitResourceId
import org.feeluown.mobile.provider.core.string
import org.feeluown.mobile.provider.core.stringOrNull
import org.feeluown.mobile.provider.core.network.ProviderHttpClient
import org.feeluown.mobile.provider.core.network.ProviderRequestKind
import org.feeluown.mobile.provider.core.network.currentTimeMillis
import kotlin.random.Random

/**
 * Reads the QQ Music account profile and Mine library content.
 *
 * The profile-homepage endpoint remains the primary source for the nickname,
 * "我喜欢" and created playlists. Favorite playlists/albums and followed singers
 * are loaded from QQ Music's current musicu services using the encrypted UIN from
 * the account profile (or the credential when it is already available).
 */
internal class QQMusicUserLibrary(
    private val http: ProviderHttpClient,
    private val credentials: ProviderCredentialStore,
    private val sessionManager: QQMusicSessionManager? = null,
) {
    suspend fun userName(): String? = runCatching { snapshot().userName }.getOrNull()

    private fun songMid(resourceId: String): String =
        splitResourceId(resourceId).second.ifBlank { resourceId.substringAfterLast(':') }

    suspend fun songFavoriteState(track: MusicTrack): ProviderResourceState {
        val resourceId = track.providerId ?: track.id
        val state = ProviderResourceState(ID, resourceId)
        val songMid = songMid(resourceId)
        if (songMid.isBlank() || credentials.read(ID) == null) return state
        val root = rpc(
            """{"req_0":{"module":"music.musicasset.SongFavRead","method":"IsSongFanByMid","param":{"v_songMid":[${jsonString(songMid)}]}}}""",
        )
        val fan = rpcData(root, "req_0").obj("m_fan")?.get(songMid)
        val favorite = (fan as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.content.toIntOrNull() == 1) } ?: false
        return state.copy(isFavorite = favorite, canFavorite = !favorite, canUnfavorite = favorite)
    }

    suspend fun setSongFavorite(track: MusicTrack, favorite: Boolean): ProviderMutationResult {
        if (credentials.read(ID) == null) return ProviderMutationResult(false, "请先登录 QQ 音乐")
        val songMid = songMid(track.providerId ?: track.id)
        if (songMid.isBlank()) return ProviderMutationResult(false, "无法读取 QQ 音乐歌曲编号")
        val detail = http.getText(
            providerId = ID,
            url = "$BASE/v8/fcg-bin/fcg_play_single_song.fcg?songmid=${encodeUrlComponent(songMid)}&format=json",
            headers = authenticatedHeaders("https://y.qq.com/"),
        ).value.let { providerJson.parseToJsonElement(it).asObject() }
        val songId = detail.array("data").firstOrNull()?.asObject()?.long("id")
            ?: detail.array("songlist").firstOrNull()?.asObject()?.long("id")
            ?: return ProviderMutationResult(false, "无法读取 QQ 音乐歌曲编号")
        val method = if (favorite) "AddSonglist" else "DelSonglist"
        val root = rpc(
            """{"req_0":{"method":"$method","module":"music.musicasset.PlaylistDetailWrite","param":{"dirId":$FAVORITE_DIR_ID,"v_songInfo":[{"songId":$songId,"songType":0}]}}}""",
            ProviderRequestKind.Mutation,
        )
        val success = root.obj("req_0")?.int("code") == 0
        return ProviderMutationResult(
            success,
            when {
                !success -> "QQ 音乐红心操作失败"
                favorite -> "已添加到我喜欢的音乐"
                else -> "已取消喜欢"
            },
        )
    }

    suspend fun resourceState(resourceType: String, resourceId: String): ProviderResourceState {
        val type = normalizeFavoriteResourceType(resourceType)
            ?: return ProviderResourceState(providerId = ID, resourceId = resourceId)
        if (credentials.read(ID) == null) {
            return ProviderResourceState(providerId = ID, resourceId = resourceId)
        }
        val identifier = favoriteResourceIdentifier(type, resourceId)
        if (identifier.isBlank() || !favoriteWriteSupported(type, identifier)) {
            return ProviderResourceState(providerId = ID, resourceId = resourceId)
        }
        if (type == FAVORITE_RESOURCE_PLAYLIST) {
            val isOwned = runCatching {
                snapshot().playlists.any { favoriteResourceIdentifier(type, it.id) == identifier }
            }.getOrDefault(false)
            if (isOwned) return ProviderResourceState(providerId = ID, resourceId = resourceId)
        }
        val favorite = when (type) {
            FAVORITE_RESOURCE_PLAYLIST -> isFavoritePlaylist(identifier)
            FAVORITE_RESOURCE_ARTIST -> isFollowedArtist(identifier)
            FAVORITE_RESOURCE_ALBUM -> isFavoriteAlbum(identifier)
            else -> false
        }
        return ProviderResourceState(
            providerId = ID,
            resourceId = resourceId,
            isFavorite = favorite,
            canFavorite = !favorite,
            canUnfavorite = favorite,
        )
    }

    suspend fun setResourceFavorite(
        resourceType: String,
        resourceId: String,
        favorite: Boolean,
    ): ProviderMutationResult {
        val type = normalizeFavoriteResourceType(resourceType)
            ?: return ProviderMutationResult(false, "QQ 音乐暂不支持该收藏操作")
        if (credentials.read(ID) == null) return ProviderMutationResult(false, "请先登录 QQ 音乐")
        val identifier = favoriteResourceIdentifier(type, resourceId)
        if (identifier.isBlank()) return ProviderMutationResult(false, "无法读取 QQ 音乐资源编号")
        if (!favoriteWriteSupported(type, identifier)) {
            return ProviderMutationResult(false, "QQ 音乐暂不支持收藏该资源")
        }
        if (type == FAVORITE_RESOURCE_PLAYLIST) {
            val isOwned = runCatching {
                snapshot().playlists.any { favoriteResourceIdentifier(type, it.id) == identifier }
            }.getOrDefault(false)
            if (isOwned) return ProviderMutationResult(false, "自己的歌单无需收藏")
        }
        val success = when (type) {
            FAVORITE_RESOURCE_PLAYLIST -> mutateFavoritePlaylist(identifier, favorite)
            FAVORITE_RESOURCE_ARTIST -> mutateFollowedArtist(identifier, favorite)
            FAVORITE_RESOURCE_ALBUM -> mutateFavoriteAlbum(identifier, favorite)
            else -> false
        }
        return ProviderMutationResult(
            success = success,
            message = if (success) {
                if (favorite) "收藏成功" else "已取消收藏"
            } else {
                if (favorite) "QQ 音乐收藏失败" else "QQ 音乐取消收藏失败"
            },
        )
    }

    private suspend fun isFavoritePlaylist(identifier: String): Boolean {
        val euin = encryptedUin()
        var offset = 0
        repeat(FAVORITE_STATE_MAX_PAGES) {
            val root = rpc(
                """{"favoritePlaylists":{"module":"music.musicasset.PlaylistFavRead","method":"CgiGetPlaylistFavInfo","param":{"uin":${jsonString(euin)},"offset":$offset,"size":$FAVORITE_STATE_PAGE_SIZE}}}""",
            )
            val data = rpcData(root, "favoritePlaylists")
            val values = firstNonEmpty(data.array("v_list"), data.array("v_playlist"), data.array("list"))
            if (values.any { value -> qqPlaylistIdentifier(value.asObject()) == identifier }) return true
            val nextOffset = offset + values.size
            val total = data.int("total")
            val hasMore = data.int("hasmore")?.let { it != 0 }
                ?: total?.let { nextOffset < it }
                ?: (values.size >= FAVORITE_STATE_PAGE_SIZE)
            if (!hasMore || values.isEmpty()) return false
            offset = nextOffset
        }
        return false
    }

    private suspend fun isFavoriteAlbum(identifier: String): Boolean {
        val euin = encryptedUin()
        var offset = 0
        repeat(FAVORITE_STATE_MAX_PAGES) {
            val root = rpc(
                """{"favoriteAlbums":{"module":"music.musicasset.AlbumFavRead","method":"CgiGetAlbumFavInfo","param":{"euin":${jsonString(euin)},"offset":$offset,"size":$FAVORITE_STATE_PAGE_SIZE}}}""",
            )
            val data = rpcData(root, "favoriteAlbums")
            val values = firstNonEmpty(data.array("v_list"), data.array("v_album"), data.array("list"))
            if (values.any { value -> qqAlbumIdentifiers(value.asObject()).contains(identifier) }) return true
            val nextOffset = offset + values.size
            val total = data.int("total")
            val hasMore = data.int("hasmore")?.let { it != 0 }
                ?: total?.let { nextOffset < it }
                ?: (values.size >= FAVORITE_STATE_PAGE_SIZE)
            if (!hasMore || values.isEmpty()) return false
            offset = nextOffset
        }
        return false
    }

    private suspend fun isFollowedArtist(identifier: String): Boolean {
        val euin = encryptedUin()
        var offset = 0
        repeat(FAVORITE_STATE_MAX_PAGES) {
            val root = rpc(
                """{"followedArtists":{"module":"music.concern.RelationList","method":"GetFollowSingerList","param":{"HostUin":${jsonString(euin)},"From":$offset,"Size":$FAVORITE_STATE_PAGE_SIZE}}}""",
            )
            val data = rpcData(root, "followedArtists")
            val values = firstNonEmpty(data.array("List"), data.array("list"), data.array("singerList"))
            if (values.any { value -> qqArtistIdentifiers(value.asObject()).contains(identifier) }) return true
            val nextOffset = offset + values.size
            val total = data.int("Total") ?: data.int("total")
            val hasMore = when {
                data.containsKey("HasMore") -> data.boolean("HasMore")
                data.containsKey("hasMore") -> data.boolean("hasMore")
                total != null -> nextOffset < total
                else -> values.size >= FAVORITE_STATE_PAGE_SIZE
            }
            if (!hasMore || values.isEmpty()) return false
            offset = nextOffset
        }
        return false
    }

    private suspend fun mutateFavoritePlaylist(identifier: String, favorite: Boolean): Boolean {
        val playlistId = identifier.toLongOrNull() ?: return false
        val euin = encryptedUin()
        val key = "favoritePlaylistWrite"
        val root = rpc(
            """{"$key":{"module":"music.musicasset.PlaylistFavWrite","method":"${if (favorite) "FavPlaylist" else "CancelFavPlaylist"}","param":{"uin":${jsonString(euin)},"v_playlistId":[$playlistId]}}}""",
            ProviderRequestKind.Mutation,
        )
        return rpcMutationSucceeded(root, key)
    }

    private suspend fun mutateFavoriteAlbum(identifier: String, favorite: Boolean): Boolean {
        val key = "favoriteAlbumWrite"
        val uin = currentAccountIds().firstOrNull().orEmpty()
        val target = identifier.toLongOrNull()?.let { albumId ->
            "\"v_albumId\":[$albumId]"
        } ?: "\"v_albumMid\":[${jsonString(identifier)}]"
        val uinParam = uin.takeIf(String::isNotBlank)
            ?.let { "\"uin\":${jsonString(it)}," }
            .orEmpty()
        val root = rpc(
            """{"$key":{"module":"music.musicasset.AlbumFavWrite","method":"${if (favorite) "FavAlbum" else "CancelFavAlbum"}","param":{$uinParam$target}}}""",
            ProviderRequestKind.Mutation,
        )
        return rpcMutationSucceeded(root, key)
    }

    private suspend fun mutateFollowedArtist(identifier: String, favorite: Boolean): Boolean {
        val root = http.getText(
            providerId = ID,
            url = queryUrl(
                "$BASE/rsc/fcgi-bin/fcg_order_singer_${if (favorite) "add" else "del"}.fcg",
                mapOf(
                    "g_tk" to qqToken().toString(),
                    "format" to "json",
                    "singermid" to identifier,
                ),
            ),
            headers = authenticatedHeaders("https://y.qq.com/"),
            kind = ProviderRequestKind.Mutation,
            cacheKey = null,
        ).value.let { providerJson.parseToJsonElement(it).asObject() }
        return root.int("code") == 0
    }

    private fun rpcMutationSucceeded(root: JsonObject, key: String): Boolean {
        val envelope = root.obj(key) ?: root
        val code = envelope.int("code")
        val data = envelope.obj("data") ?: envelope
        val result = data.int("result") ?: data.int("retCode") ?: data.int("retcode")
        return (code == null || code == 0) && (result == null || result == 0)
    }

    private fun qqPlaylistIdentifier(item: JsonObject): String =
        item.string("tid").ifBlank { item.string("dissid") }.ifBlank { item.string("id") }

    private fun qqAlbumIdentifiers(item: JsonObject): Set<String> = setOf(
        item.string("id"),
        item.string("albumID"),
        item.string("albumId"),
        item.string("mid"),
        item.string("albumMid"),
        item.string("albumMID"),
        item.string("pmid"),
    ).filter(String::isNotBlank).toSet()

    private fun qqArtistIdentifiers(item: JsonObject): Set<String> = setOf(
        item.string("MID"),
        item.string("mid"),
        item.string("SingerMid"),
        item.string("singerMid"),
        item.string("SingerID"),
        item.string("singerId"),
        item.string("id"),
    ).filter(String::isNotBlank).toSet()

    private fun favoriteWriteSupported(type: String, identifier: String): Boolean = when (type) {
        FAVORITE_RESOURCE_PLAYLIST -> identifier.toLongOrNull() != null
        FAVORITE_RESOURCE_ARTIST,
        FAVORITE_RESOURCE_ALBUM,
        -> identifier.isNotBlank()
        else -> false
    }

    private fun normalizeFavoriteResourceType(resourceType: String): String? = when (resourceType.lowercase()) {
        "playlist", "playlists" -> FAVORITE_RESOURCE_PLAYLIST
        "artist", "artists" -> FAVORITE_RESOURCE_ARTIST
        "album", "albums" -> FAVORITE_RESOURCE_ALBUM
        else -> null
    }

    private fun favoriteResourceIdentifier(type: String, resourceId: String): String {
        val expectedPrefix = when (type) {
            FAVORITE_RESOURCE_PLAYLIST -> "playlist"
            FAVORITE_RESOURCE_ARTIST -> "artist"
            FAVORITE_RESOURCE_ALBUM -> "album"
            else -> null
        }
        return org.feeluown.mobile.provider.core.splitResourceId(resourceId, expectedPrefix).second
            .ifBlank { resourceId.substringAfterLast(':') }
    }


    suspend fun loadPlaylists(
        feature: ProviderFeature,
        offset: Int,
        limit: Int,
    ): ProviderContentSection {
        val snapshot = runCatching { snapshot() }.getOrElse { failure ->
            return ProviderContentSection(
                feature = feature,
                errorMessage = failure.providerMessage("QQ 音乐账号资料加载失败，当前登录状态已保留"),
            )
        }
        val page = snapshot.playlists.drop(offset).take(limit)
        return ProviderContentSection(
            feature = feature,
            playlists = page,
            nextOffset = offset + page.size,
            hasMore = snapshot.playlists.size > offset + page.size,
        )
    }

    suspend fun loadFavoritePlaylists(
        feature: ProviderFeature,
        offset: Int,
        limit: Int,
    ): ProviderContentSection = runCatching {
        val euin = encryptedUin()
        val root = rpc(
            """
            {"favoritePlaylists":{"module":"music.musicasset.PlaylistFavRead","method":"CgiGetPlaylistFavInfo","param":{"uin":${jsonString(euin)},"offset":$offset,"size":$limit}}}
            """.trimIndent(),
        )
        val data = rpcData(root, "favoritePlaylists")
        val rawValues = firstNonEmpty(
            data.array("v_list"),
            data.array("v_playlist"),
            data.array("list"),
        )
        val playlists = rawValues.mapNotNull { value ->
            runCatching { playlistFromFavorite(value.asObject()) }.getOrNull()
        }.distinctBy { it.id }
        val total = data.int("total")
        val nextOffset = offset + rawValues.size
        ProviderContentSection(
            feature = feature,
            playlists = playlists,
            nextOffset = nextOffset,
            hasMore = data.int("hasmore")?.let { it != 0 }
                ?: total?.let { nextOffset < it }
                ?: (rawValues.size >= limit),
        )
    }.getOrElse { failure ->
        ProviderContentSection(
            feature = feature,
            errorMessage = failure.providerMessage("QQ 音乐收藏歌单加载失败"),
        )
    }

    suspend fun loadFollowedArtists(
        feature: ProviderFeature,
        offset: Int,
        limit: Int,
    ): ProviderContentSection = runCatching {
        val euin = encryptedUin()
        val root = rpc(
            """
            {"followedArtists":{"module":"music.concern.RelationList","method":"GetFollowSingerList","param":{"HostUin":${jsonString(euin)},"From":$offset,"Size":$limit}}}
            """.trimIndent(),
        )
        val data = rpcData(root, "followedArtists")
        val rawValues = firstNonEmpty(
            data.array("List"),
            data.array("list"),
            data.array("singerList"),
        )
        val artists = rawValues.mapNotNull { value ->
            runCatching { artistFromFollow(value.asObject()) }.getOrNull()
        }.distinctBy { it.id }
        val total = data.int("Total") ?: data.int("total")
        val nextOffset = offset + rawValues.size
        ProviderContentSection(
            feature = feature,
            mediaItems = artists,
            nextOffset = nextOffset,
            hasMore = when {
                data.containsKey("HasMore") -> data.boolean("HasMore")
                data.containsKey("hasMore") -> data.boolean("hasMore")
                total != null -> nextOffset < total
                else -> rawValues.size >= limit
            },
        )
    }.getOrElse { failure ->
        ProviderContentSection(
            feature = feature,
            errorMessage = failure.providerMessage("QQ 音乐关注歌手加载失败"),
        )
    }

    suspend fun loadFavoriteAlbums(
        feature: ProviderFeature,
        offset: Int,
        limit: Int,
    ): ProviderContentSection = runCatching {
        val euin = encryptedUin()
        val root = rpc(
            """
            {"favoriteAlbums":{"module":"music.musicasset.AlbumFavRead","method":"CgiGetAlbumFavInfo","param":{"euin":${jsonString(euin)},"offset":$offset,"size":$limit}}}
            """.trimIndent(),
        )
        val data = rpcData(root, "favoriteAlbums")
        val rawValues = firstNonEmpty(
            data.array("v_list"),
            data.array("v_album"),
            data.array("list"),
        )
        val albums = rawValues.mapNotNull { value ->
            runCatching { albumFromFavorite(value.asObject()) }.getOrNull()
        }.distinctBy { it.id }
        val total = data.int("total")
        val nextOffset = offset + rawValues.size
        ProviderContentSection(
            feature = feature,
            mediaItems = albums,
            nextOffset = nextOffset,
            hasMore = data.int("hasmore")?.let { it != 0 }
                ?: total?.let { nextOffset < it }
                ?: (rawValues.size >= limit),
        )
    }.getOrElse { failure ->
        ProviderContentSection(
            feature = feature,
            errorMessage = failure.providerMessage("QQ 音乐收藏专辑加载失败"),
        )
    }

    private suspend fun snapshot(): QQMusicUserLibrarySnapshot {
        sessionManager?.ensureFreshCredentials()
        return try {
            snapshotOnce()
        } catch (failure: Throwable) {
            if (isAuthExpiredFailure(failure) && sessionManager?.ensureFreshCredentials(force = true) == true) {
                snapshotOnce()
            } else {
                throw failure
            }
        }
    }

    private suspend fun snapshotOnce(): QQMusicUserLibrarySnapshot {
        val accountIds = currentAccountIds()
        if (accountIds.isEmpty()) error("QQ Music account id is unavailable")

        var lastFailure: Throwable? = null
        for (accountId in accountIds) {
            val profile = runCatching { profileHome(accountId) }
                .onFailure { lastFailure = it }
                .getOrNull()

            if (profile != null && profile.isMeaningful()) {
                if (profile.hasPlaylistPayload) {
                    return QQMusicUserLibrarySnapshot(
                        userName = profile.userName,
                        playlists = profile.playlists.distinctBy { it.id },
                    )
                }

                val rpcCreated = runCatching { rpcCreatedPlaylists(accountId) }
                    .onFailure { lastFailure = it }
                    .getOrNull()
                if (rpcCreated != null && rpcCreated.playlists.isNotEmpty()) {
                    return QQMusicUserLibrarySnapshot(
                        userName = profile.userName ?: rpcCreated.userName,
                        playlists = (profile.playlists + rpcCreated.playlists).distinctBy { it.id },
                    )
                }

                if (!isLikelyQqNumber(accountId)) {
                    return QQMusicUserLibrarySnapshot(
                        userName = profile.userName,
                        playlists = profile.playlists.distinctBy { it.id },
                    )
                }

                val fallback = runCatching { createdPlaylists(accountId) }
                    .onFailure { lastFailure = it }
                    .getOrNull()
                return QQMusicUserLibrarySnapshot(
                    userName = profile.userName ?: fallback?.userName,
                    playlists = (profile.playlists + fallback.orEmptyPlaylists()).distinctBy { it.id },
                )
            }
        }

        for (accountId in accountIds) {
            val rpcCreated = runCatching { rpcCreatedPlaylists(accountId) }
                .onFailure { lastFailure = it }
                .getOrNull()
            if (rpcCreated != null && (rpcCreated.userName != null || rpcCreated.playlists.isNotEmpty())) {
                return QQMusicUserLibrarySnapshot(
                    userName = rpcCreated.userName,
                    playlists = rpcCreated.playlists.distinctBy { it.id },
                )
            }
        }

        for (accountId in accountIds.filter(::isLikelyQqNumber)) {
            val created = runCatching { createdPlaylists(accountId) }
                .onFailure { lastFailure = it }
                .getOrNull()
                ?: continue
            if (created.userName != null || created.playlists.isNotEmpty()) {
                return QQMusicUserLibrarySnapshot(
                    userName = created.userName,
                    playlists = created.playlists.distinctBy { it.id },
                )
            }
        }

        throw lastFailure ?: IllegalStateException("QQ Music profile is unavailable")
    }

    private suspend fun rpcCreatedPlaylists(accountId: String): CreatedPlaylistsResult {
        val root = rpc(
            """{"createdPlaylists":{"module":"music.musicasset.PlaylistBaseRead","method":"GetPlaylistByUin","param":{"uin":${jsonString(accountId)}}}}""",
        )
        val data = rpcData(root, "createdPlaylists")
        val rawValues = firstNonEmpty(
            data.array("v_playlist"),
            data.array("disslist"),
            data.array("list"),
        )
        return CreatedPlaylistsResult(
            userName = data.stringOrNull("nickname")
                ?: data.stringOrNull("nick")
                ?: data.stringOrNull("hostname"),
            playlists = rawValues.mapNotNull { value ->
                playlistFromCreated(value.asObject())
            },
        )
    }

    private fun isAuthExpiredFailure(failure: Throwable): Boolean {
        val providerFailure = failure.providerFailureOrNull(ID)
        if (providerFailure?.kind == ProviderFailureKind.LoginExpired) return true
        val msg = providerFailure?.technicalMessage.orEmpty()
        return msg.contains("1000") || msg.contains("104400") || msg.contains("104401")
    }

    private suspend fun encryptedUin(): String {
        currentEncryptedUin()?.let { return it }
        val accountIds = currentAccountIds()
        if (accountIds.isEmpty()) error("QQ Music account id is unavailable")
        var lastFailure: Throwable? = null
        accountIds.forEach { accountId ->
            val profile = runCatching { profileHome(accountId) }
                .onFailure { lastFailure = it }
                .getOrNull()
            profile?.encryptedUin?.takeIf(String::isNotBlank)?.let { return it }
        }
        throw lastFailure ?: IllegalStateException("QQ Music encrypted uin is unavailable")
    }

    private suspend fun profileHome(accountId: String): ProfileHomeResult {
        val root = http.getText(
            providerId = ID,
            url = queryUrl(
                "$PROFILE_BASE/rsc/fcgi-bin/fcg_get_profile_homepage.fcg",
                mapOf(
                    "cv" to "4747474",
                    "ct" to "24",
                    "format" to "json",
                    "inCharset" to "utf-8",
                    "outCharset" to "utf-8",
                    "notice" to "0",
                    "platform" to "yqq.json",
                    "needNewCode" to "0",
                    "uin" to accountId,
                    "g_tk_new_20200303" to qqToken().toString(),
                    "g_tk" to qqToken().toString(),
                    "cid" to "205360838",
                    "userid" to accountId,
                    "reqfrom" to "1",
                    "reqtype" to "0",
                    "loginUin" to accountId,
                ),
            ),
            headers = authenticatedHeaders("https://y.qq.com/portal/profile.html?uin=$accountId"),
            cacheKey = null,
        ).value.let { providerJson.parseToJsonElement(it).asObject() }

        val code = root.int("code")
        if (code != null && code != 0) {
            throw providerBusinessException(ID, code, root.errorMessage())
        }
        val data = root.obj("data")
            ?: throw providerContractException(ID, "QQ Music profile payload missing data")
        val creator = data.obj("creator")
        val userName = creator?.stringOrNull("nick")
            ?: creator?.stringOrNull("nickname")
            ?: creator?.stringOrNull("name")
            ?: creator?.stringOrNull("hostname")
            ?: data.stringOrNull("hostname")
            ?: data.stringOrNull("nickname")
            ?: data.stringOrNull("nick")
        val encryptedUin = creator?.stringOrNull("encrypt_uin")
            ?: creator?.stringOrNull("encryptUin")
            ?: creator?.stringOrNull("encuin")
            ?: creator?.stringOrNull("euin")
            ?: data.stringOrNull("encrypt_uin")
            ?: data.stringOrNull("encryptUin")
            ?: data.stringOrNull("encuin")
            ?: data.stringOrNull("euin")

        val favoriteValues = data.array("mymusic")
        val createdValues = firstNonEmpty(
            data.obj("mydiss")?.array("list").orEmpty(),
            data.array("mydiss"),
            data.array("createdDissList"),
            data.array("createdList"),
            data.array("playlists"),
            data.array("playlist"),
        )
        val favoriteFromCreator = creator?.stringOrNull("fav_pid")
            ?.takeIf { it.isNotBlank() }
            ?.let { identifier ->
                ProviderPlaylist(
                    id = playlistKey(ID, identifier),
                    title = "我喜欢",
                    providerId = ID,
                    providerName = NAME,
                    providerUrl = "https://y.qq.com/n/ryqq/playlist/$identifier",
                )
            }

        val playlists = buildList {
            favoriteValues.mapNotNullTo(this) { value ->
                playlistFromProfile(value.asObject(), favorite = true)
            }
            favoriteFromCreator?.let(::add)
            createdValues.mapNotNullTo(this) { value ->
                playlistFromProfile(value.asObject(), favorite = false)
            }
        }.distinctBy { it.id }

        val hasPlaylistPayload =
            data.containsKey("mymusic") ||
                data.containsKey("mydiss") ||
                data.containsKey("createdDissList") ||
                data.containsKey("createdList") ||
                data.containsKey("playlists") ||
                data.containsKey("playlist") ||
                creator?.containsKey("fav_pid") == true

        return ProfileHomeResult(
            userName = userName?.takeIf { it.isNotBlank() },
            encryptedUin = encryptedUin?.takeIf { it.isNotBlank() },
            playlists = playlists,
            hasPlaylistPayload = hasPlaylistPayload,
        )
    }

    private suspend fun createdPlaylists(uin: String): CreatedPlaylistsResult {
        val root = http.getText(
            providerId = ID,
            url = queryUrl(
                "$BASE/rsc/fcgi-bin/fcg_user_created_diss",
                mapOf(
                    "hostuin" to uin,
                    "sin" to "0",
                    "size" to "200",
                    "g_tk" to "5381",
                    "loginUin" to "0",
                    "format" to "json",
                    "inCharset" to "utf8",
                    "outCharset" to "utf-8",
                    "notice" to "0",
                    "platform" to "yqq.json",
                    "needNewCode" to "0",
                ),
            ),
            headers = authenticatedHeaders("https://y.qq.com/portal/profile.html"),
            cacheKey = null,
        ).value.let { providerJson.parseToJsonElement(it).asObject() }
        val data = root.obj("data")
        if (data == null) {
            val code = root.int("code")
            if (code == PRIVATE_PLAYLIST_CODE) return CreatedPlaylistsResult()
            throw providerBusinessException(ID, code, root.errorMessage())
        }
        val rawPlaylists = data.array("disslist")
        return CreatedPlaylistsResult(
            userName = data.stringOrNull("hostname")
                ?: data.stringOrNull("nickname")
                ?: data.stringOrNull("nick"),
            playlists = rawPlaylists.mapNotNull { value ->
                playlistFromCreated(value.asObject())
            },
        )
    }

    private fun playlistFromProfile(item: JsonObject, favorite: Boolean): ProviderPlaylist? {
        val identifier = item.string("dissid")
            .ifBlank { item.string("tid") }
            .ifBlank { item.string("id") }
            .takeIf { it.isNotBlank() }
            ?: return null
        val dirId = item.int("dirid") ?: item.string("dirid").toIntOrNull()
        val isFavorite = favorite || dirId == FAVORITE_DIR_ID
        return ProviderPlaylist(
            id = playlistKey(ID, identifier),
            title = item.string("title")
                .ifBlank { item.string("diss_name") }
                .ifBlank { item.string("dissname") }
                .ifBlank { item.string("name") }
                .ifBlank { if (isFavorite) "我喜欢" else "未命名歌单" },
            providerId = ID,
            providerName = NAME,
            coverUrl = item.stringOrNull("picurl")
                ?: item.stringOrNull("diss_cover")
                ?: item.stringOrNull("logo")
                ?: item.stringOrNull("cover"),
            description = item.string("desc"),
            playCount = item.long("listen_num") ?: item.long("visitnum"),
            trackCount = item.int("num0")
                ?: item.int("song_cnt")
                ?: item.int("songnum")
                ?: item.int("song_count"),
            providerUrl = "https://y.qq.com/n/ryqq/playlist/$identifier",
        )
    }

    private fun playlistFromCreated(item: JsonObject): ProviderPlaylist? {
        val dirId = item.int("dirid") ?: item.string("dirid").toIntOrNull()
        val identifier = item.string("tid")
            .ifBlank { item.string("dissid") }
            .ifBlank { item.string("id") }
            .takeIf { it.isNotBlank() }
            ?: return null
        return ProviderPlaylist(
            id = playlistKey(ID, identifier),
            title = item.string("diss_name")
                .ifBlank { item.string("dissname") }
                .ifBlank { item.string("title") }
                .ifBlank { if (dirId == FAVORITE_DIR_ID) "我喜欢" else "未命名歌单" },
            providerId = ID,
            providerName = NAME,
            coverUrl = item.stringOrNull("diss_cover")
                ?: item.stringOrNull("logo")
                ?: item.stringOrNull("picurl")
                ?: item.stringOrNull("cover"),
            description = item.string("desc"),
            playCount = item.long("listen_num") ?: item.long("visitnum"),
            trackCount = item.int("song_cnt") ?: item.int("songnum"),
            providerUrl = "https://y.qq.com/n/ryqq/playlist/$identifier",
        )
    }

    private fun playlistFromFavorite(item: JsonObject): ProviderPlaylist? {
        val identifier = item.string("tid")
            .ifBlank { item.string("dissid") }
            .ifBlank { item.string("id") }
            .takeIf(String::isNotBlank)
            ?: return null
        return ProviderPlaylist(
            id = playlistKey(ID, identifier),
            title = item.string("title")
                .ifBlank { item.string("dissname") }
                .ifBlank { item.string("name") }
                .ifBlank { "未命名歌单" },
            providerId = ID,
            providerName = NAME,
            coverUrl = item.stringOrNull("picurl")
                ?: item.stringOrNull("picUrl")
                ?: item.stringOrNull("cover")
                ?: item.stringOrNull("logo")
                ?: item.stringOrNull("albumPicUrl"),
            description = item.string("desc").ifBlank { item.string("nickname") },
            playCount = item.long("play_cnt")
                ?: item.long("listennum")
                ?: item.long("listen_num"),
            trackCount = item.int("songnum")
                ?: item.int("songNum")
                ?: item.int("song_cnt"),
            providerUrl = "https://y.qq.com/n/ryqq/playlist/$identifier",
        )
    }

    private fun artistFromFollow(item: JsonObject): ProviderMediaItem? {
        val identifier = item.string("MID")
            .ifBlank { item.string("mid") }
            .ifBlank { item.string("SingerMid") }
            .ifBlank { item.string("singerMid") }
            .takeIf(String::isNotBlank)
            ?: return null
        return ProviderMediaItem(
            id = mediaItemKey(ProviderMediaItemType.Artist, ID, identifier),
            title = item.string("Name")
                .ifBlank { item.string("name") }
                .ifBlank { item.string("SingerName") },
            providerId = ID,
            providerName = NAME,
            type = ProviderMediaItemType.Artist,
            coverUrl = item.stringOrNull("AvatarUrl")
                ?: item.stringOrNull("avatarUrl")
                ?: item.stringOrNull("picUrl")
                ?: artistCover(identifier),
            description = item.string("Desc").ifBlank { item.string("desc") },
            providerUrl = "https://y.qq.com/n/ryqq/singer/$identifier",
        )
    }

    private fun albumFromFavorite(item: JsonObject): ProviderMediaItem? {
        val albumId = item.string("id")
            .ifBlank { item.string("albumID") }
            .ifBlank { item.string("albumId") }
        val mid = item.string("mid")
            .ifBlank { item.string("albumMid") }
            .ifBlank { item.string("albumMID") }
            .ifBlank { item.string("pmid") }
        val identifier = albumId.ifBlank { mid }.takeIf(String::isNotBlank) ?: return null
        val artists = firstNonEmpty(item.array("v_singer"), item.array("singer"))
            .map { value ->
                val singer = value.asObject()
                singer.string("name").ifBlank { singer.string("singerName") }
            }
            .filter(String::isNotBlank)
            .joinToString(" / ")
        return ProviderMediaItem(
            id = mediaItemKey(ProviderMediaItemType.Album, ID, identifier),
            title = item.string("name")
                .ifBlank { item.string("albumName") }
                .ifBlank { item.string("title") },
            providerId = ID,
            providerName = NAME,
            type = ProviderMediaItemType.Album,
            coverUrl = item.stringOrNull("picurl")
                ?: item.stringOrNull("picUrl")
                ?: item.stringOrNull("logo")
                ?: mid.takeIf(String::isNotBlank)?.let(::albumCover),
            description = artists,
            providerUrl = "https://y.qq.com/n/ryqq/albumDetail/$identifier",
            trackCount = item.int("songnum")
                ?: item.int("songNum")
                ?: item.int("song_count"),
        )
    }

    private suspend fun currentAccountIds(): List<String> {
        val values = qqCookies()
        if (values.isEmpty()) return emptyList()
        val loginType = values["login_type"]?.toIntOrNull()
        val tmeLoginType = values["loginType"]?.toIntOrNull()
        val musickey = values["musickey"].orEmpty().ifBlank { values["qqmusic_key"].orEmpty() }
        val isWechat = loginType == WECHAT_LOGIN_TYPE ||
            tmeLoginType == 1 ||
            musickey.startsWith("W_X") ||
            !values["wxopenid"].isNullOrBlank() ||
            !values["wxunionid"].isNullOrBlank()
        val keys = if (isWechat) {
            listOf("str_musicid", "musicid", "wxuin", "uin")
        } else {
            listOf("uin", "str_musicid", "musicid", "wxuin")
        }
        return keys.mapNotNull { key -> normalizeAccountId(values[key]) }.distinct()
    }

    private suspend fun currentEncryptedUin(): String? {
        val values = qqCookies()
        return listOf("encryptUin", "encrypt_uin", "encuin", "euin")
            .asSequence()
            .mapNotNull { key -> values[key]?.trim()?.takeIf(String::isNotBlank) }
            .firstOrNull()
    }

    private suspend fun qqCookies(): Map<String, String> {
        val stored = credentials.read(ID) ?: return emptyMap()
        return parseCookies(stored.cookieHeader.orEmpty()) + stored.cookies
    }

    private suspend fun qqToken(): Long = qqToken(qqCookies())

    private fun qqToken(values: Map<String, String>): Long {
        val tokenSource = listOf("qqmusic_key", "p_skey", "skey", "p_lskey", "lskey")
            .asSequence()
            .mapNotNull { values[it] }
            .firstOrNull()
            .orEmpty()
        if (tokenSource.isBlank()) return 5_381L
        var hash = 5_381L
        tokenSource.forEach { character ->
            hash = (hash * 33 + character.code) and 0xffff_ffffL
        }
        return hash and 0x7fff_ffffL
    }

    private fun normalizeAccountId(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val digits = when {
            value.all(Char::isDigit) -> value
            value.startsWith('o') && value.drop(1).isNotEmpty() && value.drop(1).all(Char::isDigit) -> value.drop(1)
            else -> return null
        }
        return digits.takeIf { it.any { character -> character != '0' } }
    }

    private fun isLikelyQqNumber(value: String): Boolean =
        value.length in MIN_QQ_UIN_LENGTH..MAX_QQ_UIN_LENGTH && value.all(Char::isDigit)

    private suspend fun rpc(
        payload: String,
        kind: ProviderRequestKind = ProviderRequestKind.SafeRead,
    ): JsonObject {
        val request = qqRpcPayload(payload)
        return http.getText(
            providerId = ID,
            url = queryUrl(
                "$RPC_BASE/cgi-bin/musicu.fcg",
                mapOf(
                    "_" to currentTimeMillis().toString(),
                    "sign" to contentSign(request),
                    "data" to request,
                ),
            ),
            headers = authenticatedHeaders("https://y.qq.com/"),
            kind = kind,
            cacheKey = null,
        ).value.let { providerJson.parseToJsonElement(it).asObject() }
    }

    private suspend fun qqRpcPayload(payload: String): String {
        val root = providerJson.parseToJsonElement(payload).jsonObject
        val values = qqCookies()
        val uin = values["wxuin"]?.removePrefix("o")?.takeIf(String::isNotBlank)
            ?: values["uin"]?.removePrefix("o")?.takeIf(String::isNotBlank)
            ?: values["str_musicid"]?.takeIf(String::isNotBlank)
            ?: values["musicid"]?.takeIf(String::isNotBlank)
            ?: "0"
        val token = qqToken(values)
        val authst = values["musickey"].orEmpty().ifBlank { values["qqmusic_key"].orEmpty() }
        val tmeLoginType = values["loginType"]?.toIntOrNull()
            ?: if (authst.startsWith("W_X")) 1 else if (values["login_type"] == "2") 1 else 2
        val common = buildMap<String, kotlinx.serialization.json.JsonElement> {
            put("loginUin", JsonPrimitive(uin))
            put("hostUin", JsonPrimitive(0))
            put("g_tk", JsonPrimitive(token))
            put("inCharset", JsonPrimitive("utf8"))
            put("outCharset", JsonPrimitive("utf-8"))
            put("notice", JsonPrimitive(0))
            put("platform", JsonPrimitive("yqq"))
            put("needNewCode", JsonPrimitive(0))
            if (uin != "0") put("qq", JsonPrimitive(uin))
            if (authst.isNotBlank()) {
                put("authst", JsonPrimitive(authst))
                put("tmeLoginType", JsonPrimitive(tmeLoginType))
            }
        }
        val mergedComm = JsonObject(common + (root.obj("comm") ?: emptyMap()))
        return providerJson.encodeToString(
            JsonObject.serializer(),
            JsonObject(root + ("comm" to mergedComm)),
        )
    }

    private fun rpcData(root: JsonObject, key: String): JsonObject {
        val envelope = root.obj(key) ?: root
        val code = envelope.int("code")
        if (code != null && code != 0) {
            throw providerBusinessException(ID, code, envelope.errorMessage())
        }
        return envelope.obj("data") ?: envelope
    }

    private suspend fun authenticatedHeaders(referer: String): Map<String, String> = buildMap {
        put("User-Agent", DEFAULT_USER_AGENT)
        put("Referer", referer)
        cookieHeader(credentials.read(ID)).takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
    }

    private fun queryUrl(base: String, params: Map<String, String>): String {
        val encoded = params.entries.joinToString("&") { (key, value) ->
            "${encodeUrlComponent(key)}=${encodeUrlComponent(value)}"
        }
        return if (encoded.isBlank()) base else "$base?$encoded"
    }

    private fun encodeUrlComponent(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val current = byte.toInt() and 0xff
            if (
                current in 0x30..0x39 ||
                current in 0x41..0x5a ||
                current in 0x61..0x7a ||
                current in setOf(45, 46, 95, 126)
            ) {
                append(current.toChar())
            } else {
                append('%')
                append("0123456789ABCDEF"[current ushr 4])
                append("0123456789ABCDEF"[current and 15])
            }
        }
    }

    private fun jsonString(value: String): String =
        "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

    private fun contentSign(data: String): String {
        val randomPart = buildString {
            repeat(Random.nextInt(10, 17)) {
                append(CONTENT_SIGN_ALPHABET[Random.nextInt(CONTENT_SIGN_ALPHABET.length)])
            }
        }
        return "zza$randomPart${md5Hex("CJBPACrRuNy7$data")}" 
    }

    private fun albumCover(mid: String): String =
        "https://y.gtimg.cn/music/photo_new/T002R300x300M000$mid.jpg"

    private fun artistCover(mid: String): String =
        "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg"

    private fun firstNonEmpty(vararg values: List<kotlinx.serialization.json.JsonElement>): List<kotlinx.serialization.json.JsonElement> =
        values.firstOrNull { it.isNotEmpty() }.orEmpty()

    private fun JsonObject.errorMessage(): String =
        string("message").ifBlank { string("msg") }.ifBlank { string("errmsg") }.ifBlank { string("error") }

    private fun Throwable.providerMessage(fallback: String): String =
        providerFailureOrNull(ID)?.userMessage ?: fallback

    private fun CreatedPlaylistsResult?.orEmptyPlaylists(): List<ProviderPlaylist> = this?.playlists.orEmpty()

    private data class CreatedPlaylistsResult(
        val userName: String? = null,
        val playlists: List<ProviderPlaylist> = emptyList(),
    )

    private data class ProfileHomeResult(
        val userName: String? = null,
        val encryptedUin: String? = null,
        val playlists: List<ProviderPlaylist> = emptyList(),
        val hasPlaylistPayload: Boolean = false,
    ) {
        fun isMeaningful(): Boolean =
            userName != null || encryptedUin != null || playlists.isNotEmpty() || hasPlaylistPayload
    }

    private companion object {
        const val ID = "qqmusic"
        const val NAME = "QQ 音乐"
        const val BASE = "https://c.y.qq.com"
        const val PROFILE_BASE = "https://c6.y.qq.com"
        const val RPC_BASE = "https://u.y.qq.com"
        const val FAVORITE_DIR_ID = 201
        const val PRIVATE_PLAYLIST_CODE = 4000
        const val WECHAT_LOGIN_TYPE = 2
        const val MIN_QQ_UIN_LENGTH = 5
        const val MAX_QQ_UIN_LENGTH = 12
        const val FAVORITE_RESOURCE_PLAYLIST = "playlist"
        const val FAVORITE_RESOURCE_ARTIST = "artist"
        const val FAVORITE_RESOURCE_ALBUM = "album"
        const val FAVORITE_STATE_PAGE_SIZE = 100
        const val FAVORITE_STATE_MAX_PAGES = 20
        const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"
        const val CONTENT_SIGN_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    }
}

internal data class QQMusicUserLibrarySnapshot(
    val userName: String? = null,
    val playlists: List<ProviderPlaylist> = emptyList(),
)
