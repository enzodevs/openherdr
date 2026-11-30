package dev.cambraia.openherdr.ssh

import org.tomlj.Toml

internal object CoreSocketPaths {
    fun candidates(home: String, uid: Long?, configured: String?): List<String> =
        if (configured != null) listOf(configured) else listOfNotNull(
            uid?.let { "/run/user/$it/herdr-core/default.sock" },
            "${home.trimEnd('/')}/.local/state/herdr-core/default/default.sock",
        )

    fun configSocket(config: String): String? {
        val table = Toml.parse(config)
        require(!table.hasErrors()) { "Invalid herdr-core config.toml: ${table.errors().first()}" }
        val value = table.get("socket") ?: return null
        require(value is String && value.startsWith('/') && '\u0000' !in value) {
            "The socket in herdr-core config.toml must be an absolute path"
        }
        return value
    }
}
