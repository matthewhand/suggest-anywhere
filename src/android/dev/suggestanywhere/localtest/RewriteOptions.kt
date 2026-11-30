package dev.suggestanywhere.localtest

import android.content.Context
import dev.suggestanywhere.firebase.Instruction
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class RewriteOption(val id: String, val label: String, val instruction: String? = null, val enabled: Boolean = false) {
    val local get() = id == "shorter" || id == "longer"
    val custom get() = id.startsWith("custom-")
}

internal class RewriteOptions(context: Context) {
    private val prefs = context.getSharedPreferences("preview_rewrite_options", Context.MODE_PRIVATE)

    fun all(): List<RewriteOption> {
        val raw = prefs.getString("options", null) ?: return defaults
        return try { Json.decodeFromString<List<RewriteOption>>(raw) }
        catch (_: IllegalArgumentException) { defaults }
    }

    private fun store(options: List<RewriteOption>) {
        prefs.edit().putString("options", Json.encodeToString(options)).apply()
    }

    fun enable(id: String, value: Boolean) = store(all().map { if (it.id == id) it.copy(enabled = value) else it })

    fun save(id: String?, label: String, instruction: String): Boolean {
        val options = all()
        val title = label.trim()
        val prompt = Instruction.fromDraft(instruction)?.text ?: return false
        if (title.isEmpty() || title.length > LABEL_LIMIT || title.any { it.isISOControl() } ||
            reserved.any { it.equals(title, true) } ||
            options.any { it.id != id && it.label.equals(title, true) }) return false
        if (id == null) {
            store(options + RewriteOption("custom-" + UUID.randomUUID(), title, prompt, true))
        } else {
            if (options.none { it.id == id && !it.local }) return false
            store(options.map { if (it.id == id) it.copy(label = title, instruction = prompt) else it })
        }
        return true
    }

    fun remove(id: String) = store(all().filterNot { it.id == id && it.custom })

    companion object {
        const val LABEL_LIMIT = 32
        private val reserved = listOf("Back", "Insert", "Original", "Suggest", "Cancel")
        private val defaults = listOf(
            RewriteOption("shorter", "Shorter", enabled = true),
            RewriteOption("longer", "Longer", enabled = true),
            RewriteOption("funnier", "Funnier", "Make this draft funnier while keeping its meaning."),
            RewriteOption("socratic", "Socratic", "Reframe this draft as thoughtful Socratic questions."),
            RewriteOption("unusual", "Unusual", "Give this draft an unusual perspective while preserving its meaning.")
        )
    }
}
