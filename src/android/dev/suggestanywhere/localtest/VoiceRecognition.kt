package dev.suggestanywhere.localtest

internal sealed interface VoiceResult {
    class Transcript(val value: String) : VoiceResult
    class Closed(val message: String) : VoiceResult
    data object Dismissed : VoiceResult
}

/** One in-memory handoff between the originating IME field and its speech or prompt Activity. All entry points run on main. */
internal object VoiceRecognition {
    const val EXTRA_REQUEST = "voice_request"
    private var sequence = 0L
    private var receive: ((VoiceResult) -> Unit)? = null

    private var closeRecognizer: (() -> Unit)? = null

    fun attach(id: Long, close: () -> Unit) {
        if (pending(id)) closeRecognizer = close
    }

    fun begin(callback: (VoiceResult) -> Unit): Long {
        cancel(sequence)
        receive = callback
        return ++sequence
    }

    fun pending(id: Long) = id == sequence && receive != null

    fun deliver(id: Long, value: VoiceResult) {
        if (!pending(id)) return
        val callback = receive
        receive = null
        closeRecognizer = null
        callback?.invoke(value)
    }

    fun cancel(id: Long) {
        if (!pending(id)) return
        receive = null
        val close = closeRecognizer
        closeRecognizer = null
        close?.invoke()
    }
}
