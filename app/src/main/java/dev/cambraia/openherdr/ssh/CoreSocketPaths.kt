package dev.cambraia.openherdr.ssh

internal object CoreSocketPaths {
    fun candidates(home: String, uid: Long?, configured: String?): List<String> =
        if (configured != null) listOf(configured) else listOfNotNull(
            uid?.let { "/run/user/$it/herdr-core/default.sock" },
            "${home.trimEnd('/')}/.local/state/herdr-core/default/default.sock",
        )
}
