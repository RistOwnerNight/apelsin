package ru.mesh.expressive.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.mesh.expressive.ui.theme.LocalIsDarkTheme
import ru.mesh.expressive.ui.viewmodel.MeshMainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestExecutionWebViewDialog(viewModel: MeshMainViewModel) {
    val activeUrl by viewModel.activeTestExecutionUrl.collectAsState()
    val activeTitle by viewModel.activeTestExecutionTitle.collectAsState()
    val profile by viewModel.studentProfile.collectAsState()
    val uriHandler = LocalUriHandler.current
    val isAppDark = LocalIsDarkTheme.current

    if (activeUrl != null) {
        val targetUrl = activeUrl!!
        var progress by remember { mutableIntStateOf(0) }
        var isPageLoading by remember { mutableStateOf(true) }
        var isCdzDarkTheme by remember(targetUrl, isAppDark) { mutableStateOf(isAppDark) }
        var loadErrorText by remember(targetUrl) { mutableStateOf<String?>(null) }
        val controller = rememberPlatformTestWebViewController()

        val token = viewModel.sessionManager.authToken?.replace("Bearer ", "")?.trim() ?: ""
        val contingentGuid = profile.contingentGuid.trim()
        val activeRegion = viewModel.sessionManager.getActiveRegion()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            PlatformBackHandler {
                viewModel.closeTestExecution()
            }
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                text = activeTitle ?: "Выполнение задания",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        navigationIcon = {
                            ExpressiveIconButton(
                                tooltipText = "Закрыть",
                                onClick = { viewModel.closeTestExecution() }
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
                            }
                        },
                        actions = {
                            ExpressiveIconButton(
                                tooltipText = if (isCdzDarkTheme) "Светлая тема ЦДЗ" else "Тёмная тема ЦДЗ",
                                onClick = { isCdzDarkTheme = !isCdzDarkTheme }
                            ) {
                                Icon(
                                    imageVector = if (isCdzDarkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                    contentDescription = if (isCdzDarkTheme) "Светлая тема ЦДЗ" else "Тёмная тема ЦДЗ"
                                )
                            }
                            ExpressiveIconButton(
                                tooltipText = "Обновить",
                                onClick = {
                                    if (!viewModel.refreshTestExecution()) {
                                        controller.reload()
                                    }
                                }
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Обновить")
                            }
                            ExpressiveIconButton(
                                tooltipText = "В браузере",
                                onClick = { runCatching { uriHandler.openUri(targetUrl) } }
                            ) {
                                Icon(Icons.Rounded.OpenInBrowser, contentDescription = "В браузере")
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    )
                }
            ) { paddingValues ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                ) {
                    PlatformTestWebView(
                        url = targetUrl,
                        title = activeTitle.orEmpty(),
                        authToken = token,
                        contingentGuid = contingentGuid,
                        apiSchoolUrl = activeRegion.apiSchoolUrl,
                        apiBaseUrl = activeRegion.apiBaseUrl,
                        isDarkTheme = isCdzDarkTheme,
                        controller = controller,
                        onProgressChanged = { progress = it },
                        onLoadingChanged = { isPageLoading = it },
                        onErrorChanged = { loadErrorText = it },
                        modifier = Modifier.fillMaxSize()
                    )

                    if (isPageLoading && progress in 0..99) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .height(3.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (!loadErrorText.isNullOrBlank()) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(16.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = loadErrorText!!,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
