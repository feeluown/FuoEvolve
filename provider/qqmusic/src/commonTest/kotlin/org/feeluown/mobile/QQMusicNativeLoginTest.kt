package org.feeluown.mobile

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.feeluown.mobile.provider.core.InMemoryProviderCredentialStore
import org.feeluown.mobile.provider.core.ProviderCredentials
import org.feeluown.mobile.provider.core.ProviderQrLoginCapability
import org.feeluown.mobile.provider.core.ProviderRuntimeDependencies
import org.feeluown.mobile.provider.core.ProviderSmsLoginCapability
import org.feeluown.mobile.provider.core.network.ProviderHttpClient
import org.feeluown.mobile.provider.qqmusic.QQMusicNativeLoginClient
import org.feeluown.mobile.provider.qqmusic.QQMusicProviderFactory
import org.feeluown.mobile.provider.qqmusic.QQMusicSessionManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class QQMusicNativeLoginTest {

    @Test
    fun weChatQrLoginPersistsFullRefreshableCredentials() = runTest {
        var pollCount = 0
        val http = ProviderHttpClient(
            HttpClient(MockEngine) {
                engine {
                    addHandler { request ->
                        when (request.url.host) {
                            "open.weixin.qq.com" -> when {
                                request.url.encodedPath == "/connect/qrconnect" -> respond(
                                    """<html><img src="/connect/qrcode/wx-uuid-123" />?uuid=wx-uuid-123"</html>""",
                                )
                                request.url.encodedPath == "/connect/qrcode/wx-uuid-123" -> respond(
                                    byteArrayOf(1, 2, 3, 4),
                                    HttpStatusCode.OK,
                                )
                                else -> error("Unexpected path: ${request.url}")
                            }
                            "lp.open.weixin.qq.com" -> {
                                pollCount += 1
                                val body = when (pollCount) {
                                    1 -> "window.wx_errcode=408;window.wx_code='';"
                                    2 -> "window.wx_errcode=404;window.wx_code='';"
                                    else -> "window.wx_errcode=405;window.wx_code='wx-auth-code-99';"
                                }
                                respond(body)
                            }
                            "u.y.qq.com" -> respond(
                                """
                                {
                                  "req": {
                                    "code": 0,
                                    "data": {
                                      "musicid": 1152921504931223608,
                                      "str_musicid": "1152921504931223608",
                                      "musickey": "W_X_MOCK_KEY",
                                      "refresh_key": "MOCK_REFRESH_KEY",
                                      "refresh_token": "MOCK_REFRESH_TOKEN",
                                      "access_token": "MOCK_ACCESS_TOKEN",
                                      "openid": "MOCK_OPENID",
                                      "unionid": "MOCK_UNIONID",
                                      "encryptUin": "MOCK_EUIN",
                                      "keyExpiresIn": 259200,
                                      "musickeyCreateTime": 1796649542
                                    }
                                  }
                                }
                                """.trimIndent(),
                            )
                            else -> error("Unexpected host: ${request.url}")
                        }
                    }
                }
            },
        )
        val credentials = InMemoryProviderCredentialStore()
        val sessionManager = QQMusicSessionManager(http, credentials)
        val client = QQMusicNativeLoginClient(
            http = http,
            sessionManager = sessionManager,
            authStateProvider = { ProviderAuthState("qqmusic", "QQ 音乐", isLoggedIn = true, userName = "WX User") },
        )

        val qr = client.createQrCode(ProviderQrLoginChannel.WeChat)
        assertEquals("wx-uuid-123", qr.identifier)
        assertEquals(4, qr.imageBytes.size)

        assertIs<ProviderQrPollResult.Pending>(client.pollQrCode(qr))
        assertIs<ProviderQrPollResult.Scanned>(client.pollQrCode(qr))
        val authorized = assertIs<ProviderQrPollResult.Authorized>(client.pollQrCode(qr))
        assertTrue(authorized.authState.isLoggedIn)

        val saved = credentials.read("qqmusic")!!
        assertEquals("W_X_MOCK_KEY", saved.cookies["musickey"])
        assertEquals("W_X_MOCK_KEY", saved.cookies["qqmusic_key"])
        assertEquals("W_X_MOCK_KEY", saved.cookies["qm_keyst"])
        assertEquals("MOCK_REFRESH_KEY", saved.cookies["refresh_key"])
        assertEquals("MOCK_REFRESH_TOKEN", saved.cookies["refresh_token"])
        assertEquals("1152921504931223608", saved.cookies["wxuin"])
        assertEquals("MOCK_EUIN", saved.cookies["encryptUin"])
        assertEquals("1", saved.cookies["loginType"])
        http.close()
    }

    @Test
    fun qqQrLoginCompletesPtloginAndOAuthExchange() = runTest {
        val http = ProviderHttpClient(
            HttpClient(MockEngine) {
                engine {
                    addHandler { request ->
                        when (request.url.host) {
                            "ssl.ptlogin2.qq.com" -> when (request.url.encodedPath) {
                                "/ptqrshow" -> respond(
                                    content = byteArrayOf(9, 8, 7),
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.SetCookie, "qrsig=mock-qrsig-value; Path=/"),
                                )
                                "/ptqrlogin" -> respond(
                                    "ptuiCB('0','0','https://ssl.ptlogin2.graph.qq.com/check_sig?pttype=1&uin=10086&service=ptqrlogin&nodirect=0&ptsigx=sigx-abc&s_url=https%3A%2F%2Fgraph.qq.com%2Foauth2.0%2Flogin_jump','0','登录成功','Tester')",
                                )
                                else -> error("Unexpected path: ${request.url}")
                            }
                            "ssl.ptlogin2.graph.qq.com" -> respond(
                                content = "",
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.SetCookie, "p_skey=mock-pskey; Path=/"),
                            )
                            "graph.qq.com" -> respond(
                                content = "",
                                status = HttpStatusCode.Found,
                                headers = headersOf(
                                    HttpHeaders.Location,
                                    "https://y.qq.com/portal/wx_redirect.html?code=QQ_OAUTH_CODE&state=state",
                                ),
                            )
                            "u.y.qq.com" -> respond(
                                """
                                {
                                  "req": {
                                    "code": 0,
                                    "data": {
                                      "musicid": 10086,
                                      "musickey": "Q_H_L_MOCK_KEY",
                                      "refresh_key": "QQ_REFRESH_KEY",
                                      "access_token": "QQ_ACCESS_TOKEN",
                                      "encryptUin": "QQ_EUIN",
                                      "keyExpiresIn": 259200
                                    }
                                  }
                                }
                                """.trimIndent(),
                            )
                            else -> error("Unexpected host: ${request.url}")
                        }
                    }
                }
            },
        )
        val credentials = InMemoryProviderCredentialStore()
        val sessionManager = QQMusicSessionManager(http, credentials)
        val client = QQMusicNativeLoginClient(
            http = http,
            sessionManager = sessionManager,
            authStateProvider = { ProviderAuthState("qqmusic", "QQ 音乐", isLoggedIn = true, userName = "QQ User") },
        )

        val qr = client.createQrCode(ProviderQrLoginChannel.QQ)
        assertEquals("mock-qrsig-value", qr.identifier)
        val result = assertIs<ProviderQrPollResult.Authorized>(client.pollQrCode(qr))
        assertTrue(result.authState.isLoggedIn)

        val saved = credentials.read("qqmusic")!!
        assertEquals("2", saved.cookies["loginType"])
        assertEquals("QQ_REFRESH_KEY", saved.cookies["refresh_key"])
        assertEquals("QQ_ACCESS_TOKEN", saved.cookies["access_token"])
        assertEquals("Q_H_L_MOCK_KEY", saved.cookies["qqmusic_key"])
        http.close()
    }

    @Test
    fun smsSendHandlesCaptchaAndLoginPersistsSession() = runTest {
        var step = 0
        val http = ProviderHttpClient(
            HttpClient(MockEngine) {
                engine {
                    addHandler { _ ->
                        step += 1
                        when (step) {
                            1 -> respond(
                                """{"req":{"code":20276,"data":{"securityURL":"https://c.y.qq.com/r/fy6U?tokenValid=18600000000"}}}""",
                            )
                            2 -> respond("""{"req":{"code":0,"data":{}}}""")
                            else -> respond(
                                """
                                {
                                  "req": {
                                    "code": 0,
                                    "data": {
                                      "musicid": 99887766,
                                      "musickey": "Q_H_SMS_KEY",
                                      "refresh_key": "SMS_REFRESH_KEY",
                                      "encryptUin": "SMS_EUIN",
                                      "keyExpiresIn": 259200
                                    }
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                    }
                }
            },
        )
        val credentials = InMemoryProviderCredentialStore()
        val sessionManager = QQMusicSessionManager(http, credentials)
        val client = QQMusicNativeLoginClient(
            http = http,
            sessionManager = sessionManager,
            authStateProvider = { ProviderAuthState("qqmusic", "QQ 音乐", isLoggedIn = true) },
        )

        val captcha = assertIs<ProviderSmsSendResult.CaptchaRequired>(
            client.sendSmsAuthCode("18600000000"),
        )
        assertTrue(captcha.securityUrl.contains("fy6U"))
        assertEquals(32, captcha.udid.length)

        assertIs<ProviderSmsSendResult.Sent>(client.sendSmsAuthCode("18600000000"))

        val auth = client.loginWithSmsCode("18600000000", "123456")
        assertTrue(auth.isLoggedIn)
        assertEquals("Q_H_SMS_KEY", credentials.read("qqmusic")?.cookies?.get("qqmusic_key"))
        http.close()
    }

    @Test
    fun sessionManagerAutoRefreshesNearExpiry() = runTest {
        val http = ProviderHttpClient(
            HttpClient(MockEngine) {
                engine {
                    addHandler { _ ->
                        respond(
                            """
                            {
                              "req": {
                                "code": 0,
                                "data": {
                                  "musicid": 1152921504931223608,
                                  "musickey": "W_X_NEW_KEY",
                                  "refresh_key": "NEW_REFRESH_KEY",
                                  "keyExpiresIn": 259200,
                                  "musickeyCreateTime": 2000000000
                                }
                              }
                            }
                            """.trimIndent(),
                        )
                    }
                }
            },
        )
        val credentials = InMemoryProviderCredentialStore()
        credentials.write(
            "qqmusic",
            ProviderCredentials(
                cookies = mapOf(
                    "musicid" to "1152921504931223608",
                    "str_musicid" to "1152921504931223608",
                    "musickey" to "W_X_OLD_KEY",
                    "qqmusic_key" to "W_X_OLD_KEY",
                    "refresh_key" to "OLD_REFRESH_KEY",
                    "refresh_token" to "OLD_REFRESH_TOKEN",
                    "openid" to "OPENID",
                    "unionid" to "UNIONID",
                    "loginType" to "1",
                    "musickeyCreateTime" to "1000",
                    "keyExpiresIn" to "259200",
                ),
            ),
        )
        val sessionManager = QQMusicSessionManager(
            http = http,
            credentials = credentials,
            nowMillis = { (1000L + 259200L - 3600L) * 1000L },
        )

        assertTrue(sessionManager.ensureFreshCredentials())
        val updated = credentials.read("qqmusic")!!
        assertEquals("W_X_NEW_KEY", updated.cookies["musickey"])
        assertEquals("W_X_NEW_KEY", updated.cookies["qqmusic_key"])
        assertEquals("NEW_REFRESH_KEY", updated.cookies["refresh_key"])
        http.close()
    }

    @Test
    fun factoryCreatedProviderExposesQrAndSmsLoginCapabilities() {
        val http = ProviderHttpClient(HttpClient(MockEngine) { engine { addHandler { error("unused") } } })
        val provider = QQMusicProviderFactory.create(
            ProviderRuntimeDependencies(http, InMemoryProviderCredentialStore()),
        )
        assertTrue(provider is ProviderQrLoginCapability)
        assertTrue(provider is ProviderSmsLoginCapability)
        http.close()
    }
}
