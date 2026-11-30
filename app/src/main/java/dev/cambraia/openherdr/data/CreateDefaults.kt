package dev.cambraia.openherdr.data

import android.content.SharedPreferences

/** Where each server's last new workspace went, so a two-backend server preselects it next time. */
class CreateDefaults(private val prefs: SharedPreferences) {
    operator fun get(profile: String): BackendKind? =
        prefs.getString(profile, null)?.let { name -> BackendKind.entries.firstOrNull { it.name == name } }

    operator fun set(profile: String, kind: BackendKind) {
        prefs.edit().putString(profile, kind.name).apply()
    }

    companion object {
        /** The remembered kind when it can create right now, else the first destination (Terminal before Desktop). */
        fun pick(destinations: List<BackendId>, remembered: BackendKind?): BackendId? =
            destinations.firstOrNull { it.kind == remembered } ?: destinations.firstOrNull()
    }
}
