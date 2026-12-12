package org.feeluown.mobile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun AppRoot(
    appViewModel: FuoAppViewModel,
    uiGraph: AppUiGraph,
    platform: AppPlatformBindings,
    windowContentWrapper: @Composable (@Composable () -> Unit) -> Unit = { content -> content() },
) {
    val appUiState by appViewModel.uiState.collectAsStateWithLifecycle()

    DisposableEffect(appViewModel) {
        val token = installPlaylistMigrationNotificationNavigator { request ->
            appViewModel.openPlaylistMigrationTask(request.taskId, request.target)
        }
        onDispose { uninstallPlaylistMigrationNotificationNavigator(token) }
    }

    FuoTheme(
        themeMode = appUiState.themeMode,
        themeColorScheme = appUiState.themeColorScheme,
        themePaletteStyle = appUiState.themePaletteStyle,
        themeColorSpec = appUiState.themeColorSpec,
    ) {
        CompositionLocalProvider(
            LocalSmsCaptchaVerificationHandler provides platform.onOpenSmsCaptchaVerification,
        ) {
            windowContentWrapper {
            when {
                !appUiState.isInitialized -> AppInitializationLoadingScreen()
                !appUiState.onboardingCompleted -> {
                    val onboarding = requireNotNull(uiGraph.onboarding) {
                        "Onboarding feature owner is not installed"
                    }
                    OnboardingFeatureScreen(
                        onboarding = onboarding,
                        providerCatalog = uiGraph.providerCatalog,
                        providerAuth = uiGraph.providerAuth,
                        onOpenProviderWebLogin = platform.onOpenProviderWebLogin,
                        onLogoutProvider = platform.onLogoutProvider,
                        onImportYtmusicHeaderFile = platform.onImportYtmusicHeaderFile,
                        onImportYtmusicOAuthFile = platform.onImportYtmusicOAuthFile,
                        onStartYtmusicOAuth = platform.onStartYtmusicOAuth,
                    )
                }
                else -> AppShell(
                    appViewModel = appViewModel,
                    uiGraph = uiGraph,
                    appUiState = appUiState,
                    platform = platform,
                )
            }
            }
        }
    }
}
