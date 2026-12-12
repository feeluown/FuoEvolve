package org.feeluown.mobile.provider.core

import org.feeluown.mobile.ProviderAuthState
import org.feeluown.mobile.ProviderQrCode
import org.feeluown.mobile.ProviderQrLoginChannel
import org.feeluown.mobile.ProviderQrPollResult
import org.feeluown.mobile.ProviderSmsSendResult

/** Optional provider-neutral capability for QR code login flows. */
interface ProviderQrLoginCapability {
    suspend fun createQrCode(channel: ProviderQrLoginChannel): ProviderQrCode
    suspend fun pollQrCode(qrCode: ProviderQrCode): ProviderQrPollResult
}

/** Optional provider-neutral capability for SMS verification code login flows. */
interface ProviderSmsLoginCapability {
    suspend fun sendSmsAuthCode(phoneNumber: String, countryCode: Int = 86): ProviderSmsSendResult
    suspend fun loginWithSmsCode(phoneNumber: String, code: String): ProviderAuthState
}
