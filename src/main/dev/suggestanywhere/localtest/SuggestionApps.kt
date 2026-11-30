package dev.suggestanywhere.localtest

import android.content.Context
import android.content.SharedPreferences

internal enum class AppMode(val title: String) {
    ALL("All apps"), ONLY("Only selected apps"), BLOCK("Block selected apps")
}

internal class SuggestionApps(context: Context) {
    private val prefs = context.getSharedPreferences("suggestion_apps", Context.MODE_PRIVATE)
    fun mode(): AppMode {
        val saved = prefs.getString("mode", AppMode.ALL.name)
        return AppMode.entries.firstOrNull { it.name == saved } ?: AppMode.ONLY
    }
    fun selected() = prefs.getStringSet("packages", emptySet()).orEmpty().toSet()
    fun allows(owner: String): Boolean = when (mode()) {
        AppMode.ALL -> true
        AppMode.ONLY -> owner in selected()
        AppMode.BLOCK -> owner !in selected()
    }
    fun save(mode: AppMode, packages: Set<String>) =
        prefs.edit().putString("mode", mode.name).putStringSet("packages", packages.toSet()).commit()
    fun watch(listener: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.registerOnSharedPreferenceChangeListener(listener)
    fun unwatch(listener: SharedPreferences.OnSharedPreferenceChangeListener) = prefs.unregisterOnSharedPreferenceChangeListener(listener)
}
