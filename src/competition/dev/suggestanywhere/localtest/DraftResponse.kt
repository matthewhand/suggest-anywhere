package dev.suggestanywhere.localtest

import com.google.firebase.ai.type.JsonSchema
import dev.suggestanywhere.firebase.Origin
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

internal const val MAX_DRAFT_CODE_POINTS = 1200
internal const val MAX_LONGER_STEPS = 5
private const val MAX_LONGER_CODE_POINTS = 360
internal const val DRAFT_RESPONSE_TOKENS = 2048
private const val PREVIEW_SIZE = 96

internal fun draftResponseSchema(count: Int = 3): JsonSchema<JsonObject> {
    require(count in 1..5)
    val draft = JsonSchema.obj(
        properties = mapOf(
            "query" to JsonSchema.string(description = "Complete, distinct answer to insert verbatim, up to $MAX_DRAFT_CODE_POINTS characters."),
            "shortQuery" to JsonSchema.string(description = "Optional shorter complete wording of the same answer."),
            "longerQueries" to JsonSchema.array(items = JsonSchema.string(
                description = "One complete, slightly fuller version, up to 360 characters."),
                maxItems = MAX_LONGER_STEPS, description = "Up to five useful, progressively longer versions in order."),
        ),
        optionalProperties = listOf("shortQuery", "longerQueries"),
    )
    return JsonSchema.obj(properties = mapOf(
        "version" to JsonSchema.integer(minimum = 1.0, maximum = 1.0),
        "suggestions" to JsonSchema.array(items = draft, minItems = count, maxItems = count),
    ))
}

// Only fixed reason codes reach the keyboard. The payload and SDK exception messages stay private.
internal enum class DraftFailure {
    DECODE, VERSION, COUNT, DRAFT_MISSING, DRAFT_BLANK, DRAFT_LENGTH, DRAFT_CONTROL, DRAFT_DUPLICATE;

    fun unavailable() = SearchOutcome.Unavailable("Firebase returned invalid suggestions ($name)")
}

private fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun String.sizeInCodePoints() = codePointCount(0, length)
// Normalize for duplicate detection without altering the original text offered for insertion.
private fun String.comparisonKey() = Normalizer.normalize(this, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).filterNot { Character.getType(it) == Character.FORMAT.toInt() }
    .replace(Regex("[\\p{Z}\\s]+"), " ").trim()

private fun draftFailure(raw: String): DraftFailure? = when {
    raw.sizeInCodePoints() > MAX_DRAFT_CODE_POINTS -> DraftFailure.DRAFT_LENGTH
    raw.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } -> DraftFailure.DRAFT_CONTROL
    raw.comparisonKey().isBlank() -> DraftFailure.DRAFT_BLANK
    else -> null
}

internal fun rewriteResponseSchema(): JsonSchema<JsonObject> = JsonSchema.obj(properties = mapOf(
    "version" to JsonSchema.integer(minimum = 1.0, maximum = 1.0),
    "draft" to JsonSchema.string(description = "One complete rewritten draft, ready to insert verbatim.")
))

internal fun validRewriteDraft(value: String) = draftFailure(value) == null

internal fun JsonObject.toRewrite(): SearchOutcome {
    val version = this["version"] as? JsonPrimitive
    val draft = this["draft"].stringValue()
    return if (keys == setOf("version","draft") && version != null && !version.isString &&
        version.intOrNull == 1 && draft != null && validRewriteDraft(draft)) SearchOutcome.Rewritten(draft)
    else SearchOutcome.Unavailable("Firebase returned an invalid rewrite")
}

private fun JsonElement?.variant(canonical: String, lengths: IntRange): String {
    val raw = stringValue() ?: return canonical
    if (draftFailure(raw) != null) return canonical
    val candidate = raw.trim()
    return candidate.takeIf { it.sizeInCodePoints() in lengths && it.comparisonKey() != canonical.comparisonKey() } ?: canonical
}

private fun JsonObject.longerVariants(canonical: String): List<String> {
    val variants = mutableListOf<String>()
    var previousSize = canonical.sizeInCodePoints()
    // Punctuation or case changes alone do not add a meaningful length step.
    fun contentKey(value: String) = value.comparisonKey().filter(Char::isLetterOrDigit)
    val seen = mutableSetOf(contentKey(canonical))
    val source = this["longerQueries"] as? JsonArray
    for (item in source.orEmpty().take(MAX_LONGER_STEPS)) {
        val raw = item.stringValue() ?: continue
        if (draftFailure(raw) != null) continue
        val value = raw.trim()
        val size = value.sizeInCodePoints()
        if (size <= previousSize || size > MAX_LONGER_CODE_POINTS) continue
        val key = contentKey(value)
        if (key.isEmpty() || !seen.add(key)) continue
        variants.add(value)
        previousSize = size
    }
    if (variants.isEmpty()) {
        // Existing structured responses can contain a single extended wording.
        val legacy = this["extendedQuery"].variant(canonical, canonical.sizeInCodePoints() + 1..MAX_DRAFT_CODE_POINTS)
        if (legacy != canonical && contentKey(legacy) != contentKey(canonical)) variants.add(legacy)
    }
    return variants
}

private fun preview(text: String) = if (text.sizeInCodePoints() <= PREVIEW_SIZE) text
    else text.substring(0, text.offsetByCodePoints(0, PREVIEW_SIZE - 1)).trimEnd() + "…"

/**
 * Reject an entire batch if any base draft is unusable or duplicated. Optional length
 * variants may be omitted without invalidating a complete set of base drafts.
 */
internal fun JsonObject.toCloudCards(expectedCount: Int = 3, origin: Origin = Origin.CLOUD): SearchOutcome {
    val version = this["version"] as? JsonPrimitive
    if (version == null || version.isString || version.intOrNull != 1) return DraftFailure.VERSION.unavailable()
    val rows = this["suggestions"] as? JsonArray
    if (expectedCount !in 1..5 || rows?.size != expectedCount) return DraftFailure.COUNT.unavailable()

    val seen = mutableSetOf<String>()
    val cards = mutableListOf<SearchSuggestion>()
    for (item in rows) {
        val row = item as? JsonObject ?: return DraftFailure.DRAFT_MISSING.unavailable()
        val raw = row["query"].stringValue() ?: return DraftFailure.DRAFT_MISSING.unavailable()
        draftFailure(raw)?.let { return it.unavailable() }
        val draft = raw.trim()
        val key = draft.comparisonKey()
        if (!seen.add(key)) return DraftFailure.DRAFT_DUPLICATE.unavailable()
        val id = UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()
        val size = draft.sizeInCodePoints()
        val longer = row.longerVariants(draft)
        cards += SearchSuggestion(id, preview(draft), row["shortQuery"].variant(draft, 1 until size),
            draft, longer.firstOrNull() ?: draft, longer.drop(1))
    }
    val previewCounts = cards.groupingBy { it.teaser.comparisonKey() }.eachCount()
    return SearchOutcome.Ready(origin, cards.mapIndexed { index, card ->
        if (previewCounts.getValue(card.teaser.comparisonKey()) == 1) card else {
            // Drafts sharing a long opening get a numbered excerpt from the end. Insert always uses the full draft.
            val tailSize = minOf(PREVIEW_SIZE - 5, card.query.sizeInCodePoints())
            val tail = card.query.substring(card.query.offsetByCodePoints(card.query.length, -tailSize))
            card.copy(teaser = "${index + 1}. …$tail")
        }
    })
}
