package org.feeluown.mobile.provider.qqmusic

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.feeluown.mobile.provider.core.ProviderCredentialStore
import org.feeluown.mobile.provider.core.ProviderCredentials
import org.feeluown.mobile.provider.core.int
import org.feeluown.mobile.provider.core.long
import org.feeluown.mobile.provider.core.network.ProviderHttpClient
import org.feeluown.mobile.provider.core.network.ProviderRequestKind
import org.feeluown.mobile.provider.core.network.currentTimeMillis
import org.feeluown.mobile.provider.core.obj
import org.feeluown.mobile.provider.core.parseCookies
import org.feeluown.mobile.provider.core.providerJson
import org.feeluown.mobile.provider.core.string
import kotlin.random.Random

internal class QQMusicSessionManager(
    private val http: ProviderHttpClient,
    private val credentials: ProviderCredentialStore,
    private val nowMillis: () -> Long = { currentTimeMillis() },
) {
    private val refreshMutex = Mutex()
    private val deviceMutex = Mutex()
    private var cachedUdid: String? = null

    suspend fun deviceUdid(): String = deviceMutex.withLock {
        cachedUdid?.takeIf(String::isNotBlank)?.let { return@withLock it }
        val stored = readCookieMap()
        val existing = stored[KEY_GUID]?.takeIf(String::isNotBlank)
            ?: stored[KEY_UDID]?.takeIf(String::isNotBlank)
        val resolved = existing ?: generateHex32()
        cachedUdid = resolved
        resolved
    }

    suspend fun readCookieMap(): Map<String, String> {
        val stored = credentials.read(ID) ?: return emptyMap()
        return parseCookies(stored.cookieHeader.orEmpty()) + stored.cookies
    }

    suspend fun saveFromLoginResponse(
        data: JsonObject,
        explicitLoginType: Int? = null,
        existingUdid: String? = null,
    ): ProviderCredentials {
        val prev = readCookieMap()
        val udid = existingUdid?.takeIf(String::isNotBlank)
            ?: prev[KEY_GUID]?.takeIf(String::isNotBlank)
            ?: deviceUdid()

        val musickey = data.string("musickey").ifBlank { prev["musickey"].orEmpty() }
        val musicid = data.long("musicid")?.takeIf { it > 0L }?.toString()
            ?: data.string("str_musicid").takeIf(String::isNotBlank)
            ?: prev["musicid"].orEmpty()
        val strMusicid = data.string("str_musicid").ifBlank { musicid }
        val loginType = explicitLoginType
            ?: data.int("loginType")?.takeIf { it > 0 }
            ?: prev["loginType"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: if (musickey.startsWith("W_X")) LOGIN_TYPE_WECHAT else LOGIN_TYPE_QQ

        val refreshKey = data.string("refresh_key").ifBlank { prev["refresh_key"].orEmpty() }
        val refreshToken = data.string("refresh_token").ifBlank { prev["refresh_token"].orEmpty() }
        val accessToken = data.string("access_token").ifBlank { prev["access_token"].orEmpty() }
        val openid = data.string("openid").ifBlank { prev["openid"].orEmpty() }
        val unionid = data.string("unionid").ifBlank { prev["unionid"].orEmpty() }
        val encryptUin = data.string("encryptUin").ifBlank { prev["encryptUin"].orEmpty() }
        val expiredAt = data.long("expired_at")?.takeIf { it > 0L }?.toString()
            ?: prev["expired_at"].orEmpty()
        val createTime = data.long("musickeyCreateTime")?.takeIf { it > 0L }
            ?: (nowMillis() / 1000L)
        val expiresIn = data.long("keyExpiresIn")?.takeIf { it > 0L }
            ?: prev["keyExpiresIn"]?.toLongOrNull()
            ?: DEFAULT_KEY_EXPIRES_IN_SECONDS

        val cookies = buildMap {
            if (musicid.isNotBlank()) {
                put("musicid", musicid)
                put("uin", musicid)
                if (loginType == LOGIN_TYPE_WECHAT) {
                    put("wxuin", musicid)
                }
            }
            if (strMusicid.isNotBlank()) put("str_musicid", strMusicid)
            if (musickey.isNotBlank()) {
                put("musickey", musickey)
                put("qqmusic_key", musickey)
                put("qm_keyst", musickey)
            }
            if (refreshKey.isNotBlank()) put("refresh_key", refreshKey)
            if (refreshToken.isNotBlank()) put("refresh_token", refreshToken)
            if (accessToken.isNotBlank()) put("access_token", accessToken)
            if (openid.isNotBlank()) {
                put("openid", openid)
                if (loginType == LOGIN_TYPE_WECHAT) put("wxopenid", openid)
            }
            if (unionid.isNotBlank()) {
                put("unionid", unionid)
                if (loginType == LOGIN_TYPE_WECHAT) put("wxunionid", unionid)
            }
            if (encryptUin.isNotBlank()) put("encryptUin", encryptUin)
            if (expiredAt.isNotBlank()) put("expired_at", expiredAt)
            put("loginType", loginType.toString())
            put("login_type", if (loginType == LOGIN_TYPE_WECHAT) "2" else "1")
            put("musickeyCreateTime", createTime.toString())
            put("keyExpiresIn", expiresIn.toString())
            put(KEY_GUID, udid)
            put(KEY_UDID, udid)
        }
        val next = ProviderCredentials(cookies = cookies)
        credentials.write(ID, next)
        return next
    }

    suspend fun ensureFreshCredentials(force: Boolean = false): Boolean = refreshMutex.withLock {
        val values = readCookieMap()
        val refreshKey = values["refresh_key"].orEmpty()
        val musickey = values["musickey"].orEmpty().ifBlank { values["qqmusic_key"].orEmpty() }
        if (refreshKey.isBlank() || musickey.isBlank()) return@withLock false

        val nowSec = nowMillis() / 1000L
        val createTime = values["musickeyCreateTime"]?.toLongOrNull() ?: 0L
        val expiresIn = values["keyExpiresIn"]?.toLongOrNull() ?: 0L
        val needsRefresh = force || (
            createTime > 0L &&
                expiresIn > 0L &&
                nowSec >= createTime + expiresIn - REFRESH_WINDOW_SECONDS
            )
        if (!needsRefresh) return@withLock false

        val loginType = values["loginType"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: if (musickey.startsWith("W_X")) LOGIN_TYPE_WECHAT else LOGIN_TYPE_QQ
        val musicid = values["musicid"]?.toLongOrNull() ?: 0L
        val strMusicid = values["str_musicid"].orEmpty().ifBlank { values["musicid"].orEmpty() }
        val openid = values["openid"].orEmpty()
        val refreshToken = values["refresh_token"].orEmpty()
        val accessToken = values["access_token"].orEmpty()
        val unionid = values["unionid"].orEmpty()
        val expiredAt = values["expired_at"]?.toLongOrNull() ?: 0L
        val udid = deviceUdid()

        val param = buildJsonObject {
            put("openid", openid)
            put("refresh_token", refreshToken)
            put("musickey", musickey)
            put("refresh_key", refreshKey)
            put("loginMode", 2)
            when (loginType) {
                LOGIN_TYPE_WECHAT -> {
                    put("str_musicid", strMusicid)
                    put("unionid", unionid)
                }
                LOGIN_TYPE_QQ -> {
                    put("access_token", accessToken)
                    put("expired_in", expiredAt)
                    put("musicid", musicid)
                }
                else -> {
                    put("access_token", accessToken)
                    put("expired_in", expiredAt)
                    put("str_musicid", strMusicid)
                    put("musicid", musicid)
                    put("unionid", unionid)
                }
            }
        }
        val comm = buildJsonObject {
            put("ct", 11)
            put("cv", 13020508)
            put("v", 13020508)
            put("tmeAppID", "qqmusic")
            put("tmeLoginType", loginType)
            put("chid", "10003505")
            put("udid", udid)
            put("OpenUDID", udid)
            if (musicid > 0L) put("qq", musicid.toString())
            put("authst", musickey)
        }
        val payload = buildJsonObject {
            put("comm", comm)
            put(
                "req",
                buildJsonObject {
                    put("module", "music.login.LoginServer")
                    put("method", "Login")
                    put("param", param)
                },
            )
        }

        val bodyText = runCatching {
            val payloadJson = providerJson.encodeToString(JsonObject.serializer(), payload)
            http.postJson(
                providerId = ID,
                url = "https://u.y.qq.com/cgi-bin/musicu.fcg?sign=${qqSign(payloadJson)}",
                json = payloadJson,
                headers = mapOf(
                    "User-Agent" to ANDROID_USER_AGENT,
                    "Referer" to "https://y.qq.com/",
                ),
                kind = ProviderRequestKind.Auth,
                cacheKey = null,
            ).value
        }.getOrNull() ?: return@withLock false

        val root = runCatching { providerJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
            ?: return@withLock false
        val req = root.obj("req") ?: return@withLock false
        if (req.int("code") != 0) return@withLock false
        val data = req.obj("data") ?: return@withLock false
        if (data.string("musickey").isBlank()) return@withLock false

        saveFromLoginResponse(data, explicitLoginType = loginType, existingUdid = udid)
        true
    }

    private fun generateHex32(): String = buildString(32) {
        repeat(32) {
            append(HEX_CHARS[Random.nextInt(HEX_CHARS.length)])
        }
    }

    companion object {
        private const val ID = QQMusicProviderDefinition.ID
        private const val KEY_GUID = "qqmusic_guid"
        private const val KEY_UDID = "udid"
        private const val LOGIN_TYPE_WECHAT = 1
        private const val LOGIN_TYPE_QQ = 2
        private const val REFRESH_WINDOW_SECONDS = 6L * 3600L
        private const val DEFAULT_KEY_EXPIRES_IN_SECONDS = 259_200L
        private const val HEX_CHARS = "0123456789abcdef"
        internal const val ANDROID_USER_AGENT = "okhttp/4.12.0"
    }
}

internal fun qqHash33(value: String, init: Long = 0L): Long {
    var hash = init
    for (ch in value) {
        hash += (hash shl 5) + ch.code.toLong()
    }
    return hash and 0x7fff_ffffL
}
