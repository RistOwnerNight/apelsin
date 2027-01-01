package ru.mesh.expressive.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.ui.tooling.preview.Preview
import ru.mesh.expressive.data.remote.RegionConfig
import ru.mesh.expressive.data.remote.RegionRegistry
import ru.mesh.expressive.ui.components.Button
import ru.mesh.expressive.ui.components.ExpressiveIconButton
import ru.mesh.expressive.ui.components.M3CircularWavyLoader
import ru.mesh.expressive.ui.components.OutlinedButton
import ru.mesh.expressive.ui.components.TextButton
import ru.mesh.expressive.ui.platform.PlatformAuthWebView
import ru.mesh.expressive.ui.theme.*
import ru.mesh.expressive.ui.viewmodel.MeshMainViewModel

enum class AuthScreenState {
    WELCOME_LANDING, WEBVIEW_LOGIN, OAUTH_WAITING, MANUAL_TOKEN
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthScreen(
    viewModel: MeshMainViewModel,
    onAuthSuccess: () -> Unit
) {
    var screenState by rememberSaveable { mutableStateOf(AuthScreenState.WELCOME_LANDING) }
    var manualToken by remember { mutableStateOf("") }
    var showHowItWorksDialog by remember { mutableStateOf(false) }

    val isOAuthLoading by viewModel.isOAuthLoading.collectAsState()
    val oAuthError by viewModel.oAuthError.collectAsState()
    val authWebViewUrl by viewModel.authWebViewUrl.collectAsState()
    val selectedRegion = RegionRegistry.DAGESTAN
    var lastUseEsia by rememberSaveable { mutableStateOf(true) }
    val coroutineScope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose {
            viewModel.resetOAuthState()
        }
    }

    Scaffold(
        topBar = {
            if (screenState != AuthScreenState.WELCOME_LANDING || viewModel.sessionManager.isLoggedIn) {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = when (screenState) {
                                AuthScreenState.WEBVIEW_LOGIN,
                                AuthScreenState.OAUTH_WAITING -> "Вход: ${selectedRegion.shortName}"
                                AuthScreenState.MANUAL_TOKEN -> "Импорт токена"
                                else -> "Вход в дневник"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    },
                    navigationIcon = {
                        ExpressiveIconButton(tooltipText = "Назад", onClick = {
                            if (screenState != AuthScreenState.WELCOME_LANDING) {
                                viewModel.resetOAuthState()
                                screenState = AuthScreenState.WELCOME_LANDING
                            } else {
                                onAuthSuccess()
                            }
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад")
                        }
                    },
                    actions = {
                        if (screenState == AuthScreenState.WEBVIEW_LOGIN) {
                            ExpressiveIconButton(tooltipText = "Открыть в браузере", onClick = {
                                screenState = AuthScreenState.OAUTH_WAITING
                                viewModel.startOAuthLogin(useEsia = lastUseEsia)
                            }) {
                                Icon(Icons.Rounded.OpenInBrowser, contentDescription = "Открыть в браузере")
                            }
                        }
                        ExpressiveIconButton(tooltipText = "Инструкция", onClick = { showHowItWorksDialog = true }) {
                            Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = "Инструкция")
                        }
                    }
                )
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.surface)
        ) {
            AnimatedContent(
                targetState = screenState,
                transitionSpec = {
                    (fadeIn(animationSpec = spring(dampingRatio = 1f, stiffness = 1600f)) +
                        slideInHorizontally(animationSpec = spring(dampingRatio = 0.9f, stiffness = 700f)) { it / 12 }) togetherWith
                        fadeOut(animationSpec = spring(dampingRatio = 1f, stiffness = 1600f))
                },
                label = "AuthScreenStateAnimation"
            ) { targetState ->
                when (targetState) {
                    AuthScreenState.WELCOME_LANDING -> {
                        WelcomeLandingView(
                            selectedRegion = selectedRegion,
                            onLoginPrimaryClick = {
                                lastUseEsia = true
                                screenState = AuthScreenState.OAUTH_WAITING
                                viewModel.startOAuthLogin(useEsia = true)
                            },
                            onLoginKauthClick = {
                                lastUseEsia = false
                                screenState = AuthScreenState.OAUTH_WAITING
                                viewModel.startOAuthLogin(useEsia = false)
                            },
                            onContinueDemoClick = onAuthSuccess
                        )
                    }

                    AuthScreenState.WEBVIEW_LOGIN -> {
                        InAppAuthWebView(
                            url = authWebViewUrl,
                            isLoading = isOAuthLoading,
                            error = oAuthError,
                            onDeepLinkCaptured = capture@{ uri ->
                                if (screenState != AuthScreenState.WEBVIEW_LOGIN) return@capture true
                                val accepted = viewModel.handleAuthDeepLink(uri, onSuccess = onAuthSuccess)
                                if (accepted) screenState = AuthScreenState.OAUTH_WAITING
                                accepted
                            },
                            onRetry = { viewModel.prepareAuthWebViewUrl(useEsia = lastUseEsia) },
                            onOpenExternalBrowser = {
                                screenState = AuthScreenState.OAUTH_WAITING
                                viewModel.startOAuthLogin(useEsia = lastUseEsia)
                            }
                        )
                    }

                    AuthScreenState.OAUTH_WAITING -> {
                        OAuthWaitingView(
                            isLoading = isOAuthLoading,
                            error = oAuthError,
                            showInAppWebViewOption = true,
                            onRetry = { viewModel.startOAuthLogin(useEsia = lastUseEsia) },
                            onOpenInAppWebView = {
                                viewModel.resetOAuthState()
                                screenState = AuthScreenState.WEBVIEW_LOGIN
                                viewModel.prepareAuthWebViewUrl(useEsia = lastUseEsia)
                            },
                            onCancel = {
                                viewModel.resetOAuthState()
                                screenState = AuthScreenState.WELCOME_LANDING
                            }
                        )
                    }

                    AuthScreenState.MANUAL_TOKEN -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = ExpressiveCardShape,
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                )
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "Ручной ввод токена",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Вставьте JWT токен (Bearer eyJ...) или auth_token вручную.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    Spacer(modifier = Modifier.height(12.dp))

                                    OutlinedTextField(
                                        value = manualToken,
                                        onValueChange = { manualToken = it },
                                        label = { Text("Токен (Bearer / JWT)") },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        minLines = 2,
                                        maxLines = 4
                                    )

                                    Spacer(modifier = Modifier.height(12.dp))

                                    Button(
                                        onClick = {
                                            if (manualToken.isNotBlank()) {
                                                coroutineScope.launch {
                                                    viewModel.saveAuthToken(manualToken.trim())
                                                    onAuthSuccess()
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = PillShape,
                                        enabled = manualToken.isNotBlank()
                                    ) {
                                        Text("Авторизоваться")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showHowItWorksDialog) {
        AlertDialog(
            onDismissRequest = { showHowItWorksDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = "Как работает вход?",
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HowItWorksInfoItem(
                        number = "1",
                        title = "Официальный вход через ЕСИА",
                        description = "Вход происходит через официальный сервер Республики Дагестан (${selectedRegion.apiHost})."
                    )
                    HowItWorksInfoItem(
                        number = "2",
                        title = "Автоматический возврат",
                        description = "После подтверждения входа браузер автоматически возвращает вас в дневник."
                    )
                    HowItWorksInfoItem(
                        number = "3",
                        title = "0 трекеров и приватность",
                        description = "Ключ сессии сохраняется локально на вашем устройстве."
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { showHowItWorksDialog = false },
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Понятно")
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
        )
    }
}

@Composable
private fun OAuthWaitingView(
    @Suppress("UNUSED_PARAMETER") isLoading: Boolean,
    error: String?,
    showInAppWebViewOption: Boolean = false,
    onRetry: () -> Unit,
    onOpenInAppWebView: () -> Unit = {},
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = ExpressiveCardShape,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (error == null) {
                    M3CircularWavyLoader(size = 56.dp, color = MaterialTheme.colorScheme.primary)

                    Text(
                        text = "Ожидание авторизации",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )

                    Text(
                        text = "В открывшемся окне браузера выполните вход. После завершения вы автоматически вернётесь в приложение.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp)
                    )

                    Text(
                        text = "Ошибка авторизации",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )

                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        shape = PillShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.weight(0.9f)
                    ) {
                        Text("Отмена", maxLines = 1, softWrap = false)
                    }

                    Button(
                        onClick = onRetry,
                        shape = PillShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1.1f)
                    ) {
                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (error != null) "Повторить" else "Открыть снова",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (showInAppWebViewOption) {
                    TextButton(
                        onClick = onOpenInAppWebView,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (error != null) "Войти во встроенном окне" else "Не открывается? Войти во встроенном окне",
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HowItWorksInfoItem(
    number: String,
    title: String,
    description: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(24.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = number,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun WelcomeLandingView(
    selectedRegion: RegionConfig,
    onLoginPrimaryClick: () -> Unit,
    onLoginKauthClick: () -> Unit,
    onContinueDemoClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = PillShape,
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Регион",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f)
                    )
                    Text(
                        text = selectedRegion.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1
                    )
                    Text(
                        text = selectedRegion.apiHost,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f)
                    )
                }
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(M3Cookie7Shape(7))
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.School,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(46.dp)
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "Дневник МЭШ",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Республика Дагестан • без трекеров и телеметрии",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onLoginPrimaryClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = PillShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Войти через Госуслуги (ЕСИА)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            OutlinedButton(
                onClick = onLoginKauthClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = PillShape
            ) {
                Icon(Icons.Rounded.AccountCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Логин региона (${selectedRegion.shortName})",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
            }

            TextButton(
                onClick = onContinueDemoClick,
                modifier = Modifier.fillMaxWidth(),
                shape = PillShape
            ) {
                Text(
                    text = "Демо-режим",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun InAppAuthWebView(
    url: String?,
    isLoading: Boolean,
    error: String?,
    onDeepLinkCaptured: (String) -> Boolean,
    onRetry: () -> Unit,
    onOpenExternalBrowser: () -> Unit
) {
    var webViewError by remember { mutableStateOf<String?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        val displayError = error ?: webViewError
        when {
            displayError != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = displayError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = {
                        webViewError = null
                        onRetry()
                    }, shape = PillShape) {
                        Text("Повторить")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = onOpenExternalBrowser) {
                        Text("Открыть в браузере")
                    }
                }
            }

            url.isNullOrBlank() || isLoading -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    M3CircularWavyLoader(size = 56.dp, color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Подготовка страницы входа...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            else -> {
                PlatformAuthWebView(
                    url = url,
                    onDeepLinkCaptured = { uri ->
                        if (!onDeepLinkCaptured(uri)) {
                            webViewError = "Ссылка возврата не совпадает с текущей попыткой входа."
                        }
                    },
                    onError = { webViewError = it },
                    onOpenExternalBrowser = onOpenExternalBrowser
                )
            }
        }
    }
}

@Preview
@Composable
private fun AuthWelcomeDagestanPreview() {
    MeshExpressiveTheme(darkTheme = true) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            WelcomeLandingView(
                selectedRegion = RegionRegistry.DAGESTAN,
                onLoginPrimaryClick = {},
                onLoginKauthClick = {},
                onContinueDemoClick = {}
            )
        }
    }
}
