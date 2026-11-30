package dev.suggestanywhere.firebase

import com.google.gson.Gson

internal object Prompts {
    private val gson = Gson()

    val generationRules = """
        Produce three alternative drafts or an empty list if the context provides nothing to draft.
        Use version 1, distinct IDs, a single-line preview up to 96 characters per draft, and a full body
        up to 1200 characters. Use editor text as context and the saved instruction as a drafting preference.
        Produce text for review only. Do not perform actions, select destinations or use tools.
    """.trimIndent()

    val revisionRules = """
        Revise the selected draft according to the revision instruction. Return version 1 and the full
        revised text, up to 1200 characters. Produce text for review only. Do not perform actions,
        select destinations or use tools.
    """.trimIndent()

    fun encode(request: Request): String = when (request) {
        is Request.Generate -> gson.toJson(mapOf(
            "beforeCursor" to request.editor.beforeCursor,
            "afterCursor" to request.editor.afterCursor,
            "suggestionInstruction" to request.instruction.text,
        ))
        is Request.Revise -> gson.toJson(mapOf(
            "draft" to request.draft,
            "revisionInstruction" to request.instruction.text,
        ))
    }
}
