package ru.mesh.expressive.data.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private fun parseSchemeAndHost(rawUrl: String): Pair<String, String>? {
    val idx = rawUrl.indexOf("://")
    if (idx <= 0) return null
    val scheme = rawUrl.substring(0, idx).lowercase()
    if (scheme != "http" && scheme != "https") return null
    val rest = rawUrl.substring(idx + 3)
    if (rest.isBlank()) return null
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    val host = if (hostPort.startsWith('[')) {
        hostPort.substringAfter('[').substringBefore(']')
    } else {
        hostPort.substringBefore(':')
    }
    if (host.isBlank() || host.any { it.isWhitespace() }) return null
    return scheme to host
}

/**
 * Конфигурация региона (Республика Дагестан — ФГИС «Моя школа»).
 */
data class RegionConfig(
    val rgn: Int,
    val name: String,
    val shortName: String,
    val apiSchoolUrl: String,
    val apiBaseUrl: String,
    val authBaseUrl: String = apiSchoolUrl,
    val mesSubsystem: String = "familymp",
    val fosSlug: String = "fgismobile",
    val deeplinkScheme: String = "dnevnik-myschool"
) {
    fun isDrawerTabSupported(tabName: String): Boolean = when (tabName) {
        "STUDENT_CARD", "GRADEBOOK", "MEALS", "MOSKVENOK", "WORKBOOK" -> false
        else -> true
    }

    val ejApiPrefix: String
        get() = "api/ej"

    val eventCalendarPrefix: String
        get() = "api/eventcalendar"

    val aliceHostPath: String
        get() = "api/voice_helper/region/v1"

    val apiHost: String
        get() = parseSchemeAndHost(apiSchoolUrl)?.second ?: "myschool.05edu.ru"

    val portalHost: String
        get() = parseSchemeAndHost(apiBaseUrl)?.second ?: apiHost
}

object RegionRegistry {
    const val REGION_DAGESTAN = 5

    val DAGESTAN = RegionConfig(
        rgn = REGION_DAGESTAN,
        name = "Республика Дагестан",
        shortName = "Дагестан",
        apiSchoolUrl = "https://myschool.05edu.ru",
        apiBaseUrl = "https://education.05edu.ru"
    )

    val currentRegion: RegionConfig = DAGESTAN

    private val _activeRegionFlow = MutableStateFlow(DAGESTAN)
    val activeRegionFlow: StateFlow<RegionConfig> = _activeRegionFlow

    fun rewriteUrl(url: String): String {
        val targetSchool = DAGESTAN.apiSchoolUrl.trimEnd('/')
        val targetBase = DAGESTAN.apiBaseUrl.trimEnd('/')
        return when {
            url.startsWith("https://school.mos.ru") ->
                targetSchool + url.removePrefix("https://school.mos.ru")
            url.startsWith("http://school.mos.ru") ->
                targetSchool + url.removePrefix("http://school.mos.ru")
            url.startsWith("https://dnevnik.mos.ru") ->
                targetBase + url.removePrefix("https://dnevnik.mos.ru")
            url.startsWith("http://dnevnik.mos.ru") ->
                targetBase + url.removePrefix("http://dnevnik.mos.ru")
            url.startsWith("/") -> "$targetSchool$url"
            else -> url
        }
    }

    fun isKnownSchoolHost(host: String): Boolean {
        val h = host.trim().lowercase()
        if (h.isEmpty()) return false
        return h == DAGESTAN.apiHost.lowercase() ||
            h == DAGESTAN.portalHost.lowercase() ||
            h == "uchebnik.mos.ru"
    }
}
