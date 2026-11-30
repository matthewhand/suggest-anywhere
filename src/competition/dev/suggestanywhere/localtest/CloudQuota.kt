package dev.suggestanywhere.localtest

import android.os.SystemClock
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import io.ktor.client.plugins.ResponseException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Process-local retry timing. The timer only re-enables a manual request. */
internal class CloudQuota(private val clock: () -> Long) {
    private var until = 0L
    var confirmed = true
        private set
    val message get() = if (confirmed) "Firebase cloud quota reached" else "Firebase busy or rate-limited"
    fun remaining() = (until - clock()).coerceAtLeast(0)
    fun record(delay: Long, confirmed: Boolean) {
        this.confirmed = confirmed
        val now = clock()
        until = maxOf(until, now + delay.coerceIn(1,Long.MAX_VALUE - now))
    }
    companion object {
        const val DEFAULT_MS = 30_000L
        val device = CloudQuota(SystemClock::elapsedRealtime)
    }
}

internal fun retryDelay(header: String?, now: Long): Long? {
    val raw = header?.trim() ?: return null
    val seconds = raw.toLongOrNull()
    if (seconds != null) return seconds.takeIf { it >= 0 && it <= Long.MAX_VALUE / 1000 }?.times(1000)
    return try {
        (ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now).coerceAtLeast(0)
    } catch (_: java.time.DateTimeException) { null }
}

internal fun httpRateLimit(status: Int, retryAfter: String?, now: Long): SearchOutcome.Quota? =
    if (status == 429) SearchOutcome.Quota(retryDelay(retryAfter, now) ?: CloudQuota.DEFAULT_MS, confirmed = false) else null

internal fun classifyGenerationFailure(error: Exception): SearchOutcome {
    var cause: Throwable? = error
    var quota = false
    var httpLimited = false
    var offline = false
    var timeout = false
    var delay: Long? = null
    for (depth in 0 until 8) {
        val current = cause ?: break
        when (current) {
            is QuotaExceededException -> quota = true
            is ResponseException -> httpRateLimit(current.response.status.value,
                current.response.headers["Retry-After"], System.currentTimeMillis())?.let {
                httpLimited = true
                delay = it.retryAfterMs
            }
            is RequestTimeoutException, is java.net.SocketTimeoutException -> timeout = true
            is com.google.firebase.FirebaseNetworkException, is java.net.UnknownHostException, is java.net.ConnectException -> offline = true
        }
        cause = current.cause
    }
    return when {
        quota || httpLimited -> SearchOutcome.Quota(delay ?: CloudQuota.DEFAULT_MS, quota)
        offline -> SearchOutcome.Unavailable("Firebase could not be reached")
        timeout -> SearchOutcome.Unavailable("Firebase request timed out")
        else -> SearchOutcome.Unavailable("Firebase suggestions unavailable · try again")
    }
}
