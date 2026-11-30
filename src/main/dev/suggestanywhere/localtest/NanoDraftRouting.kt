package dev.suggestanywhere.localtest

import dev.suggestanywhere.firebase.Origin

/**
 * Accept a complete local batch or request cloud once if the caller still permits it.
 * A foreground/lifecycle change invalidates both a fallback and any result for the old request.
 */
internal suspend fun draftLocalFirst(
    count: Int,
    allowCloud: () -> Boolean,
    stillCurrent: () -> Boolean,
    device: suspend () -> SearchOutcome,
    cloud: suspend () -> SearchOutcome,
): SearchOutcome {
    require(count in 1..5)
    val cancelled = SearchOutcome.Unavailable("Request closed")
    if (!stillCurrent()) return cancelled
    val local = device()
    if (!stillCurrent()) return cancelled
    if (local.isComplete(Origin.ON_DEVICE, count)) return local
    if (!allowCloud()) return local as? SearchOutcome.Unavailable
        ?: SearchOutcome.Unavailable("Gemini Nano returned no usable suggestions")
    val result = cloud()
    if (!stillCurrent()) return cancelled
    return if (result.isComplete(Origin.CLOUD, count) || result is SearchOutcome.Quota ||
        result is SearchOutcome.Unavailable) result else SearchOutcome.Unavailable("Cloud returned no usable suggestions")
}

// This is a final routing guard; provider-specific parsing performs stricter validation.
private fun SearchOutcome.isComplete(origin: Origin, count: Int): Boolean =
    this is SearchOutcome.Ready && this.origin == origin && suggestions.size == count &&
        suggestions.all { it.query.isNotBlank() } &&
        suggestions.map { it.query.trim().lowercase() }.toSet().size == count
