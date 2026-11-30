package dev.suggestanywhere.localtest

import android.content.Context

internal object SentenceSpacing {
    private fun prefs(context: Context) = context.getSharedPreferences("keyboard_writing", Context.MODE_PRIVATE)

    fun enabled(context: Context) = prefs(context).getBoolean("sentence_spacing", true)
    fun setEnabled(context: Context, value: Boolean) = prefs(context).edit().putBoolean("sentence_spacing", value).apply()

    fun join(before: CharSequence, draft: String): String {
        val first = draft.dropWhile { it in "“‘\"'(" }.firstOrNull()
        if (first == null || !(first.isUpperCase() || first.isTitleCase())) return draft
        val end = before.lastOrNull() ?: return draft
        val punctuation = before.trimEnd { it in "”’\"')]" }.lastOrNull()
        return when {
            punctuation != null && punctuation in ".!?" -> " " + draft
            end.isLetterOrDigit() -> ". " + draft
            else -> draft
        }
    }
}
