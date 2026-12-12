package org.feeluown.mobile.feature.providerauth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

data class ProviderAuthHeaderInput(
    val authorization: String = "",
    val cookie: String = "",
)

data class ProviderAuthOAuthInput(
    val clientId: String = "",
    val clientSecret: String = "",
)

data class ProviderDeviceOAuthFlowState(
    val userCode: String,
    val verificationUrl: String,
    val verificationUrlWithCode: String,
    val statusMessage: String = "请在浏览器中完成授权",
    val browserOpened: Boolean = false,
)

enum class CoreProviderQrLoginChannel {
    WeChat,
    QQ,
}

data class CoreProviderQrCode(
    val providerId: String,
    val channel: CoreProviderQrLoginChannel,
    val identifier: String,
    val imageBytes: ByteArray,
    val mimeType: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CoreProviderQrCode) return false
        return providerId == other.providerId &&
            channel == other.channel &&
            identifier == other.identifier &&
            imageBytes.contentEquals(other.imageBytes) &&
            mimeType == other.mimeType
    }

    override fun hashCode(): Int {
        var result = providerId.hashCode()
        result = 31 * result + channel.hashCode()
        result = 31 * result + identifier.hashCode()
        result = 31 * result + imageBytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        return result
    }
}

sealed interface CoreProviderQrPollResult {
    data object Pending : CoreProviderQrPollResult
    data object Scanned : CoreProviderQrPollResult
    data class Authorized<out Auth>(val authState: Auth) : CoreProviderQrPollResult
    data object Expired : CoreProviderQrPollResult
    data object Refused : CoreProviderQrPollResult
    data class Failed(val message: String) : CoreProviderQrPollResult
}

sealed interface CoreProviderSmsSendResult {
    data object Sent : CoreProviderSmsSendResult
    data class CaptchaRequired(val securityUrl: String, val udid: String) : CoreProviderSmsSendResult
    data class RateLimited(val message: String) : CoreProviderSmsSendResult
    data class Failed(val message: String) : CoreProviderSmsSendResult
}

interface ProviderNativeLoginPort<Auth> {
    suspend fun createQrCode(providerId: String, channel: CoreProviderQrLoginChannel): CoreProviderQrCode
    suspend fun pollQrCode(providerId: String, qrCode: CoreProviderQrCode): CoreProviderQrPollResult
    suspend fun sendSmsCode(providerId: String, phoneNumber: String, countryCode: Int = 86): CoreProviderSmsSendResult
    suspend fun loginWithSmsCode(providerId: String, phoneNumber: String, code: String): Auth
}

data class CoreProviderQrLoginState(
    val providerId: String,
    val channel: CoreProviderQrLoginChannel,
    val imageBytes: ByteArray? = null,
    val mimeType: String = "",
    val statusMessage: String = "",
    val isLoading: Boolean = false,
    val isExpired: Boolean = false,
    val errorMessage: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CoreProviderQrLoginState) return false
        return providerId == other.providerId &&
            channel == other.channel &&
            ((imageBytes == null && other.imageBytes == null) ||
                (imageBytes != null && other.imageBytes != null && imageBytes.contentEquals(other.imageBytes))) &&
            mimeType == other.mimeType &&
            statusMessage == other.statusMessage &&
            isLoading == other.isLoading &&
            isExpired == other.isExpired &&
            errorMessage == other.errorMessage
    }

    override fun hashCode(): Int {
        var result = providerId.hashCode()
        result = 31 * result + channel.hashCode()
        result = 31 * result + (imageBytes?.contentHashCode() ?: 0)
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + statusMessage.hashCode()
        result = 31 * result + isLoading.hashCode()
        result = 31 * result + isExpired.hashCode()
        result = 31 * result + (errorMessage?.hashCode() ?: 0)
        return result
    }
}

data class CoreProviderSmsLoginState(
    val providerId: String,
    val phoneNumber: String = "",
    val code: String = "",
    val isSendingCode: Boolean = false,
    val isSubmitting: Boolean = false,
    val codeSent: Boolean = false,
    val pendingCaptchaUrl: String? = null,
    val pendingCaptchaUdid: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

data class ProviderAuthFeatureState<Session>(
    val sessions: Session,
    val cookieInputs: Map<String, String> = emptyMap(),
    val headerInputs: Map<String, ProviderAuthHeaderInput> = emptyMap(),
    val oauthInputs: Map<String, ProviderAuthOAuthInput> = emptyMap(),
    val oauthFlow: ProviderDeviceOAuthFlowState? = null,
    val qrLoginStates: Map<String, CoreProviderQrLoginState> = emptyMap(),
    val smsLoginStates: Map<String, CoreProviderSmsLoginState> = emptyMap(),
    val feedback: String? = null,
)

data class ProviderDeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val verificationUrlWithCode: String,
    val expiresInSeconds: Int,
    val intervalSeconds: Int,
)

data class ProviderOAuthToken(
    val accessToken: String,
    val refreshToken: String,
    val scope: String? = null,
    val expiresAtMillis: Long? = null,
)

sealed interface ProviderDeviceAuthorizationPollResult {
    data class Authorized(val token: ProviderOAuthToken) : ProviderDeviceAuthorizationPollResult
    data object Pending : ProviderDeviceAuthorizationPollResult
    data object SlowDown : ProviderDeviceAuthorizationPollResult
    data class Denied(val message: String) : ProviderDeviceAuthorizationPollResult
}

sealed interface ProviderOAuthImportResult {
    data class Credentials(val clientId: String, val clientSecret: String) : ProviderOAuthImportResult
    data class OAuthJson(val json: String) : ProviderOAuthImportResult
    data object Unknown : ProviderOAuthImportResult
}

interface ProviderAuthSessionPort<Auth, Session> {
    val state: StateFlow<Session>
    fun authState(session: Session, providerId: String): Auth?
    fun isBusy(session: Session, providerId: String): Boolean
    fun error(session: Session, providerId: String): String?
    suspend fun refresh(providerId: String, refreshUserInfo: Boolean = false): Auth
    suspend fun loginWithCookies(providerId: String, cookiesJson: String): Auth
    suspend fun loginWithHeaders(providerId: String, authorization: String, cookie: String): Auth
    suspend fun loginWithHeaderFile(providerId: String, headerFileJson: String): Auth
    suspend fun loginWithOAuth(
        providerId: String,
        accessToken: String,
        refreshToken: String,
        expiresAtMillis: Long?,
        scope: String?,
        clientId: String,
        clientSecret: String,
    ): Auth
    suspend fun loginWithOAuthJson(
        providerId: String,
        oauthJson: String,
        clientId: String,
        clientSecret: String,
    ): Auth
    suspend fun logout(providerId: String): Auth
}

interface ProviderDeviceAuthorizationPort {
    suspend fun begin(providerId: String, clientId: String, clientSecret: String): ProviderDeviceAuthorization
    suspend fun poll(
        providerId: String,
        deviceCode: String,
        clientId: String,
        clientSecret: String,
    ): ProviderDeviceAuthorizationPollResult
}

interface ProviderDeviceCodeAssistantPort {
    fun showUserCodeNotification(userCode: String)
    fun copyUserCode(userCode: String)
    fun clearUserCodeNotification()
}

fun interface ProviderOAuthImportPort {
    fun parse(json: String): ProviderOAuthImportResult
}

interface ProviderAuthFeatureOwner<Provider, Auth, Session> {
    val state: StateFlow<ProviderAuthFeatureState<Session>>
    fun authStateFor(provider: Provider): Auth
    fun isBusy(providerId: String): Boolean
    fun authError(providerId: String): String?
    fun cookieInput(providerId: String): String
    fun headerInput(providerId: String): ProviderAuthHeaderInput
    fun oauthInput(providerId: String): ProviderAuthOAuthInput
    fun onCookiesChange(providerId: String, value: String)
    fun onHeaderAuthorizationChange(providerId: String, value: String)
    fun onHeaderCookieChange(providerId: String, value: String)
    fun onOAuthClientIdChange(providerId: String, value: String)
    fun onOAuthClientSecretChange(providerId: String, value: String)
    fun loginWithCookies(providerId: String, cookiesJson: String)
    fun loginWithHeaders(providerId: String)
    fun loginWithHeaderFile(providerId: String, headerFileJson: String)
    fun startDeviceOAuthLogin()
    fun markDeviceOAuthBrowserOpened()
    fun copyDeviceOAuthUserCode()
    fun cancelDeviceOAuthLogin()
    fun loginWithOAuthJson(providerId: String, oauthJson: String)
    fun importOAuthRelatedJson(providerId: String, json: String)
    fun logout(providerId: String)
    fun refreshAll(providers: List<Provider>, refreshUserInfo: Boolean = false)
    fun dismissFeedback(feedback: String)
    fun startQrLogin(providerId: String, channel: CoreProviderQrLoginChannel) {}
    fun cancelQrLogin(providerId: String) {}
    fun onSmsPhoneChange(providerId: String, value: String) {}
    fun onSmsCodeChange(providerId: String, value: String) {}
    fun sendSmsLoginCode(providerId: String) {}
    fun onSmsCaptchaCompleted(providerId: String) {}
    fun dismissSmsCaptcha(providerId: String) {}
    fun submitSmsLoginCode(providerId: String) {}
}

fun <Provider, Auth, Session> createProviderAuthFeatureOwner(
    sessionPort: ProviderAuthSessionPort<Auth, Session>,
    deviceAuthorizationPort: ProviderDeviceAuthorizationPort,
    deviceCodeAssistant: ProviderDeviceCodeAssistantPort,
    oauthImportPort: ProviderOAuthImportPort,
    scope: CoroutineScope,
    providerId: (Provider) -> String,
    providerName: (String) -> String,
    defaultAuth: (Provider) -> Auth,
    authProviderName: (Auth) -> String,
    authIsLoggedIn: (Auth) -> Boolean,
    authUserName: (Auth) -> String?,
    deviceOAuthProviderId: String,
    onSessionChanged: () -> Unit = {},
    nativeLoginPort: ProviderNativeLoginPort<Auth>? = null,
): ProviderAuthFeatureOwner<Provider, Auth, Session> = DefaultProviderAuthFeatureOwner(
    sessionPort = sessionPort,
    deviceAuthorizationPort = deviceAuthorizationPort,
    deviceCodeAssistant = deviceCodeAssistant,
    oauthImportPort = oauthImportPort,
    scope = scope,
    providerId = providerId,
    providerName = providerName,
    defaultAuth = defaultAuth,
    authProviderName = authProviderName,
    authIsLoggedIn = authIsLoggedIn,
    authUserName = authUserName,
    deviceOAuthProviderId = deviceOAuthProviderId,
    onSessionChanged = onSessionChanged,
    nativeLoginPort = nativeLoginPort,
)

private class DefaultProviderAuthFeatureOwner<Provider, Auth, Session>(
    private val sessionPort: ProviderAuthSessionPort<Auth, Session>,
    private val deviceAuthorizationPort: ProviderDeviceAuthorizationPort,
    private val deviceCodeAssistant: ProviderDeviceCodeAssistantPort,
    private val oauthImportPort: ProviderOAuthImportPort,
    private val scope: CoroutineScope,
    private val providerId: (Provider) -> String,
    private val providerName: (String) -> String,
    private val defaultAuth: (Provider) -> Auth,
    private val authProviderName: (Auth) -> String,
    private val authIsLoggedIn: (Auth) -> Boolean,
    private val authUserName: (Auth) -> String?,
    private val deviceOAuthProviderId: String,
    private val onSessionChanged: () -> Unit,
    private val nativeLoginPort: ProviderNativeLoginPort<Auth>? = null,
) : ProviderAuthFeatureOwner<Provider, Auth, Session> {
    private val mutableState = MutableStateFlow(ProviderAuthFeatureState(sessions = sessionPort.state.value))
    override val state: StateFlow<ProviderAuthFeatureState<Session>> = mutableState.asStateFlow()
    private var deviceOAuthJob: Job? = null
    private val qrPollJobs = mutableMapOf<String, Job>()

    init {
        scope.launch {
            sessionPort.state.collect { sessions ->
                update { copy(sessions = sessions) }
            }
        }
    }

    override fun authStateFor(provider: Provider): Auth =
        sessionPort.authState(state.value.sessions, providerId(provider)) ?: defaultAuth(provider)

    override fun isBusy(providerId: String): Boolean =
        sessionPort.isBusy(state.value.sessions, providerId) ||
            (providerId == deviceOAuthProviderId && deviceOAuthJob?.isActive == true)

    override fun authError(providerId: String): String? = sessionPort.error(state.value.sessions, providerId)

    override fun cookieInput(providerId: String): String = state.value.cookieInputs[providerId].orEmpty()

    override fun headerInput(providerId: String): ProviderAuthHeaderInput =
        state.value.headerInputs[providerId] ?: ProviderAuthHeaderInput()

    override fun oauthInput(providerId: String): ProviderAuthOAuthInput =
        state.value.oauthInputs[providerId] ?: ProviderAuthOAuthInput()

    override fun onCookiesChange(providerId: String, value: String) =
        update { copy(cookieInputs = cookieInputs + (providerId to value)) }

    override fun onHeaderAuthorizationChange(providerId: String, value: String) = update {
        copy(headerInputs = headerInputs + (providerId to headerInput(providerId).copy(authorization = value)))
    }

    override fun onHeaderCookieChange(providerId: String, value: String) = update {
        copy(headerInputs = headerInputs + (providerId to headerInput(providerId).copy(cookie = value)))
    }

    override fun onOAuthClientIdChange(providerId: String, value: String) = update {
        copy(oauthInputs = oauthInputs + (providerId to oauthInput(providerId).copy(clientId = value)))
    }

    override fun onOAuthClientSecretChange(providerId: String, value: String) = update {
        copy(oauthInputs = oauthInputs + (providerId to oauthInput(providerId).copy(clientSecret = value)))
    }

    override fun loginWithCookies(providerId: String, cookiesJson: String) {
        val cookies = cookiesJson.trim()
        if (cookies.isEmpty()) return feedback("请输入 ${providerName(providerId)} cookies")
        scope.launch {
            feedback("正在登录 ${providerName(providerId)}")
            runCatching { sessionPort.loginWithCookies(providerId, cookies) }
                .onSuccess { auth ->
                    update { copy(cookieInputs = cookieInputs - providerId) }
                    feedback(loginFeedback(auth))
                    onSessionChanged()
                }
                .onFailure(::failure)
        }
    }

    override fun loginWithHeaders(providerId: String) {
        val input = headerInput(providerId)
        if (input.authorization.isBlank() || input.cookie.isBlank()) {
            return feedback("请输入 ${providerName(providerId)} Authorization 和 Cookie")
        }
        scope.launch {
            feedback("正在登录 ${providerName(providerId)}")
            runCatching {
                sessionPort.loginWithHeaders(providerId, input.authorization.trim(), input.cookie.trim())
            }.onSuccess { auth ->
                feedback(loginFeedback(auth))
                onSessionChanged()
            }.onFailure(::failure)
        }
    }

    override fun loginWithHeaderFile(providerId: String, headerFileJson: String) {
        if (headerFileJson.isBlank()) return feedback("无法读取 header JSON")
        scope.launch {
            feedback("正在登录 ${providerName(providerId)}")
            runCatching { sessionPort.loginWithHeaderFile(providerId, headerFileJson) }
                .onSuccess { auth ->
                    feedback(loginFeedback(auth))
                    onSessionChanged()
                }
                .onFailure(::failure)
        }
    }

    override fun startDeviceOAuthLogin() {
        val input = oauthInput(deviceOAuthProviderId)
        val clientId = input.clientId.trim()
        val clientSecret = input.clientSecret.trim()
        if (clientId.isEmpty() || clientSecret.isEmpty()) {
            return feedback("请输入 ${providerName(deviceOAuthProviderId)} 的 client_id 和 client_secret")
        }
        cancelDeviceOAuthLogin()
        deviceOAuthJob = scope.launch {
            feedback("正在获取授权码")
            runCatching {
                val deviceAuth = deviceAuthorizationPort.begin(deviceOAuthProviderId, clientId, clientSecret)
                update {
                    copy(
                        oauthFlow = ProviderDeviceOAuthFlowState(
                            userCode = deviceAuth.userCode,
                            verificationUrl = deviceAuth.verificationUrl,
                            verificationUrlWithCode = deviceAuth.verificationUrlWithCode,
                            statusMessage = "请在浏览器中输入下方验证码完成授权",
                        ),
                    )
                }
                deviceCodeAssistant.showUserCodeNotification(deviceAuth.userCode)
                feedback("验证码 ${deviceAuth.userCode}（已发送通知，可点击复制）")
                val token = withTimeout(deviceAuth.expiresInSeconds.coerceAtLeast(1) * 1_000L) {
                    var intervalSeconds = deviceAuth.intervalSeconds.coerceAtLeast(1)
                    while (true) {
                        delay(intervalSeconds * 1_000L)
                        when (
                            val result = deviceAuthorizationPort.poll(
                                deviceOAuthProviderId,
                                deviceAuth.deviceCode,
                                clientId,
                                clientSecret,
                            )
                        ) {
                            is ProviderDeviceAuthorizationPollResult.Authorized -> return@withTimeout result.token
                            ProviderDeviceAuthorizationPollResult.Pending -> updateOAuthStatus("等待授权中…")
                            ProviderDeviceAuthorizationPollResult.SlowDown -> {
                                intervalSeconds += 5
                                updateOAuthStatus("轮询过快，已放慢…")
                            }
                            is ProviderDeviceAuthorizationPollResult.Denied -> error(result.message)
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("unreachable")
                }
                sessionPort.loginWithOAuth(
                    providerId = deviceOAuthProviderId,
                    accessToken = token.accessToken,
                    refreshToken = token.refreshToken,
                    expiresAtMillis = token.expiresAtMillis,
                    scope = token.scope,
                    clientId = clientId,
                    clientSecret = clientSecret,
                )
            }.onSuccess { auth ->
                clearOAuthUi()
                feedback(
                    if (authIsLoggedIn(auth)) {
                        "${authProviderName(auth)} 已通过 OAuth 登录"
                    } else {
                        "${authProviderName(auth)} 未登录"
                    },
                )
                onSessionChanged()
            }.onFailure { throwable ->
                clearOAuthUi()
                when (throwable) {
                    is TimeoutCancellationException -> feedback("OAuth 授权超时，请重试")
                    is CancellationException -> feedback("已取消 OAuth 登录")
                    else -> failure(throwable)
                }
            }
            deviceOAuthJob = null
        }
    }

    override fun markDeviceOAuthBrowserOpened() = update {
        copy(oauthFlow = oauthFlow?.copy(browserOpened = true, statusMessage = "请在浏览器中输入验证码完成授权"))
    }

    override fun copyDeviceOAuthUserCode() {
        val code = state.value.oauthFlow?.userCode?.takeIf(String::isNotBlank) ?: return
        deviceCodeAssistant.copyUserCode(code)
        feedback("验证码已复制：$code")
    }

    override fun cancelDeviceOAuthLogin() {
        deviceOAuthJob?.cancel()
        deviceOAuthJob = null
        clearOAuthUi()
    }

    override fun loginWithOAuthJson(providerId: String, oauthJson: String) {
        val input = oauthInput(providerId)
        if (oauthJson.isBlank()) return feedback("无法读取 oauth.json")
        if (input.clientId.isBlank() || input.clientSecret.isBlank()) {
            return feedback("导入 oauth.json 前请填写或导入 client_id 和 client_secret")
        }
        cancelDeviceOAuthLogin()
        scope.launch {
            feedback("正在登录 ${providerName(providerId)}")
            runCatching {
                sessionPort.loginWithOAuthJson(
                    providerId,
                    oauthJson,
                    input.clientId.trim(),
                    input.clientSecret.trim(),
                )
            }.onSuccess { auth ->
                feedback(
                    if (authIsLoggedIn(auth)) {
                        "${authProviderName(auth)} 已通过 oauth.json 登录"
                    } else {
                        "${authProviderName(auth)} 未登录"
                    },
                )
                onSessionChanged()
            }.onFailure(::failure)
        }
    }

    override fun importOAuthRelatedJson(providerId: String, json: String) {
        val trimmed = json.trim()
        if (trimmed.isBlank()) return feedback("无法读取 JSON 文件")
        when (val result = oauthImportPort.parse(trimmed)) {
            is ProviderOAuthImportResult.Credentials -> {
                update {
                    copy(
                        oauthInputs = oauthInputs + (
                            providerId to ProviderAuthOAuthInput(result.clientId, result.clientSecret)
                        ),
                    )
                }
                feedback("已导入 OAuth client_id / client_secret")
            }
            is ProviderOAuthImportResult.OAuthJson -> loginWithOAuthJson(providerId, result.json)
            ProviderOAuthImportResult.Unknown -> feedback("无法识别的 OAuth JSON")
        }
    }

    override fun logout(providerId: String) {
        scope.launch {
            feedback("正在退出 ${providerName(providerId)}")
            runCatching { sessionPort.logout(providerId) }
                .onSuccess { auth ->
                    update {
                        copy(
                            cookieInputs = cookieInputs - providerId,
                            headerInputs = headerInputs - providerId,
                            oauthInputs = oauthInputs - providerId,
                        )
                    }
                    if (providerId == deviceOAuthProviderId) cancelDeviceOAuthLogin()
                    feedback("${authProviderName(auth)} 已退出登录")
                    onSessionChanged()
                }
                .onFailure(::failure)
        }
    }

    override fun refreshAll(providers: List<Provider>, refreshUserInfo: Boolean) {
        scope.launch {
            var sessionChanged = false
            providers.forEach { provider ->
                runCatching { sessionPort.refresh(providerId(provider), refreshUserInfo) }
                    .onSuccess { sessionChanged = true }
                    .onFailure(::failure)
            }
            if (sessionChanged) onSessionChanged()
        }
    }

    override fun dismissFeedback(feedback: String) {
        if (state.value.feedback == feedback) update { copy(feedback = null) }
    }

    override fun startQrLogin(providerId: String, channel: CoreProviderQrLoginChannel) {
        val port = nativeLoginPort ?: return feedback("${providerName(providerId)} 暂不支持扫码登录")
        qrPollJobs.remove(providerId)?.cancel()
        update {
            copy(
                qrLoginStates = qrLoginStates + (
                    providerId to CoreProviderQrLoginState(
                        providerId = providerId,
                        channel = channel,
                        statusMessage = "正在生成二维码...",
                        isLoading = true,
                    )
                ),
            )
        }
        val job = scope.launch {
            val qrCode = try {
                port.createQrCode(providerId, channel)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                updateQrState(providerId) {
                    copy(
                        isLoading = false,
                        errorMessage = throwable.message ?: "获取二维码失败",
                        statusMessage = "获取二维码失败",
                    )
                }
                return@launch
            }

            val channelLabel = if (channel == CoreProviderQrLoginChannel.WeChat) "微信" else "QQ"
            updateQrState(providerId) {
                copy(
                    imageBytes = qrCode.imageBytes,
                    mimeType = qrCode.mimeType,
                    isLoading = false,
                    isExpired = false,
                    errorMessage = null,
                    statusMessage = "请使用${channelLabel}扫描二维码",
                )
            }

            while (true) {
                delay(2_000L)
                val poll = try {
                    port.pollQrCode(providerId, qrCode)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (throwable: Throwable) {
                    updateQrState(providerId) {
                        copy(errorMessage = throwable.message ?: "扫码状态查询失败")
                    }
                    continue
                }
                when (poll) {
                    CoreProviderQrPollResult.Pending -> Unit
                    CoreProviderQrPollResult.Scanned -> updateQrState(providerId) {
                        copy(statusMessage = "已扫码，请在手机上确认登录")
                    }
                    is CoreProviderQrPollResult.Authorized<*> -> {
                        val refreshed = runCatching {
                            sessionPort.refresh(providerId, refreshUserInfo = true)
                        }.getOrNull()
                        update { copy(qrLoginStates = qrLoginStates - providerId) }
                        feedback(
                            if (refreshed != null) loginFeedback(refreshed)
                            else "${providerName(providerId)} 登录成功",
                        )
                        onSessionChanged()
                        return@launch
                    }
                    CoreProviderQrPollResult.Expired -> {
                        updateQrState(providerId) {
                            copy(isExpired = true, statusMessage = "二维码已过期，请刷新重试")
                        }
                        return@launch
                    }
                    CoreProviderQrPollResult.Refused -> {
                        updateQrState(providerId) {
                            copy(isExpired = true, statusMessage = "已取消登录，可刷新二维码重试")
                        }
                        return@launch
                    }
                    is CoreProviderQrPollResult.Failed -> {
                        updateQrState(providerId) {
                            copy(
                                isExpired = true,
                                errorMessage = poll.message,
                                statusMessage = poll.message,
                            )
                        }
                        return@launch
                    }
                }
            }
        }
        qrPollJobs[providerId] = job
    }

    override fun cancelQrLogin(providerId: String) {
        qrPollJobs.remove(providerId)?.cancel()
        update { copy(qrLoginStates = qrLoginStates - providerId) }
    }

    override fun onSmsPhoneChange(providerId: String, value: String) {
        val current = state.value.smsLoginStates[providerId] ?: CoreProviderSmsLoginState(providerId = providerId)
        update {
            copy(
                smsLoginStates = smsLoginStates + (
                    providerId to current.copy(phoneNumber = value, errorMessage = null)
                ),
            )
        }
    }

    override fun onSmsCodeChange(providerId: String, value: String) {
        val current = state.value.smsLoginStates[providerId] ?: CoreProviderSmsLoginState(providerId = providerId)
        update {
            copy(
                smsLoginStates = smsLoginStates + (
                    providerId to current.copy(code = value, errorMessage = null)
                ),
            )
        }
    }

    override fun sendSmsLoginCode(providerId: String) {
        val port = nativeLoginPort ?: return feedback("${providerName(providerId)} 暂不支持短信验证码登录")
        val current = state.value.smsLoginStates[providerId] ?: CoreProviderSmsLoginState(providerId = providerId)
        val phone = current.phoneNumber.trim()
        if (phone.isEmpty()) {
            updateSmsState(providerId) { copy(errorMessage = "请输入手机号") }
            return
        }
        scope.launch {
            updateSmsState(providerId) {
                copy(
                    isSendingCode = true,
                    errorMessage = null,
                    statusMessage = "正在发送验证码...",
                    pendingCaptchaUrl = null,
                    pendingCaptchaUdid = null,
                )
            }
            val result = try {
                port.sendSmsCode(providerId, phone)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                CoreProviderSmsSendResult.Failed(throwable.message ?: "发送验证码失败")
            }
            when (result) {
                CoreProviderSmsSendResult.Sent -> updateSmsState(providerId) {
                    copy(
                        isSendingCode = false,
                        codeSent = true,
                        statusMessage = "验证码已发送，请注意查收短信",
                        errorMessage = null,
                    )
                }
                is CoreProviderSmsSendResult.CaptchaRequired -> updateSmsState(providerId) {
                    copy(
                        isSendingCode = false,
                        pendingCaptchaUrl = result.securityUrl,
                        pendingCaptchaUdid = result.udid,
                        statusMessage = "需要完成安全验证后发送验证码",
                        errorMessage = null,
                    )
                }
                is CoreProviderSmsSendResult.RateLimited -> updateSmsState(providerId) {
                    copy(
                        isSendingCode = false,
                        errorMessage = result.message,
                        statusMessage = null,
                    )
                }
                is CoreProviderSmsSendResult.Failed -> updateSmsState(providerId) {
                    copy(
                        isSendingCode = false,
                        errorMessage = result.message,
                        statusMessage = null,
                    )
                }
            }
        }
    }

    override fun onSmsCaptchaCompleted(providerId: String) {
        updateSmsState(providerId) { copy(pendingCaptchaUrl = null, pendingCaptchaUdid = null) }
        sendSmsLoginCode(providerId)
    }

    override fun dismissSmsCaptcha(providerId: String) {
        updateSmsState(providerId) {
            copy(
                pendingCaptchaUrl = null,
                pendingCaptchaUdid = null,
                statusMessage = null,
            )
        }
    }

    override fun submitSmsLoginCode(providerId: String) {
        val port = nativeLoginPort ?: return feedback("${providerName(providerId)} 暂不支持短信验证码登录")
        val current = state.value.smsLoginStates[providerId] ?: CoreProviderSmsLoginState(providerId = providerId)
        val phone = current.phoneNumber.trim()
        val code = current.code.trim()
        if (phone.isEmpty()) {
            updateSmsState(providerId) { copy(errorMessage = "请输入手机号") }
            return
        }
        if (code.isEmpty()) {
            updateSmsState(providerId) { copy(errorMessage = "请输入验证码") }
            return
        }
        scope.launch {
            updateSmsState(providerId) {
                copy(isSubmitting = true, errorMessage = null, statusMessage = "正在登录...")
            }
            runCatching {
                port.loginWithSmsCode(providerId, phone, code)
                sessionPort.refresh(providerId, refreshUserInfo = true)
            }.onSuccess { auth ->
                qrPollJobs.remove(providerId)?.cancel()
                update {
                    copy(
                        smsLoginStates = smsLoginStates - providerId,
                        qrLoginStates = qrLoginStates - providerId,
                    )
                }
                feedback(loginFeedback(auth))
                onSessionChanged()
            }.onFailure { throwable ->
                updateSmsState(providerId) {
                    copy(
                        isSubmitting = false,
                        errorMessage = throwable.message ?: "验证码登录失败",
                        statusMessage = null,
                    )
                }
            }
        }
    }

    private fun updateQrState(
        providerId: String,
        block: CoreProviderQrLoginState.() -> CoreProviderQrLoginState,
    ) = update {
        val current = qrLoginStates[providerId] ?: return@update this
        copy(qrLoginStates = qrLoginStates + (providerId to current.block()))
    }

    private fun updateSmsState(
        providerId: String,
        block: CoreProviderSmsLoginState.() -> CoreProviderSmsLoginState,
    ) = update {
        val current = smsLoginStates[providerId] ?: CoreProviderSmsLoginState(providerId = providerId)
        copy(smsLoginStates = smsLoginStates + (providerId to current.block()))
    }

    private fun loginFeedback(auth: Auth): String =
        if (authIsLoggedIn(auth)) {
            "${authProviderName(auth)} 已登录：${authUserName(auth).orEmpty()}"
        } else {
            "${authProviderName(auth)} 未登录"
        }

    private fun updateOAuthStatus(message: String) = update {
        copy(oauthFlow = oauthFlow?.copy(statusMessage = message))
    }

    private fun clearOAuthUi() {
        update { copy(oauthFlow = null) }
        deviceCodeAssistant.clearUserCodeNotification()
    }

    private fun feedback(message: String) = update { copy(feedback = message) }

    private fun failure(throwable: Throwable) {
        feedback(throwable.message ?: throwable::class.simpleName.orEmpty().ifBlank { "操作失败" })
    }

    private inline fun update(block: ProviderAuthFeatureState<Session>.() -> ProviderAuthFeatureState<Session>) {
        mutableState.update { current -> current.block() }
    }
}
