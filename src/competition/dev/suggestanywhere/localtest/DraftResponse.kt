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

internal fun draftResponseSchema(count: Int = 3, pair: RewritePair? = null): JsonSchema<JsonObject> {
    require(count in 1..5)
    val lengthPair = pair == RewritePair.LENGTH
    val moreLonger = JsonSchema.array(items = JsonSchema.string(
        description = "One complete and strictly fuller version than the previous, up to 360 characters."),
        maxItems = MAX_LONGER_STEPS - 1,
        description = "Up to four complete, progressively longer versions after secondVariant, in order.")
    val draft = JsonSchema.obj(
        properties = if (pair != null) mapOf(
            "query" to JsonSchema.string(description = "Complete draft ready for insertion."),
            "firstVariant" to JsonSchema.string(description = "Complete variant following direction 1."),
            "secondVariant" to JsonSchema.string(description = "Complete variant following direction 2."),
        ) + (if (lengthPair) mapOf("longerQueries" to moreLonger) else emptyMap()) else mapOf(
            "query" to JsonSchema.string(description = "Complete, distinct answer to insert verbatim, up to $MAX_DRAFT_CODE_POINTS characters."),
            "shortQuery" to JsonSchema.string(description = "Optional shorter complete wording of the same answer."),
            "longerQueries" to JsonSchema.array(items = JsonSchema.string(
                description = "One complete, slightly fuller version, up to 360 characters."),
                maxItems = MAX_LONGER_STEPS, description = "Up to five useful, progressively longer versions in order."),
        ),
        optionalProperties = when {
            lengthPair -> listOf("longerQueries")
            pair != null -> emptyList()
            else -> listOf("shortQuery", "longerQueries")
        },
    )
    return JsonSchema.obj(properties = mapOf(
        "version" to JsonSchema.integer(minimum = 1.0, maximum = 1.0),
        "suggestions" to JsonSchema.array(items = draft, minItems = count, maxItems = count),
    ))
}

// Only fixed reason codes reach the keyboard. The payload and SDK exception messages stay private.
internal enum class DraftFailure {
    DECODE, VERSION, COUNT, DRAFT_MISSING, DRAFT_BLANK, DRAFT_LENGTH, DRAFT_CONTROL, DRAFT_DUPLICATE, VARIANTS;

    fun unavailable() = SearchOutcome.Unavailable("Firebase returned invalid suggestions ($name)")
}

private fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun String.sizeInCodePoints() = codePointCount(0, length)
// Normalize for duplicate detection without altering the original text offered for insertion.
private fun String.comparisonKey() = Normalizer.normalize(this, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).filterNot { Character.getType(it) == Character.FORMAT.toInt() }
    .replace(Regex("[\\p{Z}\\s]+"), " ").trim()

// Ignore cosmetic end marks, not punctuation inside facts such as “1-2” or “2.5”.
private fun String.rewriteKey() = comparisonKey().trimEnd('.', '!', '?', '…', ' ').ifEmpty { comparisonKey() }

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

private fun JsonObject.longerVariants(canonical: String, first: String? = null, shorter: String? = null): List<String> {
    val variants = mutableListOf<String>()
    if (first != null) variants.add(first)
    var previousSize = (first ?: canonical).sizeInCodePoints()
    // Punctuation or case changes alone do not add a meaningful length step.
    fun contentKey(value: String) = value.comparisonKey().filter(Char::isLetterOrDigit)
    val seen = mutableSetOf(contentKey(canonical))
    first?.let { seen.add(contentKey(it)) }
    shorter?.let { seen.add(contentKey(it)) }
    val source = this["longerQueries"] as? JsonArray
    for (item in source.orEmpty().take(MAX_LONGER_STEPS)) {
        if (variants.size >= MAX_LONGER_STEPS) break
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
 * tiers may be omitted without invalidating a complete set of base drafts. Paired
 * replies require both variant fields; explicit rewrites keep unique, valid base drafts
 * and omit redundant variants without spending another request.
 */
internal fun JsonObject.toCloudCards(expectedCount: Int = 3, origin: Origin = Origin.CLOUD, pair: RewritePair? = null, explicitRewrite: Boolean = false): SearchOutcome {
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
        val duplicate = !seen.add(if (explicitRewrite) draft.rewriteKey() else key)
        if (duplicate && !explicitRewrite) return DraftFailure.DRAFT_DUPLICATE.unavailable()
        val id = UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()
        if (pair != null) {
            val lengthPair = pair == RewritePair.LENGTH
            val required = setOf("query", "firstVariant", "secondVariant")
            if ((if (lengthPair) row.keys - "longerQueries" else row.keys) != required)
                return DraftFailure.VARIANTS.unavailable()
            val a = row["firstVariant"].stringValue()?.takeIf { draftFailure(it) == null }?.trim()
                ?: return DraftFailure.VARIANTS.unavailable()
            val b = row["secondVariant"].stringValue()?.takeIf { draftFailure(it) == null }?.trim()
                ?: return DraftFailure.VARIANTS.unavailable()
            if (explicitRewrite) {
                // Validate the entire row before skipping it, even if its base draft was already offered.
                val optional = row["longerQueries"]
                if (optional != null && (optional !is JsonArray || optional.size >= MAX_LONGER_STEPS ||
                        optional.any { item -> item.stringValue()?.let { draftFailure(it) == null } != true }))
                    return DraftFailure.VARIANTS.unavailable()
                if (duplicate) continue
                val length = draft.sizeInCodePoints()
                val variantKeys = mutableSetOf(draft.rewriteKey())
                val first = a.takeIf { (!lengthPair || it.sizeInCodePoints() < length) && variantKeys.add(it.rewriteKey()) }
                val second = b.takeIf { (!lengthPair || it.sizeInCodePoints() > length) && variantKeys.add(it.rewriteKey()) }
                if (lengthPair) {
                    val longer = row.longerVariants(draft, second, first)
                    cards += SearchSuggestion(id, preview(draft), first ?: draft, draft, longer.firstOrNull() ?: draft,
                        longer.drop(1), pair, first, longer.firstOrNull())
                } else cards += SearchSuggestion(id, preview(draft), draft, draft, draft,
                    pair = pair, firstVariant = first, secondVariant = second)
                continue
            }
            if (setOf(key, a.comparisonKey(), b.comparisonKey()).size != 3) return DraftFailure.VARIANTS.unavailable()
            if (lengthPair) {
                val size = draft.sizeInCodePoints()
                // The first cached variant on either side must enable its direction immediately.
                if (a.sizeInCodePoints() >= size || b.sizeInCodePoints() <= size)
                    return DraftFailure.VARIANTS.unavailable()
                val longer = row.longerVariants(draft, b)
                cards += SearchSuggestion(id, preview(draft), a, draft, b, longer.drop(1), pair, a, b)
            } else {
                cards += SearchSuggestion(id, preview(draft), draft, draft, draft, pair = pair, firstVariant = a, secondVariant = b)
            }
            continue
        }
        val size = draft.sizeInCodePoints()
        if (duplicate) continue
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
