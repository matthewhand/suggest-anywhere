package dev.suggestanywhere.firebase

import java.util.concurrent.CancellationException

enum class EditorAccess { ELIGIBLE, NO_EDITOR, PASSWORD, NO_PERSONALIZED_LEARNING, SENSITIVE, UNSUPPORTED }
enum class Refusal { NO_EDITOR, PASSWORD, NO_PERSONALIZED_LEARNING, SENSITIVE, UNSUPPORTED, EMPTY_EDITOR, REVISION_NOT_SUBMITTED, INVALID_REVISION }
enum class Origin { ON_DEVICE, FICTIONAL, CLOUD, UNKNOWN }

data class Draft(val id: String, val preview: String, val body: String)

class EditorText private constructor(val beforeCursor: String, val afterCursor: String) {
    companion object {
        const val MAX_PER_SIDE = 512

        fun bounded(before: CharSequence?, after: CharSequence?): EditorText {
            val prefix = before?.takeLast(MAX_PER_SIDE)?.toString().orEmpty()
            val suffix = after?.take(MAX_PER_SIDE)?.toString().orEmpty()
            val left = if (prefix.firstOrNull()?.isLowSurrogate() == true) prefix.drop(1) else prefix
            val right = if (suffix.lastOrNull()?.isHighSurrogate() == true) suffix.dropLast(1) else suffix
            return EditorText(left, right)
        }
    }
}

class Instruction private constructor(val text: String) {
    companion object {
        val Default = Instruction("Suggest ways to continue this thread")
        fun fromDraft(draft: String): Instruction? =
            draft.trim().takeIf { it.length in 1..500 }?.let(::Instruction)
    }
}

sealed interface Request {
    class Generate(val editor: EditorText, val instruction: Instruction) : Request
    class Revise(val draft: String, val instruction: Instruction) : Request
}

sealed interface Payload {
    val version: Int
    data class Drafts(override val version: Int, val drafts: List<Draft>) : Payload
    data class Revision(override val version: Int, val body: String) : Payload
}

sealed interface ProviderReply {
    data class Value(val origin: Origin, val payload: Payload) : ProviderReply
    data class Empty(val origin: Origin) : ProviderReply
    data object Unavailable : ProviderReply
    data object Invalid : ProviderReply
    data object Failed : ProviderReply
}

interface Provider {
    suspend fun ready(request: Operation): Boolean
    suspend fun complete(request: Request): ProviderReply
}

enum class Operation { GENERATE, REVISE }
enum class RevisionAction { PREVIEW_ONLY, SUBMITTED }

sealed interface Outcome<out T> {
    data class Ready<T>(val origin: Origin, val value: T) : Outcome<T>
    data class Refused(val reason: Refusal) : Outcome<Nothing>
    data class Empty(val origin: Origin) : Outcome<Nothing>
    data class Unavailable(val expectedOrigin: Origin) : Outcome<Nothing>
    data object InvalidResponse : Outcome<Nothing>
    data object Failed : Outcome<Nothing>
}

class SuggestAnywhereAdapter private constructor(
    private val provider: Provider?,
    private val expectedOrigin: Origin,
) {
    suspend fun generate(
        access: EditorAccess,
        instruction: Instruction = Instruction.Default,
        readEditor: () -> EditorText?,
    ): Outcome<List<Draft>> {
        access.refusal()?.let { return Outcome.Refused(it) }
        return safely {
            val port = provider ?: return@safely Outcome.Unavailable(expectedOrigin)
            if (!port.ready(Operation.GENERATE)) return@safely Outcome.Unavailable(expectedOrigin)
            val editor = readEditor()
            if (editor == null || (editor.beforeCursor.isBlank() && editor.afterCursor.isBlank())) {
                return@safely Outcome.Refused(Refusal.EMPTY_EDITOR)
            }
            accept(port.complete(Request.Generate(editor, instruction)), ::validateDrafts)
        }
    }

    suspend fun revise(
        access: EditorAccess,
        action: RevisionAction,
        editedDraft: String,
        instruction: Instruction?,
    ): Outcome<String> {
        access.refusal()?.let { return Outcome.Refused(it) }
        if (action != RevisionAction.SUBMITTED) return Outcome.Refused(Refusal.REVISION_NOT_SUBMITTED)
        if (instruction == null || !validBody(editedDraft)) return Outcome.Refused(Refusal.INVALID_REVISION)
        return safely {
            val port = provider ?: return@safely Outcome.Unavailable(expectedOrigin)
            if (!port.ready(Operation.REVISE)) return@safely Outcome.Unavailable(expectedOrigin)
            accept(port.complete(Request.Revise(editedDraft, instruction)), ::validateRevision)
        }
    }

    private fun <T> accept(reply: ProviderReply, validate: (Payload) -> Outcome<T>): Outcome<T> =
        when (reply) {
            is ProviderReply.Value -> {
                if (reply.origin != expectedOrigin || reply.payload.version != 1) Outcome.InvalidResponse
                else validate(reply.payload)
            }
            is ProviderReply.Empty ->
                if (reply.origin == expectedOrigin) Outcome.Empty(expectedOrigin) else Outcome.InvalidResponse
            ProviderReply.Unavailable -> Outcome.Unavailable(expectedOrigin)
            ProviderReply.Invalid -> Outcome.InvalidResponse
            ProviderReply.Failed -> Outcome.Failed
        }

    private fun validateDrafts(payload: Payload): Outcome<List<Draft>> {
        if (payload !is Payload.Drafts) return Outcome.InvalidResponse
        if (payload.drafts.isEmpty()) return Outcome.Empty(expectedOrigin)
        if (payload.drafts.size != 3) return Outcome.InvalidResponse
        val drafts = payload.drafts.toList()
        val ids = mutableSetOf<String>()
        for (draft in drafts) {
            if (draft.id.isBlank() || draft.id.length > 64 || !ids.add(draft.id) ||
                draft.preview.isBlank() || draft.preview.length > 96 ||
                draft.preview.any { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' } ||
                !validBody(draft.body)
            ) return Outcome.InvalidResponse
        }
        return Outcome.Ready(expectedOrigin, drafts)
    }

    private fun validateRevision(payload: Payload): Outcome<String> =
        if (payload is Payload.Revision && validBody(payload.body)) Outcome.Ready(expectedOrigin, payload.body)
        else Outcome.InvalidResponse

    private fun validBody(body: String): Boolean = body.isNotBlank() && body.length <= 1_200

    private suspend fun <T> safely(work: suspend () -> Outcome<T>): Outcome<T> =
        try {
            work()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Outcome.Failed
        }

    companion object {
        fun local(provider: Provider? = null) = SuggestAnywhereAdapter(provider, Origin.ON_DEVICE)
        fun fictional(provider: Provider) = SuggestAnywhereAdapter(provider, Origin.FICTIONAL)
    }
}

private fun EditorAccess.refusal(): Refusal? = when (this) {
    EditorAccess.ELIGIBLE -> null
    EditorAccess.NO_EDITOR -> Refusal.NO_EDITOR
    EditorAccess.PASSWORD -> Refusal.PASSWORD
    EditorAccess.NO_PERSONALIZED_LEARNING -> Refusal.NO_PERSONALIZED_LEARNING
    EditorAccess.SENSITIVE -> Refusal.SENSITIVE
    EditorAccess.UNSUPPORTED -> Refusal.UNSUPPORTED
}
