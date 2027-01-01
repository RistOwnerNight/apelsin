package ru.mesh.expressive.util

import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import ru.mesh.expressive.data.local.SessionManager
import ru.mesh.expressive.data.remote.RegionRegistry
import ru.mesh.expressive.data.remote.appendDiagnosticsLog
import ru.mesh.expressive.data.remote.getCurrentAppVersion
import ru.mesh.expressive.data.remote.getDeviceModelName
import ru.mesh.expressive.data.remote.getOsTypeName
import ru.mesh.expressive.data.remote.getOsVersionName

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
        val region = RegionRegistry.DAGESTAN
        val sb = StringBuilder()
        sb.appendLine("=== MESH Expressive Diagnostics ===")
        sb.appendLine("App: ${getCurrentAppVersion()}")
        sb.appendLine("Device: ${getDeviceModelName()}, ${getOsTypeName()} ${getOsVersionName()}")
        sb.appendLine("Region: rgn=${region.rgn}, name=${region.name}")
        sb.appendLine("Endpoints: school=${region.apiSchoolUrl}, base=${region.apiBaseUrl}")
        sb.appendLine("Network: bypassVpn=${sessionManager.bypassVpnForNetwork}")
        sb.appendLine(
            "Session: isLoggedIn=${sessionManager.isLoggedIn}, " +
                "authTokenLen=${sessionManager.authToken?.length ?: 0}, " +
                "profileIdLen=${sessionManager.profileId.length}, " +
                "personIdLen=${idLen(sessionManager.personId)}, " +
                "studentIdLen=${idLen(sessionManager.studentId)}"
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
