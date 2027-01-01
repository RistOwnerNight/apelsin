package ru.mesh.expressive.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.webkit.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView

@Composable
actual fun rememberPlatformTestWebViewController(): PlatformTestWebViewController {
    return remember { PlatformTestWebViewController() }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun PlatformTestWebView(
    url: String,
    title: String,
    authToken: String,
    contingentGuid: String,
    apiSchoolUrl: String,
    apiBaseUrl: String,
    isDarkTheme: Boolean,
    controller: PlatformTestWebViewController,
    onProgressChanged: (Int) -> Unit,
    onLoadingChanged: (Boolean) -> Unit,
    onErrorChanged: (String?) -> Unit,
    modifier: Modifier
) {
    val isDarkThemeState = rememberUpdatedState(isDarkTheme)
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(webViewRef, controller) {
        controller.onReload = {
            onErrorChanged(null)
            webViewRef?.reload()
        }
        onDispose {
            controller.onReload = null
        }
    }

    LaunchedEffect(isDarkTheme, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.setBackgroundColor(
            if (isDarkTheme) android.graphics.Color.parseColor("#121318")
            else android.graphics.Color.WHITE
        )
        applyWebViewDarkMode(wv, isDarkTheme)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (isDarkTheme) Color(0xFF121318) else Color.White)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                    setBackgroundColor(
                        if (isDarkThemeState.value) android.graphics.Color.parseColor("#121318")
                        else android.graphics.Color.WHITE
                    )
                    applyWebViewDarkMode(this, isDarkThemeState.value)
                    layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT
                    )

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        loadWithOverviewMode = true
                        useWideViewPort = true
                        allowFileAccess = false
                        allowContentAccess = false
                        setSupportMultipleWindows(true)
                        javaScriptCanOpenWindowsAutomatically = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        userAgentString = settings.userAgentString
                            .replace("; wv", "")
                            .replace("wv)", ")")
                    }

                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    cookieManager.setAcceptThirdPartyCookies(this, true)

                    val cookieOps = mutableListOf<Pair<String, String>>()
                    if (authToken.isNotBlank()) {
                        val rolePair = "2:1"
                        val targetOrigin = Uri.parse(url).let { u ->
                            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}" else null
                        }
                        val cookieTargets = listOfNotNull(
                            targetOrigin,
                            apiSchoolUrl,
                            apiBaseUrl,
                            "https://school.mos.ru",
                            "https://uchebnik.mos.ru"
                        ).distinct()
                        val cookieList = buildList {
                            add("aupd_token=$authToken")
                            add("aupd_current_role=$rolePair")
                            if (contingentGuid.isNotBlank()) {
                                add("student_person_id=$contingentGuid")
                            }
                        }
                        cookieTargets.forEach { targetUrlStr ->
                            val targetHost = Uri.parse(targetUrlStr).host.orEmpty().lowercase()
                            val cookieDomain = listOf(
                                "mos.ru",
                                "05edu.ru"
                            ).firstOrNull { root ->
                                targetHost == root || targetHost.endsWith(".$root")
                            }?.let { ".$it" }
                            val domainAttr = if (cookieDomain != null) "Domain=$cookieDomain; " else ""
                            cookieOps.add(targetUrlStr to "auth_token=; Path=/; Max-Age=0")
                            cookieOps.add(targetUrlStr to "token=; Path=/; Max-Age=0")
                            if (domainAttr.isNotEmpty()) {
                                cookieOps.add(targetUrlStr to "auth_token=; ${domainAttr}Path=/; Max-Age=0")
                                cookieOps.add(targetUrlStr to "token=; ${domainAttr}Path=/; Max-Age=0")
                            }
                            cookieList.forEach { cookie ->
                                cookieOps.add(targetUrlStr to "$cookie; ${domainAttr}Path=/; Secure")
                            }
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val reqUri = request?.url ?: return false
                            val scheme = reqUri.scheme.orEmpty().lowercase()
                            if (scheme != "http" && scheme != "https") {
                                return try {
                                    val intent = Intent(Intent.ACTION_VIEW, reqUri).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    ctx.startActivity(intent)
                                    true
                                } catch (_: Exception) {
                                    true
                                }
                            }
                            return false
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            onLoadingChanged(true)
                            onErrorChanged(null)
                            view?.let { applyWebViewDarkMode(it, isDarkThemeState.value) }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            onLoadingChanged(false)
                            view?.let { applyWebViewDarkMode(it, isDarkThemeState.value) }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?
                        ) {
                            val status = errorResponse?.statusCode ?: 0
                            if (status >= 400) {
                                Log.w("CDZ_WEBVIEW", "HTTP $status on ${request?.url?.host.orEmpty()}${request?.url?.encodedPath.orEmpty()}")
                                if (request?.isForMainFrame == true) {
                                    onLoadingChanged(false)
                                    onErrorChanged("Сервер МЭШ вернул HTTP $status для ${request.url.host ?: "страницы"}")
                                }
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                onLoadingChanged(false)
                                val desc = error?.description?.toString().orEmpty()
                                onErrorChanged(
                                    when {
                                        desc.contains("ERR_ACCESS_DENIED", ignoreCase = true) ||
                                            desc.contains("ERR_TIMED_OUT", ignoreCase = true) ||
                                            desc.contains("ERR_CONNECTION", ignoreCase = true) ->
                                            "Нет доступа к ${request.url.host ?: "серверу МЭШ"} ($desc). Если включён VPN или блокировщик сети, добавьте приложение в исключения и повторите попытку."
                                        desc.isNotBlank() ->
                                            "Не удалось открыть страницу: $desc"
                                        else ->
                                            "Не удалось открыть страницу (код ${error?.errorCode ?: -1})"
                                    }
                                )
                            }
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            onProgressChanged(newProgress)
                            if (newProgress >= 100) onLoadingChanged(false)
                        }

                        override fun onCreateWindow(
                            view: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: android.os.Message?
                        ): Boolean {
                            val mainView = view ?: return false
                            val hitExtra = mainView.hitTestResult.extra
                            if (!hitExtra.isNullOrBlank() &&
                                (hitExtra.startsWith("http://") || hitExtra.startsWith("https://"))
                            ) {
                                mainView.loadUrl(hitExtra)
                                return false
                            }
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            val tempWebView = WebView(mainView.context)
                            var handled = false
                            val forwardToMain: (String?) -> Unit = { newUrl ->
                                if (!handled && !newUrl.isNullOrBlank() && newUrl != "about:blank") {
                                    handled = true
                                    mainView.post { mainView.loadUrl(newUrl) }
                                    tempWebView.post { tempWebView.destroy() }
                                }
                            }
                            tempWebView.webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    wv: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    forwardToMain(request?.url?.toString())
                                    return true
                                }

                                override fun onPageStarted(
                                    wv: WebView?,
                                    url: String?,
                                    favicon: Bitmap?
                                ) {
                                    forwardToMain(url)
                                }
                            }
                            transport.webView = tempWebView
                            resultMsg.sendToTarget()
                            return true
                        }
                    }

                    if (cookieOps.isEmpty()) {
                        loadUrl(url)
                    } else {
                        var remaining = cookieOps.size
                        var started = false
                        val triggerLoad = {
                            if (!started) {
                                started = true
                                cookieManager.flush()
                                loadUrl(url)
                            }
                        }
                        cookieOps.forEach { (u, c) ->
                            cookieManager.setCookie(u, c) {
                                remaining -= 1
                                if (remaining <= 0) {
                                    triggerLoad()
                                }
                            }
                        }
                    }
                }
            }
        )
    }
}

@Suppress("DEPRECATION")
private fun applyWebViewDarkMode(webView: WebView, enabled: Boolean) {
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
            webView.settings.isAlgorithmicDarkeningAllowed = enabled
            webView.evaluateJavascript(buildCdzDarkThemeJs(false), null)
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
            webView.settings.forceDark = if (enabled) {
                WebSettings.FORCE_DARK_ON
            } else {
                WebSettings.FORCE_DARK_OFF
            }
            webView.evaluateJavascript(buildCdzDarkThemeJs(false), null)
        }
        else -> {
            webView.evaluateJavascript(buildCdzDarkThemeJs(enabled), null)
        }
    }
}

private fun buildCdzDarkThemeJs(enabled: Boolean): String {
    if (!enabled) {
        return """
            (function() {
                var el = document.getElementById('mesh-expressive-dark-theme');
                if (el && el.parentNode) el.parentNode.removeChild(el);
                if (document.documentElement) {
                    document.documentElement.style.colorScheme = '';
                }
            })();
        """.trimIndent()
    }
    return """
        (function() {
            var styleId = 'mesh-expressive-dark-theme';
            var css = [
                'html {',
                '  filter: invert(0.92) hue-rotate(180deg) !important;',
                '  background-color: #eceef2 !important;',
                '  color-scheme: dark !important;',
                '}',
                'img:not([src*=".svg"]):not(.katex img):not(.math img),',
                'picture, video, canvas, iframe,',
                '[style*="background-image"]:not(.katex *):not(.mjx-container *) {',
                '  filter: invert(1) hue-rotate(180deg) !important;',
                '}'
            ].join('\n');
            var el = document.getElementById(styleId);
            if (!el) {
                el = document.createElement('style');
                el.id = styleId;
                el.type = 'text/css';
                (document.head || document.documentElement).appendChild(el);
            }
            if (el.textContent !== css) {
                el.textContent = css;
            }
        })();
    """.trimIndent()
}
