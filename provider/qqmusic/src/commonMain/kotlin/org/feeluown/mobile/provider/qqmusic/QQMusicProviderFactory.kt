package org.feeluown.mobile.provider.qqmusic

import org.feeluown.mobile.provider.core.CapabilityDelegatingProvider
import org.feeluown.mobile.provider.core.KotlinMusicProvider
import org.feeluown.mobile.provider.core.KotlinProviderFactory
import org.feeluown.mobile.provider.core.ProviderQrLoginCapability
import org.feeluown.mobile.provider.core.ProviderRuntimeDependencies
import org.feeluown.mobile.provider.core.ProviderSmsLoginCapability

/** Compile-time plugin entry for the QQ Music provider module. */
object QQMusicProviderFactory : KotlinProviderFactory {
    override val providerId: String = "qqmusic"
    override val info = QQMusicProviderDefinition.info

    override fun create(dependencies: ProviderRuntimeDependencies): KotlinMusicProvider {
        val base = QQMusicProvider(
            http = dependencies.http,
            credentials = dependencies.credentials,
        )
        val content = QQMusicContentProvider(
            http = dependencies.http,
            credentials = dependencies.credentials,
            delegate = base,
        )
        val composite = QQMusicCompositeProvider(
            dependencies = dependencies,
            content = content,
        )
        val discovery = QQMusicComprehensiveSearchProvider(
            delegate = composite,
            http = dependencies.http,
            credentials = dependencies.credentials,
        )
        val delegated = CapabilityDelegatingProvider(
            base = base,
            presentation = composite,
            account = composite,
            discovery = discovery,
            content = composite,
            library = composite,
            playback = base,
        )
        return QQMusicApplicationProvider(
            provider = delegated,
            qrLogin = composite,
            smsLogin = composite,
        )
    }
}

private class QQMusicApplicationProvider(
    private val provider: KotlinMusicProvider,
    private val qrLogin: ProviderQrLoginCapability,
    private val smsLogin: ProviderSmsLoginCapability,
) : KotlinMusicProvider by provider,
    ProviderQrLoginCapability by qrLogin,
    ProviderSmsLoginCapability by smsLogin
