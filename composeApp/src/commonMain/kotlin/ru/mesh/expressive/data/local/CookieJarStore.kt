package ru.mesh.expressive.data.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.mesh.expressive.data.remote.RegionRegistry
import ru.mesh.expressive.data.remote.meshJson

expect suspend fun collectPlatformWebViewCookies(urls: List<String>): Map<String, String>

/**
 * Единый снимок cookie-сессии для протокольных запросов (ЦДЗ и др.).
 */
object CookieJarStore {

    private val cookieUrls = listOf(
        RegionRegistry.DAGESTAN.apiSchoolUrl,
        RegionRegistry.DAGESTAN.apiBaseUrl,
        "https://uchebnik.mos.ru"
    )

    internal fun parseAuthCookies(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            meshJson.decodeFromString<Map<String, String>>(raw)
                .filterValues { it.isNotBlank() }
        }.getOrDefault(emptyMap())
    }

    internal fun parseCookieHeader(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split(';')
            .mapNotNull { part ->
                val pair = part.trim()
                val separator = pair.indexOf('=')
                if (separator <= 0) return@mapNotNull null
                val name = pair.substring(0, separator).trim()
                val value = pair.substring(separator + 1).trim()
                if (name.isBlank() || value.isBlank()) null else name to value
            }
            .toMap()
    }

    internal fun hasQrCookieSession(jar: Map<String, String>): Boolean = jar.keys.any { key ->
        key.equals("Ltpatoken2", ignoreCase = true) ||
            key.equals("session-cookie", ignoreCase = true)
    }

    internal fun webLoginCookies(
        token: String?,
        studentPersonId: String?,
    ): Map<String, String> {
        val bearer = token
            ?.removePrefix("Bearer ")
            ?.trim()
            .orEmpty()
        if (bearer.isBlank()) return emptyMap()
        val cookies = LinkedHashMap<String, String>()
        cookies["aupd_token"] = bearer
        cookies["aupd_current_role"] = "2:1"
        studentPersonId?.trim()?.takeIf { it.isNotBlank() }?.let {
            cookies["student_person_id"] = it
        }
        return cookies
    }

    internal fun mergeWebLoginCookies(
        cookies: MutableMap<String, String>,
        token: String?,
        studentPersonId: String?,
    ) {
        webLoginCookies(token, studentPersonId).forEach { (name, value) ->
            if (name == "aupd_token") {
                cookies[name] = value
            } else if (!cookies.containsKey(name)) {
                cookies[name] = value
            }
        }
    }

    suspend fun collect(sessionManager: SessionManager): Map<String, String> =
        withContext(Dispatchers.Main) {
            val cookies = LinkedHashMap<String, String>()
            cookies.putAll(parseAuthCookies(sessionManager.authCookies))
            val urls = cookieUrls
                .map { it.trim().trimEnd('/') }
                .filter { it.startsWith("http://") || it.startsWith("https://") }
                .distinct()
            runCatching {
                cookies.putAll(collectPlatformWebViewCookies(urls))
            }
            mergeWebLoginCookies(
                cookies = cookies,
                token = sessionManager.authToken,
                studentPersonId = sessionManager.cachedProfile?.contingentGuid,
            )
            cookies
        }
}
