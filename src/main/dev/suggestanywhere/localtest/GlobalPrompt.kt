package dev.suggestanywhere.localtest

import android.content.Context
import android.content.SharedPreferences
import dev.suggestanywhere.firebase.Instruction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

internal class GlobalPrompt(private val storage: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("suggestion_prompt", Context.MODE_PRIVATE))

    fun customInstruction(): String? = storage.getString(KEY, null)?.let(::validated)

    fun advancedTemplate(): String? = storage.getString(ADVANCED, null)?.takeIf(::validTemplate)

    fun saveAdvanced(template: String?): Boolean {
        val edit = storage.edit()
        if (template == null) { edit.remove(ADVANCED).apply(); return true }
        val value = template.trim()
        if (!validTemplate(value)) return false
        edit.putString(ADVANCED, value).apply()
        return true
    }

    fun requestInstruction(count: Int, screenAttached: Boolean, source: String, pair: RewritePair, steering: String?): String {
        val preference = listOfNotNull(customInstruction() ?: Instruction.Default.text,
            steering?.let(::validated)).joinToString("\nRequest-specific preference: ")
        val template = advancedTemplate() ?: return preference
        val values = mapOf("count" to count.toString(), "steering" to preference,
            "screenAttached" to if (screenAttached) "yes" else "no", "contextSource" to source,
            "firstLabel" to pair.first.label, "firstInstruction" to pair.first.instruction,
            "secondLabel" to pair.second.label, "secondInstruction" to pair.second.instruction)
        return placeholder.replace(template) { values.getValue(it.groupValues[1]) }
    }

    private fun validTemplate(value: String) = value.isNotBlank() && value.length <= 2000 &&
        value.none { it.isISOControl() && it != '\n' && it != '\t' } &&
        placeholder.findAll(value).all { it.groupValues[1] in templateKeys } &&
        placeholder.replace(value, "").none { it == '{' || it == '}' }

    fun recents(): List<String> {
        // A prior version persisted only the explicitly saved custom instruction.
        val raw = storage.getString(HISTORY, null) ?: return listOfNotNull(customInstruction())
        val entries = try { Json.parseToJsonElement(raw) as? JsonArray } catch (_: IllegalArgumentException) { null }
        return entries.orEmpty().mapNotNull { entry ->
            (entry as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::validated)
        }.distinct().take(LIMIT)
    }

    fun save(draft: String): Boolean {
        val value = validated(draft) ?: return false
        val history = recents()
        val edit = storage.edit()
        if (value == Instruction.Default.text) edit.remove(KEY)
        else edit.putString(KEY, value)
        val next = if (value == Instruction.Default.text) history else (listOf(value) + history).distinct().take(LIMIT)
        edit.putString(HISTORY, JsonArray(next.map(::JsonPrimitive)).toString()).apply()
        return true
    }

    fun rememberRecording(value: String) {
        val transcript = validated(value) ?: return
        val recent = (listOf(transcript) + recents()).distinct().take(LIMIT)
        storage.edit().putString(HISTORY, JsonArray(recent.map(::JsonPrimitive)).toString()).apply()
    }

    fun selectRecent(value: String): Boolean {
        if (value !in recents()) return false
        storage.edit().apply { if (value == Instruction.Default.text) remove(KEY) else putString(KEY,value) }.apply()
        return true
    }

    fun clearHistory() = storage.edit().putString(HISTORY, "[]").apply()

    private fun validated(text: String) = Instruction.fromDraft(text)?.text

    companion object {
        internal const val DEFAULT_ADVANCED = "Generate {count} drafts. Steering: {steering}\n" +
            "Context: {contextSource}; screen attached: {screenAttached}.\n" +
            "Pair: {firstLabel} ({firstInstruction}) / {secondLabel} ({secondInstruction})."
        private val placeholder = Regex("\\{([A-Za-z]+)\\}")
        private val templateKeys = setOf("count","steering","screenAttached","contextSource",
            "firstLabel","firstInstruction","secondLabel","secondInstruction")
        private const val ADVANCED = "advanced_template"
        const val KEY = "instruction"
        const val HISTORY = "saved_history"
        const val LIMIT = 6
    }
}
