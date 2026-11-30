package dev.cambraia.openherdr.ssh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

internal object CoreSocketPaths {
    fun candidates(home: String, uid: Long?, configured: String?): List<String> = listOfNotNull(
        configured, uid?.let { "/run/user/$it/herdr-core/default.sock" },
        "${home.trimEnd('/')}/.local/state/herdr-core/default/default.sock",
    ).distinct()

    // Core's root TOML socket setting is a path. Stop at the first table header.
    private val setting = Regex("""^\s*(?:socket|"socket"|'socket')\s*=\s*("(?:[^"\\]|\\.)*"|'[^']*')\s*(?:#.*)?$""")
    fun configSocket(config: String): String? {
        val literal = config.lineSequence().takeWhile { !it.trimStart().startsWith('[') }
            .mapNotNull { setting.matchEntire(it)?.groupValues?.get(1) }.firstOrNull() ?: return null
        val path = if (literal.startsWith('\'')) literal.drop(1).dropLast(1)
            else runCatching { Json.parseToJsonElement(literal).jsonPrimitive.content }.getOrNull()
        return path?.takeIf { it.startsWith('/') && '\u0000' !in it }
    }
}
