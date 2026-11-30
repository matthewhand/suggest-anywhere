package dev.suggestanywhere.localtest

import com.google.firebase.ai.annotations.Generable
import com.google.firebase.ai.annotations.Guide
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

@Serializable
@Generable
data class NanoDraftRow(
    @Guide(description = "One complete and distinct ready-to-insert suggestion") val query: String,
) {
    companion object
}

/**
 * A typed schema is required by on-device generateObject. The schema models the
 * allowed count range; the response validator checks the exact requested count.
 */
@Serializable
@Generable
data class NanoDraftEnvelope(
    @Guide(description = "The schema version, always 1") val version: Int,
    @Guide(description = "Exactly the number of distinct drafts requested", minItems = 1, maxItems = 5)
    val suggestions: List<NanoDraftRow>,
) {
    companion object
}

/** Adapt Nano cards to the existing validator instead of maintaining a second set of draft rules. */
internal fun NanoDraftEnvelope.toJson() = buildJsonObject {
    put("version", version)
    putJsonArray("suggestions") { suggestions.forEach { row -> addJsonObject { put("query", row.query) } } }
}
