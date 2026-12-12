package org.feeluown.mobile.provider.qqmusic

import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.content.TextContent
import io.ktor.http.formUrlEncode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.feeluown.mobile.ProviderAuthState
import org.feeluown.mobile.ProviderQrCode
import org.feeluown.mobile.ProviderQrLoginChannel
import org.feeluown.mobile.ProviderQrPollResult
import org.feeluown.mobile.ProviderSmsSendResult
import org.feeluown.mobile.provider.core.ProviderQrLoginCapability
import org.feeluown.mobile.provider.core.ProviderSmsLoginCapability
import org.feeluown.mobile.provider.core.int
import org.feeluown.mobile.provider.core.network.ProviderHttpClient
import org.feeluown.mobile.provider.core.network.ProviderNetworkException
import org.feeluown.mobile.provider.core.network.ProviderRequestKind
import org.feeluown.mobile.provider.core.network.currentTimeMillis
import org.feeluown.mobile.provider.core.obj
import org.feeluown.mobile.provider.core.providerJson
import org.feeluown.mobile.provider.core.string
import org.feeluown.mobile.providerBusinessException
import kotlin.random.Random

internal class QQMusicNativeLoginClient(
    private val http: ProviderHttpClient,
    private val sessionManager: QQMusicSessionManager,
    private val authStateProvider: suspend () -> ProviderAuthState,
    private val nowMillis: () -> Long = { currentTimeMillis() },
) : ProviderQrLoginCapability, ProviderSmsLoginCapability {

    override suspend fun createQrCode(channel: ProviderQrLoginChannel): ProviderQrCode = when (channel) {
        ProviderQrLoginChannel.WeChat -> createWeChatQr()
        ProviderQrLoginChannel.QQ -> createQqQr()
    }

    override suspend fun pollQrCode(qrCode: ProviderQrCode): ProviderQrPollResult = when (qrCode.channel) {
        ProviderQrLoginChannel.WeChat -> pollWeChatQr(qrCode)
        ProviderQrLoginChannel.QQ -> pollQqQr(qrCode)
    }

    override suspend fun sendSmsAuthCode(phoneNumber: String, countryCode: Int): ProviderSmsSendResult {
        val normalizedPhone = phoneNumber.trim()
        if (normalizedPhone.isBlank()) {
            return ProviderSmsSendResult.Failed("请输入手机号")
        }
        val udid = sessionManager.deviceUdid()
        val param = buildJsonObject {
            put("tmeAppid", "qqmusic")
            put("areaCode", countryCode.toString())
            put("phoneNo", normalizedPhone)
        }
        val comm = buildAndroidComm(udid = udid, loginMethod = 3, loginType = null)
        val req = callLoginCgi(
            method = "SendPhoneAuthCode",
            param = param,
            comm = comm,
        )
        val code = req.int("code") ?: -1
        val data = req.obj("data") ?: JsonObject(emptyMap())
        return when (code) {
            SMS_CODE_SENT -> ProviderSmsSendResult.Sent
            SMS_CODE_CAPTCHA -> {
                val securityUrl = data.string("securityURL")
                if (securityUrl.isBlank()) {
                    ProviderSmsSendResult.Failed("需要安全验证，但未返回验证地址")
                } else {
                    ProviderSmsSendResult.CaptchaRequired(securityUrl = securityUrl, udid = udid)
                }
            }
            SMS_CODE_FREQUENCY,
            ERR_RATE_LIMITED,
            -> ProviderSmsSendResult.RateLimited("发送验证码过于频繁，请稍后重试")
            else -> ProviderSmsSendResult.Failed(loginErrorMessage(code, data, "发送验证码失败 (code=$code)"))
        }
    }

    override suspend fun loginWithSmsCode(phoneNumber: String, code: String): ProviderAuthState {
        val normalizedPhone = phoneNumber.trim()
        val normalizedCode = code.trim()
        require(normalizedPhone.isNotBlank()) { "请输入手机号" }
        require(normalizedCode.isNotBlank()) { "请输入验证码" }

        val udid = sessionManager.deviceUdid()
        val param = buildJsonObject {
            put("phoneNo", normalizedPhone)
            put("code", normalizedCode)
            put("loginMode", 1)
        }
        val comm = buildAndroidComm(udid = udid, loginMethod = 3, loginType = 0)
        val req = callLoginCgi(
            method = "Login",
            param = param,
            comm = comm,
        )
        val data = validateLoginEnvelope(req)
        sessionManager.saveFromLoginResponse(data, existingUdid = udid)
        return authStateProvider()
    }

    private suspend fun createWeChatQr(): ProviderQrCode {
        val page = http.executeRaw(
            method = HttpMethod.Get,
            url = queryUrl(
                "https://open.weixin.qq.com/connect/qrconnect",
                mapOf(
                    "appid" to WX_APP_ID,
                    "redirect_uri" to "https://y.qq.com/portal/wx_redirect.html?login_type=2&surl=https://y.qq.com/",
                    "response_type" to "code",
                    "scope" to "snsapi_login",
                    "state" to "STATE",
                    "href" to "https://y.qq.com/mediastyle/music_v17/src/css/popup_wechat.css#wechat_redirect",
                ),
            ),
        ).bodyText()
        val uuid = WX_UUID_REGEX.find(page)?.groupValues?.getOrNull(1)
            ?.takeIf(String::isNotBlank)
            ?: throw IllegalStateException("获取微信登录二维码 uuid 失败")

        val qrImage = http.executeRaw(
            method = HttpMethod.Get,
            url = "https://open.weixin.qq.com/connect/qrcode/$uuid",
            headers = mapOf("Referer" to "https://open.weixin.qq.com/connect/qrconnect"),
        )
        return ProviderQrCode(
            providerId = ID,
            channel = ProviderQrLoginChannel.WeChat,
            identifier = uuid,
            imageBytes = qrImage.bodyBytes,
            mimeType = "image/jpeg",
        )
    }

    private suspend fun pollWeChatQr(qrCode: ProviderQrCode): ProviderQrPollResult {
        val response = try {
            http.executeRaw(
                method = HttpMethod.Get,
                url = queryUrl(
                    "https://lp.open.weixin.qq.com/connect/l/qrconnect",
                    mapOf(
                        "uuid" to qrCode.identifier,
                        "_" to nowMillis().toString(),
                    ),
                ),
                headers = mapOf("Referer" to "https://open.weixin.qq.com/"),
            )
        } catch (_: ProviderNetworkException.Timeout) {
            return ProviderQrPollResult.Pending
        }

        val match = WX_STATUS_REGEX.find(response.bodyText())
            ?: return ProviderQrPollResult.Failed("无法解析微信扫码状态")
        val errCode = match.groupValues[1].toIntOrNull()
            ?: return ProviderQrPollResult.Failed("无效的微信扫码状态码")
        val wxCode = match.groupValues[2]

        return when (errCode) {
            WX_ERR_WAIT_SCAN -> ProviderQrPollResult.Pending
            WX_ERR_SCANNED -> ProviderQrPollResult.Scanned
            WX_ERR_TIMEOUT -> ProviderQrPollResult.Expired
            WX_ERR_CANCEL -> ProviderQrPollResult.Refused
            WX_ERR_CONFIRMED -> {
                if (wxCode.isBlank()) {
                    ProviderQrPollResult.Failed("微信授权成功但未返回授权码")
                } else {
                    authorizeWeChatCode(wxCode)
                }
            }
            else -> ProviderQrPollResult.Failed("微信扫码异常 (code=$errCode)")
        }
    }

    private suspend fun authorizeWeChatCode(wxCode: String): ProviderQrPollResult {
        val udid = sessionManager.deviceUdid()
        val req = callLoginCgi(
            method = "Login",
            param = buildJsonObject {
                put("code", wxCode)
                put("strAppid", WX_APP_ID)
            },
            comm = buildAndroidComm(udid = udid, loginMethod = null, loginType = 1),
        )
        val data = runCatching { validateLoginEnvelope(req) }.getOrElse { error ->
            return ProviderQrPollResult.Failed(error.message ?: "微信登录换取凭证失败")
        }
        sessionManager.saveFromLoginResponse(data, explicitLoginType = 1, existingUdid = udid)
        return ProviderQrPollResult.Authorized(authStateProvider())
    }

    private suspend fun createQqQr(): ProviderQrCode {
        val response = http.executeRaw(
            method = HttpMethod.Get,
            url = queryUrl(
                "https://ssl.ptlogin2.qq.com/ptqrshow",
                mapOf(
                    "appid" to QQ_PT_APP_ID,
                    "e" to "2",
                    "l" to "M",
                    "s" to "3",
                    "d" to "72",
                    "v" to "4",
                    "t" to Random.nextDouble().toString(),
                    "daid" to QQ_DAID,
                    "pt_3rd_aid" to QQ_THIRD_AID,
                ),
            ),
            headers = mapOf("Referer" to "https://xui.ptlogin2.qq.com/"),
        )
        val qrsig = response.setCookies()["qrsig"]
            ?.takeIf(String::isNotBlank)
            ?: throw IllegalStateException("获取 QQ 二维码 qrsig 失败")
        return ProviderQrCode(
            providerId = ID,
            channel = ProviderQrLoginChannel.QQ,
            identifier = qrsig,
            imageBytes = response.bodyBytes,
            mimeType = "image/png",
        )
    }

    private suspend fun pollQqQr(qrCode: ProviderQrCode): ProviderQrPollResult {
        val qrsig = qrCode.identifier
        val response = http.executeRaw(
            method = HttpMethod.Get,
            url = queryUrl(
                "https://ssl.ptlogin2.qq.com/ptqrlogin",
                mapOf(
                    "u1" to "https://graph.qq.com/oauth2.0/login_jump",
                    "ptqrtoken" to qqHash33(qrsig, init = 0L).toString(),
                    "ptredirect" to "0",
                    "h" to "1",
                    "t" to "1",
                    "g" to "1",
                    "from_ui" to "1",
                    "ptlang" to "2052",
                    "action" to "0-0-${nowMillis()}",
                    "js_ver" to "20102616",
                    "js_type" to "1",
                    "pt_uistyle" to "40",
                    "aid" to QQ_PT_APP_ID,
                    "daid" to QQ_DAID,
                    "pt_3rd_aid" to QQ_THIRD_AID,
                    "has_onekey" to "1",
                ),
            ),
            headers = mapOf(
                "Referer" to "https://xui.ptlogin2.qq.com/",
                "Cookie" to "qrsig=$qrsig",
            ),
        )
        val cbMatch = QQ_STATUS_REGEX.find(response.bodyText())
            ?: return ProviderQrPollResult.Failed("无法解析 QQ 扫码状态")
        val args = QQ_ARGS_REGEX.findAll(cbMatch.groupValues[1])
            .map { it.groupValues[1] }
            .toList()
        val code = args.firstOrNull()?.toIntOrNull()
            ?: return ProviderQrPollResult.Failed("无效的 QQ 扫码状态码")

        return when (code) {
            QQ_ERR_WAIT_SCAN -> ProviderQrPollResult.Pending
            QQ_ERR_SCANNED -> ProviderQrPollResult.Scanned
            QQ_ERR_TIMEOUT -> ProviderQrPollResult.Expired
            QQ_ERR_REFUSED -> ProviderQrPollResult.Refused
            QQ_ERR_DONE -> {
                val jumpUrl = args.getOrNull(2).orEmpty()
                val sigx = QQ_SIGX_REGEX.find(jumpUrl)?.groupValues?.getOrNull(1).orEmpty()
                val uin = QQ_UIN_REGEX.find(jumpUrl)?.groupValues?.getOrNull(1).orEmpty()
                if (sigx.isBlank() || uin.isBlank()) {
                    ProviderQrPollResult.Failed("QQ 授权成功但缺少 ptsigx/uin")
                } else {
                    authorizeQqQr(uin = uin, sigx = sigx)
                }
            }
            else -> ProviderQrPollResult.Failed("QQ 扫码异常 (code=$code)")
        }
    }

    private suspend fun authorizeQqQr(uin: String, sigx: String): ProviderQrPollResult {
        val checkSigResp = http.executeRaw(
            method = HttpMethod.Get,
            url = queryUrl(
                "https://ssl.ptlogin2.graph.qq.com/check_sig",
                mapOf(
                    "uin" to uin,
                    "pttype" to "1",
                    "service" to "ptqrlogin",
                    "nodirect" to "0",
                    "ptsigx" to sigx,
                    "s_url" to "https://graph.qq.com/oauth2.0/login_jump",
                    "ptlang" to "2052",
                    "ptredirect" to "100",
                    "aid" to QQ_PT_APP_ID,
                    "daid" to QQ_DAID,
                    "j_later" to "0",
                    "low_login_hour" to "0",
                    "regmaster" to "0",
                    "pt_login_type" to "3",
                    "pt_aid" to "0",
                    "pt_aaid" to "16",
                    "pt_light" to "0",
                    "pt_3rd_aid" to QQ_THIRD_AID,
                ),
            ),
            headers = mapOf("Referer" to "https://xui.ptlogin2.qq.com/"),
            followRedirects = false,
        )
        val sigCookies = checkSigResp.setCookies()
        val pSkey = sigCookies["p_skey"].orEmpty()
        if (pSkey.isBlank()) {
            return ProviderQrPollResult.Failed("获取 QQ 互联 p_skey 失败")
        }

        val form = Parameters.build {
            append("response_type", "code")
            append("client_id", QQ_THIRD_AID)
            append("redirect_uri", "https://y.qq.com/portal/wx_redirect.html?login_type=1&surl=https://y.qq.com/")
            append("scope", "get_user_info,get_app_friends")
            append("state", "state")
            append("switch", "")
            append("from_ptlogin", "1")
            append("src", "1")
            append("update_auth", "1")
            append("openapi", "1010_1030")
            append("g_tk", qqHash33(pSkey, init = 5_381L).toString())
            append("auth_time", (nowMillis() / 1000L * 1000L).toString())
            append("ui", randomUuidLike())
        }
        val authResp = http.executeRaw(
            method = HttpMethod.Post,
            url = "https://graph.qq.com/oauth2.0/authorize",
            headers = mapOf(
                "Referer" to "https://graph.qq.com/",
                "Cookie" to sigCookies.entries.joinToString("; ") { (k, v) -> "$k=$v" },
            ),
            body = TextContent(form.formUrlEncode(), ContentType.Application.FormUrlEncoded),
            followRedirects = false,
        )
        val location = authResp.header("Location").orEmpty()
        val oauthCode = Regex("(?<=code=)(.+?)(?=&|$)").find(location)?.value.orEmpty()
        if (oauthCode.isBlank()) {
            return ProviderQrPollResult.Failed("获取 QQ 互联授权码失败")
        }

        val udid = sessionManager.deviceUdid()
        val req = callLoginCgi(
            module = "QQConnectLogin.LoginServer",
            method = "QQLogin",
            param = buildJsonObject { put("code", oauthCode) },
            comm = buildAndroidComm(udid = udid, loginMethod = null, loginType = 2),
        )
        val data = runCatching { validateLoginEnvelope(req) }.getOrElse { error ->
            return ProviderQrPollResult.Failed(error.message ?: "QQ 登录换取凭证失败")
        }
        sessionManager.saveFromLoginResponse(data, explicitLoginType = 2, existingUdid = udid)
        return ProviderQrPollResult.Authorized(authStateProvider())
    }

    private suspend fun callLoginCgi(
        module: String = "music.login.LoginServer",
        method: String,
        param: JsonObject,
        comm: JsonObject,
    ): JsonObject {
        val payload = buildJsonObject {
            put("comm", comm)
            put(
                "req",
                buildJsonObject {
                    put("module", module)
                    put("method", method)
                    put("param", param)
                },
            )
        }
        val json = providerJson.encodeToString(JsonObject.serializer(), payload)
        val bodyText = http.postJson(
            providerId = ID,
            url = "https://u.y.qq.com/cgi-bin/musicu.fcg?sign=${qqSign(json)}",
            json = json,
            headers = mapOf(
                "User-Agent" to QQMusicSessionManager.ANDROID_USER_AGENT,
                "Referer" to "https://y.qq.com/",
            ),
            kind = ProviderRequestKind.Auth,
            cacheKey = null,
        ).value
        val root = providerJson.parseToJsonElement(bodyText) as? JsonObject
            ?: throw IllegalStateException("QQ 音乐登录接口返回格式异常")
        return root.obj("req") ?: root
    }

    private fun validateLoginEnvelope(req: JsonObject): JsonObject {
        val code = req.int("code") ?: 0
        val data = req.obj("data") ?: JsonObject(emptyMap())
        if (code == 0) return data
        throw providerBusinessException(ID, code, loginErrorMessage(code, data, "QQ 音乐登录失败 (code=$code)"))
    }

    private fun loginErrorMessage(code: Int, data: JsonObject, fallback: String): String = when (code) {
        1000, 104400, 104401 -> "登录凭证已过期，请重新登录"
        20261 -> "登录参数错误"
        20271 -> "验证码错误或已失效"
        20272, 20274 -> "账号绑定异常，请先在 QQ 音乐 App 绑定手机号或社交账号"
        20277, 20278, 20450 -> "当前账号受限，请在官方客户端确认状态"
        20279 -> "登录设备数已达上限，请在 QQ 音乐 App 设备管理中移除旧设备后重试"
        104604 -> "操作过于频繁，请稍后再试"
        else -> data.string("msg").ifBlank { data.string("message") }.ifBlank { fallback }
    }

    private fun buildAndroidComm(udid: String, loginMethod: Int?, loginType: Int?): JsonObject = buildJsonObject {
        put("ct", 11)
        put("cv", 13020508)
        put("v", 13020508)
        put("chid", "10003505")
        put("tmeAppID", "qqmusic")
        put("udid", udid)
        put("OpenUDID", udid)
        put("os_ver", "14")
        if (loginMethod != null) put("tmeLoginMethod", loginMethod)
        if (loginType != null) put("tmeLoginType", loginType)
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

    private fun randomUuidLike(): String {
        val hex = "0123456789abcdef"
        fun part(n: Int) = buildString(n) { repeat(n) { append(hex[Random.nextInt(hex.length)]) } }
        return "${part(8)}-${part(4)}-${part(4)}-${part(4)}-${part(12)}"
    }

    private companion object {
        const val ID = QQMusicProviderDefinition.ID
        const val WX_APP_ID = "wx48db31d50e334801"
        const val QQ_PT_APP_ID = "716027609"
        const val QQ_DAID = "383"
        const val QQ_THIRD_AID = "100497308"

        const val WX_ERR_CONFIRMED = 405
        const val WX_ERR_WAIT_SCAN = 408
        const val WX_ERR_SCANNED = 404
        const val WX_ERR_TIMEOUT = 402
        const val WX_ERR_CANCEL = 403

        const val QQ_ERR_DONE = 0
        const val QQ_ERR_WAIT_SCAN = 66
        const val QQ_ERR_SCANNED = 67
        const val QQ_ERR_TIMEOUT = 65
        const val QQ_ERR_REFUSED = 68

        const val SMS_CODE_SENT = 0
        const val SMS_CODE_FREQUENCY = 20275
        const val SMS_CODE_CAPTCHA = 20276
        const val ERR_RATE_LIMITED = 104604

        val WX_UUID_REGEX = Regex("""uuid=(.+?)"""")
        val WX_STATUS_REGEX = Regex("""window\.wx_errcode=(\d+);window\.wx_code='([^']*)'""")
        val QQ_STATUS_REGEX = Regex("""ptuiCB\((.*?)\)""")
        val QQ_ARGS_REGEX = Regex("""'((?:\\.|[^'])*)'""")
        val QQ_SIGX_REGEX = Regex("""(?:\?|&)ptsigx=(.+?)&s_url""")
        val QQ_UIN_REGEX = Regex("""(?:\?|&)uin=(.+?)&service""")
    }
}
