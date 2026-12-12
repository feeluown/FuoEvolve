package org.feeluown.mobile

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap

internal expect fun decodeQrImageBitmap(bytes: ByteArray): ImageBitmap?

internal expect fun preferredLoginModes(modes: List<ProviderLoginMode>): List<ProviderLoginMode>

typealias SmsCaptchaVerificationHandler = (
    securityUrl: String,
    udid: String,
    onVerified: () -> Unit,
    onCancelled: () -> Unit,
) -> Unit

val LocalSmsCaptchaVerificationHandler = staticCompositionLocalOf<SmsCaptchaVerificationHandler?> { null }
