package dev.suggestanywhere.localtest

private class Rig {
    var clock = 0L
    val editor = EditorSession(EditorTarget(42, "com.android.chrome", -1, 0x8c0a1))
    val capture = CaptureSession<ByteArray>({ clock }) { it.fill(0) }
    fun ready(value: Int): ByteArray {
        capture.start(editor, allowPickerReconnect = false)
        val bytes = byteArrayOf(value.toByte())
        check(capture.receive(bytes, editor))
        return bytes
    }
}

fun main() {
    val failures = mutableListOf<String>()
    fun scenario(name: String, body: () -> Unit) {
        try { body(); println("PASS "+name) } catch (e: AssertionError) { failures += name; println("FAIL "+name+" · "+e.message) }
    }
    scenario("A model reply is governed by the network timeout after a valid send") {
        val r=Rig()
        r.ready(1)
        r.clock=29_000
        val image=checkNotNull(r.capture.send(r.editor))
        r.clock=31_000
        if (!r.capture.complete(r.editor,image)) throw AssertionError("two-second response was discarded by the pre-send frame TTL")
    }
    scenario("An older reply cannot complete a later generation in the same field") {
        val r=Rig()
        r.ready(1)
        val oldImage=checkNotNull(r.capture.send(r.editor))
        val completeOld = { r.capture.complete(r.editor,oldImage) }
        r.ready(2)
        checkNotNull(r.capture.send(r.editor))
        check(oldImage.all { it == 0.toByte() })
        if (completeOld()) throw AssertionError("old request consumed the new generation")
    }
    scenario("Superseding an outstanding permission request releases its pending capture callback") {
        var closed=0
        val previous=ScreenCaptureResult.begin({true}){}
        ScreenCaptureResult.onCancellation(previous) { closed++ }
        val next=ScreenCaptureResult.begin({true}){}
        ScreenCaptureResult.cancel(next)
        if (closed!=1) throw AssertionError("superseded request left its stop callback uncalled")
    }
    scenario("Visually indistinguishable canonical drafts cannot form distinct cards") {
        val wire = """{"version":1,"suggestions":[{"query":"Rose"},{"query":"Ro\u200Bse"},{"query":"Tree"}]}"""
        val value = kotlinx.serialization.json.Json.parseToJsonElement(wire) as kotlinx.serialization.json.JsonObject
        check((value.toCloudCards() as SearchOutcome.Unavailable).reason == DraftFailure.DRAFT_DUPLICATE.unavailable().reason)
    }
    check(failures.isEmpty()) { failures.joinToString() }
}
