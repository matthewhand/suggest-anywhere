package dev.suggestanywhere.localtest

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.suggestanywhere.firebase.AndroidEditorGate
import dev.suggestanywhere.firebase.EditorAccess
import java.lang.reflect.Proxy

fun main() {
    val a = EditorTarget(11001, "com.android.chrome", 0, InputType.TYPE_CLASS_TEXT)
    val b = EditorTarget(11002, "com.google.android.youtube", 0, InputType.TYPE_CLASS_TEXT)
    val web = checkNotNull(manualScreenTarget(11001, "com.android.chrome", -1, 0x8c0a1, 0x12000005, false))
    check(web.fieldId == -1)
    check(manualScreenTarget(web.uid, web.owner, -1, 0x8c0e1, 0x12000005, false) == null)
    check(manualScreenTarget(web.uid, web.owner, -1, 0x8c0a1, 0x13000005, false) == null)
    check(manualScreenTarget(web.uid, web.owner, -1, 0x8c0a1, 0x12000005, true) == null)
    val formFlow = CaptureSession<ByteArray>({ 1L }) { it.fill(0) }
    val beforeConsent = EditorSession(web)
    val refocused = EditorSession(web)
    formFlow.start(beforeConsent)
    formFlow.hide()
    formFlow.focus(refocused)
    check(formFlow.receive(byteArrayOf(8), refocused))
    check(formFlow.send(beforeConsent) == null)
    val webImage=checkNotNull(formFlow.send(refocused))
    check(formFlow.complete(refocused, webImage))
    val differentField = EditorSession(web)
    formFlow.focus(differentField)
    check(!formFlow.consumeInsert(refocused) && !formFlow.consumeInsert(differentField))
    println("PASS S10e Chrome form 0x8c0a1 / 0x12000005 / field -1, web-password and no-learning negatives, and no draft transfer")
    var time = 100L
    val flow = CaptureSession<ByteArray>({ time }) { it.fill(0) }
    val initial = EditorSession(a)
    val sameMetadata = EditorSession(a)
    val other = EditorSession(b)
    flow.start(initial)
    flow.hide()
    flow.focus(sameMetadata)
    check(flow.sampling(sameMetadata))
    check(flow.receive(byteArrayOf(4), sameMetadata))
    check(flow.send(initial) == null)
    val returnedImage=checkNotNull(flow.send(sameMetadata))
    check(flow.complete(sameMetadata, returnedImage) && !flow.consumeInsert(initial))
    var commits = 0
    repeat(2) { if (flow.consumeInsert(sameMetadata)) commits++ }
    check(commits == 1)
    flow.start(initial)
    flow.hide()
    flow.focus(EditorSession(a.copy(fieldId = 51)))
    check(flow.phase == Phase.EMPTY)
    flow.start(initial)
    flow.focus(other)
    check(!flow.sampling(other))
    flow.start(initial)
    flow.focus(null)
    check(!flow.sampling(initial))
    flow.start(initial)
    check(flow.sampling(initial))
    val pixels = byteArrayOf(3, 7)
    check(flow.receive(pixels, initial) && flow.send(initial) === pixels)
    check(flow.send(initial) == null)
    flow.focus(other)
    check(!flow.complete(initial,pixels) && pixels.all { it == 0.toByte() })
    flow.start(initial)
    val second = byteArrayOf(2)
    check(flow.receive(second, initial))
    flow.hide()
    check(second[0] == 0.toByte() && flow.phase == Phase.EMPTY)
    flow.start(other)
    time += 60_000
    check(!flow.sampling(other))
    flow.start(other)
    val otherImage=byteArrayOf(6)
    check(flow.receive(otherImage, other) && flow.send(other) === otherImage && flow.complete(other,otherImage))
    check(flow.owns(other) && !flow.owns(initial))
    time += 90_000
    check(!flow.owns(other))
    println("PASS destination binding, permission reconnect before sampling, exact-once commit, wrong app, cancel, timeout, single dispatch and stale result disposal")

    for (protected in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) {
        check(AndroidEditorGate.classify(protected or InputType.TYPE_CLASS_TEXT, 0, true, false) == EditorAccess.PASSWORD)
    }
    check(AndroidEditorGate.classify(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, true, false) == EditorAccess.NO_PERSONALIZED_LEARNING)
    check(AndroidEditorGate.classify(InputType.TYPE_CLASS_TEXT, 0, true, true) == EditorAccess.SENSITIVE)
    check(AndroidEditorGate.classify(InputType.TYPE_CLASS_NUMBER, 0, true, false) == EditorAccess.UNSUPPORTED)
    println("PASS password, no-learning, sensitive and non-text exclusions")
    val values = HashMap<String, Any>()
    val t = SharedPreferences::class.java
    val e = SharedPreferences.Editor::class.java
    val prefs = Proxy.newProxyInstance(t.classLoader, arrayOf(t)) { _, m, args ->
        when (m.name) {
            "getBoolean", "getInt" -> values[args[0]] ?: args[1]
            "edit" -> {
                val changes = HashMap<String, Any>()
                Proxy.newProxyInstance(e.classLoader, arrayOf(e)) { self, op, p -> when(op.name) {
                    "putBoolean", "putInt" -> { changes[p[0] as String] = p[1]; self }
                    "commit" -> { values.putAll(changes); true }
                    else -> error(op.name)
                } }
            }
            else -> error(m.name)
        }
    } as SharedPreferences
    values["enabled"] = true // earlier app-only consent does not authorize this scope
    val consent = CloudConsent(prefs)
    check(!consent.enabled())
    check(consent.permit(true))
    repeat(5) { check(CloudConsent(prefs).enabled()) }
    check(consent.permit(false) && !consent.enabled())
    flow.start(initial, allowPickerReconnect = false)
    flow.hide()
    flow.focus(sameMetadata)
    check(!flow.sampling(sameMetadata))
    println("PASS cloud opt-in and revoke; repeated eligibility has no request counter; refresh rejects reconnect")
}
