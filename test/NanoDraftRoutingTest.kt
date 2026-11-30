package dev.suggestanywhere.localtest

import dev.suggestanywhere.firebase.Origin
import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    fun ready(origin: Origin, vararg text: String) = SearchOutcome.Ready(origin, text.map {
        SearchSuggestion(it, it, it, it, it)
    })
    val validLocal = ready(Origin.ON_DEVICE, "One", "Two", "Three")
    val validCloud = ready(Origin.CLOUD, "Four", "Five", "Six")
    var localCalls = 0
    var cloudCalls = 0
    suspend fun route(local: SearchOutcome, cloud: SearchOutcome = validCloud, allow: Boolean = true) =
        draftLocalFirst(3, { allow }, { true }, { localCalls++; local }, { cloudCalls++; cloud })

    check(route(validLocal) === validLocal && localCalls == 1 && cloudCalls == 0)
    check(route(ready(Origin.ON_DEVICE, "", " ", "")) === validCloud && cloudCalls == 1)
    check(route(ready(Origin.ON_DEVICE, "A", "a ", "C")) === validCloud && cloudCalls == 2)
    check(route(ready(Origin.ON_DEVICE, "A", "B")) === validCloud && cloudCalls == 3)
    val unavailable = SearchOutcome.Unavailable("unsupported")
    check(route(unavailable, allow = false) === unavailable && cloudCalls == 3)
    check(route(validCloud) === validCloud && cloudCalls == 4)
    check(route(unavailable, cloud = validLocal) is SearchOutcome.Unavailable && cloudCalls == 5)
    var active = true
    val abandoned = draftLocalFirst(3, { true }, { active }, { active = false; unavailable }, { error("Stale request disclosed data") })
    check(abandoned is SearchOutcome.Unavailable && abandoned.reason == "Request closed")
    val initial = draftLocalFirst(3, { true }, { false }, { error("Inactive request used device") }, { error("Inactive request used cloud") })
    check(initial is SearchOutcome.Unavailable && initial.reason == "Request closed")
    println("PASS: 9 Nano routing cases")
}
