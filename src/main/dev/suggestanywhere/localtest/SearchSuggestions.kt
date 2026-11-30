package dev.suggestanywhere.localtest

import dev.suggestanywhere.firebase.Origin

internal data class SearchSuggestion(
    val id: String,
    val teaser: String,
    val shortQuery: String,
    val query: String,
    val extendedQuery: String,
    val additionalLonger: List<String> = emptyList(),
    val pair: RewritePair? = null,
    val firstVariant: String? = null,
    val secondVariant: String? = null,
) {
    val shortestIndex get() = if (shortQuery == query) 1 else 0
    val longestIndex get() = if (extendedQuery == query) 1 else 2 + additionalLonger.size

    fun textAt(index: Int) = when (index) {
        0 -> shortQuery
        1 -> query
        2 -> extendedQuery
        else -> additionalLonger[index - 3]
    }
}

internal sealed interface SearchOutcome {
    class Ready(val origin: Origin, val suggestions: List<SearchSuggestion>) : SearchOutcome
    class Rewritten(val draft: String) : SearchOutcome
    class Quota(val retryAfterMs: Long, val confirmed: Boolean = true) : SearchOutcome
    class Unavailable(val reason: String, val appCheckHelp: Boolean = false) : SearchOutcome
}
