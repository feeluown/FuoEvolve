package org.feeluown.mobile

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal actual fun decodeQrImageBitmap(bytes: ByteArray): ImageBitmap? {
    if (bytes.isEmpty()) return null
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

internal actual fun preferredLoginModes(modes: List<ProviderLoginMode>): List<ProviderLoginMode> =
    modes.sortedBy { mode ->
        when (mode) {
            ProviderLoginMode.Sms -> 0
            ProviderLoginMode.QrCode -> 1
            ProviderLoginMode.WebView -> 2
            ProviderLoginMode.Cookie -> 3
            ProviderLoginMode.Headers -> 4
            ProviderLoginMode.OAuth -> 5
        }
    }
