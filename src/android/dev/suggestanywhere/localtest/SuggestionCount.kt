package dev.suggestanywhere.localtest

import android.content.Context

internal class SuggestionCount(context: Context) {
    private val prefs = context.getSharedPreferences("suggestion_count",Context.MODE_PRIVATE)
    fun read(): Int = prefs.getInt("count",3).takeIf { it in 1..5 } ?: 3
    fun save(value: Int) { require(value in 1..5); prefs.edit().putInt("count",value).apply() }
}
