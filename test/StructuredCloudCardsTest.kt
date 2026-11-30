package dev.suggestanywhere.localtest

import kotlinx.serialization.json.*

fun main() {
    fun row(draft: String) = buildJsonObject { put("query", draft) }
    val first = "Testing one change at a time makes the results easier to interpret."
    val second = "A small project makes early feedback useful."
    val third = "An early prototype can reveal assumptions."
    val baseline = listOf(row(first), row(second), row(third))
    fun outcome(rows: JsonElement = JsonArray(baseline), version: JsonElement = JsonPrimitive(1)) =
        buildJsonObject { put("version", version); put("suggestions", rows) }.toCloudCards()
    fun withFirst(item: JsonElement) = outcome(JsonArray(listOf(item) + baseline.drop(1)))
    fun cards(result: SearchOutcome) = (result as SearchOutcome.Ready).suggestions
    fun rejects(result: SearchOutcome, reason: DraftFailure) =
        check((result as SearchOutcome.Unavailable).reason == reason.unavailable().reason)
    val canonical = cards(outcome())
    check(canonical.map { it.query } == listOf(first, second, third))
    check(canonical.all { it.shortQuery == it.query && it.extendedQuery == it.query && it.teaser == it.query })
    check(canonical.map { it.id }.distinct().size == 3)
    check(canonical.map { it.id }.reversed() == cards(outcome(JsonArray(baseline.reversed()))).map { it.id })

    for (v in listOf(JsonNull, JsonPrimitive("1"), JsonPrimitive(2), JsonArray(emptyList())))
        rejects(outcome(version = v), DraftFailure.VERSION)
    rejects(buildJsonObject { put("suggestions", JsonArray(baseline)) }.toCloudCards(), DraftFailure.VERSION)
    for (count in listOf(0, 1, 2, 4))
        rejects(outcome(JsonArray(List(count) { row("Draft $it") })), DraftFailure.COUNT)
    rejects(outcome(JsonNull), DraftFailure.COUNT)
    rejects(withFirst(JsonNull), DraftFailure.DRAFT_MISSING)
    for (wrong in listOf(JsonNull, JsonPrimitive(7), JsonArray(emptyList())))
        rejects(withFirst(buildJsonObject { put("query", wrong) }), DraftFailure.DRAFT_MISSING)
    rejects(withFirst(buildJsonObject { put("shortQuery", first) }), DraftFailure.DRAFT_MISSING)
    for (value in listOf("", "  ", "\u200B"))
        rejects(withFirst(row(value)), DraftFailure.DRAFT_BLANK)
    for (control in listOf("\n", "\r", "\u0000", "\u2028", "\u2029"))
        rejects(withFirst(row(first + control)), DraftFailure.DRAFT_CONTROL)
    for (equivalent in listOf(second.uppercase(), "\u200B$second", second.replace(" ", "  ")))
        rejects(withFirst(row(equivalent)), DraftFailure.DRAFT_DUPLICATE)
    val scalar = "\uD83C\uDF31"
    val max = scalar.repeat(MAX_DRAFT_CODE_POINTS)
    rejects(withFirst(row(max + scalar)), DraftFailure.DRAFT_LENGTH)
    val long = cards(withFirst(row(max))).first()
    check(long.query == max && long.teaser == scalar.repeat(95) + "…")

    val shared = "A long shared opening about prototypes and small projects. ".repeat(3)
    val colliding = listOf("measurement", "feedback", "iteration").map { row(shared + it) }
    val previews = cards(outcome(JsonArray(colliding)))
    check(previews.map { it.teaser }.distinct().size == 3 && previews.all { it.teaser.length <= 96 })
    check(previews.map { it.query } == colliding.map { it.getValue("query").jsonPrimitive.content })

    fun variants(short: JsonElement, extended: JsonElement) = cards(withFirst(buildJsonObject {
        put("query", first); put("shortQuery", short); put("extendedQuery", extended)
        put("id", "irrelevant"); put("teaser", JsonPrimitive(42))
    })).first()
    val concise = "One change isolates its effect."
    val detail = first + " An early prototype makes that easier."
    val useful = variants(JsonPrimitive(concise), JsonPrimitive(detail))
    check(useful.shortQuery == concise && useful.extendedQuery == detail)
    check(useful.id == canonical.first().id && useful.teaser == first)
    val oneValid = variants(JsonNull, JsonPrimitive(detail))
    check(oneValid.shortQuery == first && oneValid.extendedQuery == detail)
    for (bad in listOf(JsonNull, JsonPrimitive(5), JsonObject(emptyMap()), JsonPrimitive(" "), JsonPrimitive(first),
        JsonPrimitive(max + scalar), JsonPrimitive("a\nb"), JsonPrimitive("\u200B"))) {
        val card = variants(bad, bad)
        check(card.shortQuery == first && card.query == first && card.extendedQuery == first)
    }
    val reversed = variants(JsonPrimitive(detail), JsonPrimitive(concise))
    check(reversed.shortQuery == first && reversed.extendedQuery == first)
    val invisiblyLonger = variants(JsonPrimitive(concise), JsonPrimitive(first + "\u200B"))
    check(invisiblyLonger.shortQuery == concise && invisiblyLonger.extendedQuery == first)
    println("PASS canonical drafts, exact count, typed version, content-free diagnostics, local ID/preview, Unicode bounds, variant fallback and distinctness")
}
