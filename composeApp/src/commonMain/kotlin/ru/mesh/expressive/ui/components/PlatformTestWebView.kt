package ru.mesh.expressive.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier

@Stable
class PlatformTestWebViewController {
    internal var onReload: (() -> Unit)? = null

    fun reload() {
        onReload?.invoke()
    }
}

@Composable
expect fun rememberPlatformTestWebViewController(): PlatformTestWebViewController

@Composable
expect fun PlatformTestWebView(
    url: String,
    title: String,
    authToken: String,
    contingentGuid: String,
    apiSchoolUrl: String,
    apiBaseUrl: String,
    isDarkTheme: Boolean = false,
    controller: PlatformTestWebViewController,
    onProgressChanged: (Int) -> Unit,
    onLoadingChanged: (Boolean) -> Unit,
    onErrorChanged: (String?) -> Unit,
    modifier: Modifier = Modifier
)
