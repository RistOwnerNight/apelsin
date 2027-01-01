package ru.mesh.expressive.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.mesh.expressive.data.local.CookieRefresh
import ru.mesh.expressive.data.local.SessionManager
import ru.mesh.expressive.data.local.TokenUtils
import ru.mesh.expressive.util.RegionDiagnosticsLog
import kotlin.concurrent.Volatile
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
class OAuthManager(
    private val sessionManager: SessionManager,
    private val httpClient: HttpClient = createConfiguredHttpClient()
) {
    companion object {
        const val REGION_REDIRECT_URI = "dnevnik-myschool://authRegionRedirect"
        private const val RECENT_REFRESH_DEDUP_WINDOW_MS = 15_000L

        private val globalRefreshMutex = Mutex()
        @Volatile
        private var lastGlobalRefreshSuccessMs: Long = 0L
        @Volatile
        private var lastGlobalRefreshedToken: String? = null

        private val MESH_REFRESH_TERMINAL_MSGS = setOf(
            "empty_token",
            "verification_failed",
            "bad_issuer",
            "bad_audience",
            "token_expired",
            "token_revoked",
            "user_not_found"
        )

        internal fun resetGlobalRefreshState() {
            lastGlobalRefreshSuccessMs = 0L
            lastGlobalRefreshedToken = null
        }

        internal fun shouldInvalidateMeshRefreshToken(httpCode: Int, responseBody: String): Boolean {
            if (httpCode == 400 || httpCode == 401 || httpCode == 403) return true
            if (httpCode == 404) {
                val msg = runCatching {
                    meshJson.parseToJsonElement(responseBody).jsonObject["msg"]
                        ?.takeIf { it !is JsonNull }
                        ?.jsonPrimitive?.contentOrNull?.trim()
                }.getOrNull()
                return msg != null && msg in MESH_REFRESH_TERMINAL_MSGS
            }
            return false
        }

        internal fun syncAupdCookieIfPresent(sessionManager: SessionManager, newToken: String) {
            val rawCookies = sessionManager.authCookies
            if (rawCookies.isNullOrBlank()) return
            val raw = TokenUtils.normalizeRawToken(newToken)
            if (raw.isBlank()) return
            val jar = CookieRefresh.parseJar(rawCookies).toMutableMap()
            if (jar.isNotEmpty()) {
                jar["aupd_token"] = raw
                sessionManager.authCookies = CookieRefresh.jarToJson(jar)
            }
        }

        internal fun isNetworkFailure(err: Throwable?): Boolean {
            var cur: Throwable? = err
            var depth = 0
            while (cur != null && depth < 8) {
                if (cur is IOException || cur is HttpRequestTimeoutException) return true
                cur = cur.cause
                depth++
            }
            return false
        }

        suspend fun refreshMeshOrCookieSession(
            sessionManager: SessionManager,
            httpClient: HttpClient? = null,
            failedToken: String? = null,
            force: Boolean = false
        ): Result<String> = withContext(Dispatchers.IO) {
            val manager = if (httpClient != null) OAuthManager(sessionManager, httpClient) else OAuthManager(sessionManager)
            manager.refreshTokens(failedToken = failedToken, force = force)
        }

        internal fun isRedirectStateMismatch(
            savedState: String?,
            returnedState: String?
        ): Boolean = savedState.isNullOrBlank() || (!returnedState.isNullOrBlank() && savedState != returnedState)
    }

    private fun parseMeshAuthJson(json: String): Triple<String?, String?, String?> {
        return try {
            val root = meshJson.parseToJsonElement(json).jsonObject
            val nested = root["user_authentication_for_mobile_response"]?.jsonObject
            val target = nested ?: root
            val token = target["mesh_access_token"]?.jsonPrimitive?.contentOrNull
                ?: target["token"]?.jsonPrimitive?.contentOrNull
                ?: target["access_token"]?.jsonPrimitive?.contentOrNull
            val refresh = target["mesh_refresh_token"]?.jsonPrimitive?.contentOrNull
                ?: target["refreshToken"]?.jsonPrimitive?.contentOrNull
                ?: target["refresh_token"]?.jsonPrimitive?.contentOrNull
            val profileId = target["profile_id"]?.jsonPrimitive?.contentOrNull
                ?: root["profile_id"]?.jsonPrimitive?.contentOrNull
            Triple(token, refresh, profileId)
        } catch (_: Exception) {
            Triple(null, null, null)
        }
    }

    suspend fun buildAuthUrl(
        useEsia: Boolean = true,
        attemptGeneration: Long? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val region = RegionRegistry.DAGESTAN
            val state = Uuid.random().toString()
            val authType = if (useEsia) "esia" else "kauth"
            val baseUrl = region.authBaseUrl.trimEnd('/')
            val redirectParam = urlEncodeUtf8("${region.deeplinkScheme}://authRegionRedirect")
            val authUrl = "$baseUrl/v3/auth/$authType/login?redirect_url=$redirectParam&state=${urlEncodeUtf8(state)}"

            withContext(Dispatchers.Main) {
                if (attemptGeneration != null && sessionManager.oauthAttemptGeneration != attemptGeneration) {
                    throw CancellationException("OAuth attempt superseded")
                }
                sessionManager.oauthState = state
            }
            Result.success(authUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RegionDiagnosticsLog.log("OAUTH_URL", "buildAuthUrl failed: ${e::class.simpleName}: ${e.message}")
            Result.failure(e)
        }
    }

    fun ensureDesktopCallbackServer(onCallback: (String) -> Unit = {}): DesktopOAuthServerHandle? =
        ensureDesktopOAuthServer(onCallback)

    fun stopDesktopCallbackServer() {
        stopDesktopOAuthServer()
    }

    suspend fun startAuthFlow(
        useEsia: Boolean = true,
        attemptGeneration: Long? = null
    ): Result<Unit> {
        val authUrl = buildAuthUrl(useEsia, attemptGeneration).getOrElse { return Result.failure(it) }
        ensureDesktopCallbackServer()
        return openBrowserUrl(authUrl)
    }

    suspend fun handleAuthRedirect(
        uriString: String,
        attemptGeneration: Long? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val uri = ParsedUrl.parse(uriString)
            RegionDiagnosticsLog.log("OAUTH", "step=1/2 redirect received: ${uri.scheme}://${uri.host}")
            val region = RegionRegistry.DAGESTAN
            val state = uri.getQueryParameter("state")?.takeIf { it.isNotBlank() }
            val attemptState = withContext(Dispatchers.Main) {
                if (attemptGeneration != null && sessionManager.oauthAttemptGeneration != attemptGeneration) {
                    throw CancellationException("OAuth attempt superseded")
                }
                val savedState = sessionManager.oauthState?.takeIf { it.isNotBlank() }
                if (isRedirectStateMismatch(savedState, state)) {
                    null
                } else {
                    sessionManager.oauthState = null
                    savedState!!
                }
            }
            if (attemptState == null) {
                RegionDiagnosticsLog.log("OAUTH_REDIRECT", "State mismatch")
                return@withContext Result.failure(IllegalStateException("Несовпадение параметра state (CSRF защита)"))
            }

            val callbackError = uri.getQueryParameter("error")
            if (!callbackError.isNullOrBlank()) {
                val description = uri.getQueryParameter("error_description")?.takeIf { it.isNotBlank() }
                return@withContext Result.failure(
                    IllegalStateException("Ошибка авторизации: $callbackError${description?.let { " ($it)" }.orEmpty()}")
                )
            }

            val code = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() }
                ?: run {
                    RegionDiagnosticsLog.log("OAUTH_REDIRECT", "Missing 'code' param on redirect: ${uri.scheme}://${uri.host}")
                    return@withContext Result.failure(IllegalArgumentException("Параметр 'code' отсутствует в ссылке возврата"))
                }

            val tokenUrl = "${region.apiSchoolUrl.trimEnd('/')}/v3/auth/token" +
                "?code=${urlEncodeUtf8(code)}&state=${urlEncodeUtf8(attemptState)}"

            val resp = httpClient.get(tokenUrl)
            val respBody = resp.bodyAsText()
            if (!resp.status.isSuccess()) {
                RegionDiagnosticsLog.log("OAUTH_REGION", "v3/auth/token -> HTTP ${resp.status.value} ${respBody.take(160)}")
                return@withContext Result.failure(
                    IllegalStateException("Ошибка авторизации (${region.shortName}): HTTP ${resp.status.value} $respBody")
                )
            }

            val (meshToken, meshRefreshToken, meshProfileId) = parseMeshAuthJson(respBody)
            if (meshToken.isNullOrBlank()) {
                RegionDiagnosticsLog.log("OAUTH_REGION", "v3/auth/token missing token: ${respBody.take(160)}")
                return@withContext Result.failure(IllegalStateException("Сервер не вернул токен: $respBody"))
            }

            withContext(Dispatchers.Main) {
                if (attemptGeneration != null && sessionManager.oauthAttemptGeneration != attemptGeneration) {
                    throw CancellationException("OAuth attempt superseded")
                }
                resetGlobalRefreshState()
                sessionManager.clearSessionIdentity(clearProfileId = true)
                sessionManager.meshRefreshToken = meshRefreshToken?.takeIf { it.isNotBlank() }
                sessionManager.authToken = meshToken
                syncAupdCookieIfPresent(sessionManager, meshToken)
                if (!meshProfileId.isNullOrBlank()) {
                    sessionManager.profileId = meshProfileId
                }
            }
            Result.success(meshToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RegionDiagnosticsLog.log("OAUTH_ERR", "handleAuthRedirect failed: ${e::class.simpleName}: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun refreshTokens(
        failedToken: String? = null,
        force: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        globalRefreshMutex.withLock {
            try {
                val currentRaw = TokenUtils.normalizeRawToken(sessionManager.authToken)
                val failedRaw = TokenUtils.normalizeRawToken(failedToken)
                if (!force && currentRaw.length > 20 && !TokenUtils.isJwtExpired(currentRaw)) {
                    val rotatedByPeer = failedRaw.isNotEmpty() && currentRaw != failedRaw
                    val refreshedRecently = lastGlobalRefreshedToken == currentRaw &&
                        (failedRaw.isEmpty() || failedRaw != currentRaw) &&
                        (Clock.System.now().toEpochMilliseconds() - lastGlobalRefreshSuccessMs) < RECENT_REFRESH_DEDUP_WINDOW_MS
                    if (rotatedByPeer || refreshedRecently) {
                        return@withLock Result.success(currentRaw)
                    }
                }

                val region = RegionRegistry.DAGESTAN
                val refreshUrl = "${region.apiSchoolUrl.trimEnd('/')}/v3/token/refresh"
                var lastNetworkError: Throwable? = null

                val meshRefresh = sessionManager.meshRefreshToken
                if (!meshRefresh.isNullOrBlank()) {
                    try {
                        val response = httpClient.submitForm(
                            url = refreshUrl,
                            formParameters = parameters {
                                append("refresh_token", meshRefresh)
                            }
                        )
                        val body = response.bodyAsText()
                        if (response.status.isSuccess()) {
                            val (parsedToken, parsedRefresh, _) = parseMeshAuthJson(body)
                            if (!parsedToken.isNullOrBlank()) {
                                val clean = TokenUtils.normalizeRawToken(parsedToken)
                                sessionManager.authToken = clean
                                if (!parsedRefresh.isNullOrBlank()) {
                                    sessionManager.meshRefreshToken = parsedRefresh
                                }
                                syncAupdCookieIfPresent(sessionManager, clean)
                                lastGlobalRefreshSuccessMs = Clock.System.now().toEpochMilliseconds()
                                lastGlobalRefreshedToken = clean
                                return@withLock Result.success(clean)
                            }
                        } else {
                            RegionDiagnosticsLog.log(
                                "TOKEN_REFRESH",
                                "v3/token/refresh -> HTTP ${response.status.value} ${body.take(160)}"
                            )
                            if (shouldInvalidateMeshRefreshToken(response.status.value, body)) {
                                sessionManager.meshRefreshToken = null
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (isNetworkFailure(e)) {
                            lastNetworkError = e
                            RegionDiagnosticsLog.log(
                                "TOKEN_REFRESH",
                                "v3/token/refresh IO error: ${e::class.simpleName}: ${e.message}"
                            )
                        } else {
                            throw e
                        }
                    }
                }

                if (lastNetworkError != null) {
                    return@withLock Result.failure(lastNetworkError)
                }
                Result.failure(IllegalStateException("Не удалось обновить токен в фоне"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}
