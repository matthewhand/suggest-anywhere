package dev.suggestanywhere.localtest

import android.content.Context
import android.content.SharedPreferences
import dev.suggestanywhere.firebase.Instruction
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class RewriteOption(val id: String, val label: String, val instruction: String? = null, val enabled: Boolean = false) {
    val local get() = id == "shorter" || id == "longer"
    val custom get() = id.startsWith("custom-")
}

@Serializable
internal data class RewriteDirection(val label: String, val instruction: String)

@Serializable
internal data class RewritePair(val id: String, val first: RewriteDirection, val second: RewriteDirection) {
    companion object {
        val LENGTH = RewritePair("length", RewriteDirection("Shorter", "Make this draft distinctly shorter. Preserve its essential meaning."),
            RewriteDirection("Longer", "Make this draft distinctly longer with useful details supported by the context."))
        val TONE = RewritePair("tone", RewriteDirection("Formal", "Use precise and professional wording. Preserve the meaning and facts."),
            RewriteDirection("Casual", "Use friendly, conversational wording. Preserve the meaning and facts."))
    }
}

internal class RewriteOptions(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("preview_rewrite_options", Context.MODE_PRIVATE))

    fun pairs(): List<RewritePair> {
        val raw = prefs.getString("pairs", null) ?: return pairDefaults
        return try {
            Json.decodeFromString<List<RewritePair>>(raw).takeIf { rows ->
                rows.size in 1..MAX_PAIRS && rows.map { it.id }.distinct().size == rows.size &&
                    rows.all { validDirection(it.first) && validDirection(it.second) &&
                        !it.first.label.equals(it.second.label, true) }
            } ?: pairDefaults
        } catch (_: IllegalArgumentException) { pairDefaults }
    }

    fun activePair(): RewritePair = pairs().let { rows ->
        rows.firstOrNull { it.id == prefs.getString("active_pair", null) } ?: rows.first()
    }

    fun selectPair(id: String) {
        if (pairs().any { it.id == id }) prefs.edit().putString("active_pair", id).apply()
    }

    fun savePair(id: String?, first: RewriteDirection, second: RewriteDirection): Boolean {
        fun cleaned(direction: RewriteDirection) = RewriteDirection(direction.label.trim(),
            Instruction.fromDraft(direction.instruction)?.text.orEmpty())
        val a = cleaned(first)
        val b = cleaned(second)
        val rows = pairs()
        if (!validDirection(a) || !validDirection(b) || a.label.equals(b.label, true)) return false
        if (id != null && rows.none { it.id == id } || id == null && rows.size >= MAX_PAIRS) return false
        val pair = RewritePair(id ?: UUID.randomUUID().toString(), a, b)
        val next = if (id == null) rows + pair else rows.map { if (it.id == id) pair else it }
        prefs.edit().putString("pairs", Json.encodeToString(next)).apply()
        return true
    }

    fun removePair(id: String): Boolean {
        val rows = pairs()
        if (rows.size <= 1 || rows.none { it.id == id }) return false
        val next = rows.filterNot { it.id == id }
        val active = activePair().id
        prefs.edit().putString("pairs", Json.encodeToString(next))
            .putString("active_pair", if (active == id) next.first().id else active).apply()
        return true
    }

    private fun validDirection(direction: RewriteDirection) =
        direction.label.isNotBlank() && direction.label.length <= LABEL_LIMIT &&
            direction.label.none { it.isISOControl() || it == '\u2028' || it == '\u2029' } &&
            reserved.none { it.equals(direction.label, true) } &&
            Instruction.fromDraft(direction.instruction)?.text == direction.instruction

    // Kept for reading preferences from earlier releases; pair UI does not use legacy flags.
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
        const val MAX_PAIRS = 8
        private val pairDefaults = listOf(RewritePair.LENGTH, RewritePair.TONE)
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
