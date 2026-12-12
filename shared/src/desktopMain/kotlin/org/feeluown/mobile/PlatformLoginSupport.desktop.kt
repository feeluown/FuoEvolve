package org.feeluown.mobile

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

internal actual fun decodeQrImageBitmap(bytes: ByteArray): ImageBitmap? {
    if (bytes.isEmpty()) return null
    return runCatching {
        Image.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()
}

internal actual fun preferredLoginModes(modes: List<ProviderLoginMode>): List<ProviderLoginMode> =
    modes.sortedBy { mode ->
        when (mode) {
            ProviderLoginMode.QrCode -> 0
            ProviderLoginMode.Sms -> 1
            ProviderLoginMode.WebView -> 2
            ProviderLoginMode.Cookie -> 3
            ProviderLoginMode.Headers -> 4
            ProviderLoginMode.OAuth -> 5
        }
    }
