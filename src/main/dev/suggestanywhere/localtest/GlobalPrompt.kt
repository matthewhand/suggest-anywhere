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

    private companion object {
        const val KEY = "instruction"
        const val HISTORY = "saved_history"
        const val LIMIT = 6
    }
}
