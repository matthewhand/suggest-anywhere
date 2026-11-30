package dev.suggestanywhere.localtest

fun main() {
    var stopped = 0
    var delivered = 0
    var eligible = false
    val first = ScreenCaptureResult.begin({ eligible }) { delivered++ }
    check(ScreenCaptureResult.pending(first) && !ScreenCaptureResult.maySample(first))
    ScreenCaptureResult.onCancellation(first) { stopped++ }
    ScreenCaptureResult.cancel(first)
    ScreenCaptureResult.cancel(first)
    check(stopped == 1 && !ScreenCaptureResult.pending(first))
    val second = ScreenCaptureResult.begin({ eligible }) { frame -> check(frame?.first() == 2.toByte()); delivered++ }
    val stale = byteArrayOf(8)
    ScreenCaptureResult.deliver(first, stale)
    check(stale[0] == 0.toByte() && delivered == 0)
    eligible = true
    check(ScreenCaptureResult.maySample(second))
    ScreenCaptureResult.deliver(second, byteArrayOf(2))
    val duplicate = byteArrayOf(9)
    ScreenCaptureResult.deliver(second, duplicate)
    check(delivered == 1 && duplicate[0] == 0.toByte() && !ScreenCaptureResult.pending(second))
    var shots = 0
    var attachments = 0
    var stops = 0
    var revocations = 0
    val driver = object : ProjectionDriver {
        override fun grab(id: Long) {
            check(ScreenCaptureResult.maySample(id))
            shots++
            ScreenCaptureResult.deliver(id, byteArrayOf(shots.toByte()))
        }
        override fun stopSharing() { stops++; ActiveProjection.detach(this) }
    }
    ActiveProjection.onEnded = { revocations++ }
    ActiveProjection.attach(driver)
    attachments++
    check(shots == 0)
    val images = mutableListOf<Int>()
    repeat(6) {
        val id = ScreenCaptureResult.begin({ true }) { image -> images.add(checkNotNull(image)[0].toInt()) }
        checkNotNull(ActiveProjection.driver).grab(id)
        check(ActiveProjection.driver === driver)
    }
    check(images == (1..6).toList() && attachments == 1 && stops == 0)
    driver.stopSharing()
    ActiveProjection.detach(driver)
    check(ActiveProjection.driver == null && revocations == 1 && stops == 1)
    println("PASS six explicit grabs from one fake driver, no automatic grab, distinct payloads, stop and revocation")
    println("PASS actual permission-result coordinator, cancellation, stale grant/frame dismissal and single frame delivery")
}
