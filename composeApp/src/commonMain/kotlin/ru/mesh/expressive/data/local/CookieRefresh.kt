package ru.mesh.expressive.data.local

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.mesh.expressive.data.remote.meshJson

/**
 * Утилиты сериализации cookie-jar для сессии и ЦДЗ.
 */
object CookieRefresh {

    internal fun defaultCookies(roleCookie: String = ""): List<Pair<String, String>> {
        val defaultRole = roleCookie.takeIf { it.isNotBlank() } ?: "2:2"
        return listOf(
            "auth_flag" to "main",
            "subsystem_id" to "2",
            "aupd_current_role" to defaultRole
        )
    }

    internal fun cookieHeader(
        jar: Map<String, String>,
        roleCookie: String = ""
    ): String {
        val all = LinkedHashMap(jar)
        defaultCookies(roleCookie = roleCookie).forEach { (key, value) ->
            if (!all.containsKey(key)) all[key] = value
        }
        return all.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal fun hasRefreshableSessionCookies(jar: Map<String, String>): Boolean {
        if (jar.isEmpty()) return false
        return !jar["aupd_token"].isNullOrBlank() ||
            !jar["Ltpatoken2"].isNullOrBlank() ||
            !jar["session-cookie"].isNullOrBlank()
    }

    fun parseJar(raw: String?): Map<String, String> {
        val text = raw?.trim().orEmpty()
        if (text.isBlank()) return emptyMap()
        if (text.startsWith("[")) {
            return runCatching {
                val array = meshJson.parseToJsonElement(text) as? JsonArray ?: return emptyMap()
                buildMap {
                    for (el in array) {
                        val item = el as? JsonObject ?: continue
                        val name = item["name"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.trim().orEmpty()
                        val value = item["value"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.trim().orEmpty()
                        if (name.isNotEmpty() && value.isNotEmpty()) put(name, value)
                    }
                }
            }.getOrDefault(emptyMap())
        }
        if (text.startsWith("{")) {
            return runCatching {
                val obj = meshJson.parseToJsonElement(text) as? JsonObject ?: return emptyMap()
                buildMap {
                    for ((key, v) in obj) {
                        val value = (v as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim().orEmpty()
                        if (key.isNotBlank() && value.isNotEmpty()) put(key, value)
                    }
                }
            }.getOrDefault(emptyMap())
        }
        return text.split(';').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val name = part.substring(0, idx).trim()
            val value = part.substring(idx + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) name to value else null
        }.toMap()
    }

    fun jarToJson(jar: Map<String, String>): String {
        val obj = buildJsonObject {
            jar.forEach { (key, value) -> put(key, JsonPrimitive(value)) }
        }
        return obj.toString()
    }
}
