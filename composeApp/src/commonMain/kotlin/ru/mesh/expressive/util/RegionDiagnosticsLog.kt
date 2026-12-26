package ru.mesh.expressive.util

import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import ru.mesh.expressive.data.local.SessionManager
import ru.mesh.expressive.data.remote.RegionRegistry
import ru.mesh.expressive.data.remote.appendDiagnosticsLog
import ru.mesh.expressive.data.remote.getCurrentAppVersion
import ru.mesh.expressive.data.remote.getDeviceModelName
import ru.mesh.expressive.data.remote.getOsTypeName
import ru.mesh.expressive.data.remote.getOsVersionName
import ru.mesh.expressive.data.remote.meshJson
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

object RegionDiagnosticsLog {
    private const val MAX_ENTRIES = 120
    private val entries = ArrayDeque<String>(MAX_ENTRIES)

    fun log(tag: String, message: String) {
        val dt = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        val hh = dt.hour.toString().padStart(2, '0')
        val mm = dt.minute.toString().padStart(2, '0')
        val ss = dt.second.toString().padStart(2, '0')
        val ms = (dt.nanosecond / 1_000_000).toString().padStart(3, '0')
        val line = "[$hh:$mm:$ss.$ms][$tag] $message"
        if (entries.size >= MAX_ENTRIES) {
            entries.removeFirst()
        }
        entries.addLast(line)
        appendDiagnosticsLog(line)
    }

    fun clear() {
        entries.clear()
    }

    fun dump(sessionManager: SessionManager): String {
        val region = RegionRegistry.currentRegion
        val sb = StringBuilder()
        sb.appendLine("=== MESH Expressive Diagnostics ===")
        sb.appendLine("App: ${getCurrentAppVersion()}")
        sb.appendLine("Device: ${getDeviceModelName()}, ${getOsTypeName()} ${getOsVersionName()}")
        val regionLabel = if (region.shortName.isNotBlank() && region.shortName != region.name) {
            "${region.name} (${region.shortName})"
        } else {
            region.name
        }
        sb.appendLine("Region: rgn=${region.rgn}, name=$regionLabel")
        sb.appendLine("Endpoints: school=${region.apiSchoolUrl}, base=${region.apiBaseUrl}, epgu=${region.isGosuslugiProvider}")
        sb.appendLine("Network: bypassVpn=${sessionManager.bypassVpnForNetwork}")
        val epguClaims = buildEpguJwtSummary(sessionManager.epguAccessToken)
        sb.appendLine(
            "Session: isLoggedIn=${sessionManager.isLoggedIn}, " +
                "authTokenLen=${sessionManager.authToken?.length ?: 0}, " +
                "profileIdLen=${sessionManager.profileId.length}, " +
                "personIdLen=${idLen(sessionManager.personId)}, " +
                "studentIdLen=${idLen(sessionManager.studentId)}, " +
                "epguSessionLen=${sessionManager.epguSessionId?.length ?: 0}, " +
                "epguAccessLen=${sessionManager.epguAccessToken?.length ?: 0}, " +
                "epguUserIdLen=${sessionManager.epguUserId?.length ?: 0}, " +
                "epguStudentIdLen=${sessionManager.epguStudentId?.length ?: 0}" +
                epguClaims
        )
        sb.appendLine("--- Logs (${entries.size}) ---")
        if (entries.isEmpty()) {
            sb.appendLine("(no errors recorded yet)")
        } else {
            entries.forEach { sb.appendLine(it) }
        }
        return redactFio(sb.toString(), sessionManager)
    }

    private fun idLen(id: Long): Int = if (id > 0L) id.toString().length else 0

    @OptIn(ExperimentalEncodingApi::class)
    private fun buildEpguJwtSummary(token: String?): String {
        val raw = token?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return try {
            val parts = raw.split(".")
            if (parts.size < 2) return ", epguJwt=invalid"
            val payloadBytes = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
                .decode(parts[1].trimEnd('='))
            val obj = meshJson.parseToJsonElement(payloadBytes.decodeToString()).jsonObject
            val tr = obj["urn:esia:sbj_is_tr"]?.jsonPrimitive?.contentOrNull
                ?: obj["trusted"]?.jsonPrimitive?.contentOrNull
                ?: "?"
            val scopeLen = obj["scope"]?.jsonPrimitive?.contentOrNull?.length ?: 0
            val expSec = obj["exp"]?.jsonPrimitive?.longOrNull
            val expState = if (expSec == null) {
                "?"
            } else if (Clock.System.now().toEpochMilliseconds() / 1000L >= expSec) {
                "exp"
            } else {
                "ok"
            }
            ", epguTr=$tr, epguScopeLen=$scopeLen, epguJwtExp=$expState"
        } catch (_: Exception) {
            ", epguJwt=unreadable"
        }
    }

    private fun redactFio(text: String, sessionManager: SessionManager): String {
        var result = text
        val profile = sessionManager.cachedProfile
        if (profile != null) {
            listOf(profile.lastName, profile.firstName, profile.middleName)
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()
                .forEach { part ->
                    result = result.replace(part, "[ФИО скрыто]", ignoreCase = true)
                }
        }
        result = result.replace(
            Regex("""("(?:student_)?(?:first|last|middle)_?[Nn]ame"\s*:\s*")[^"]*(")"""),
            "$1[ФИО скрыто]$2"
        )
        return result
    }
}
