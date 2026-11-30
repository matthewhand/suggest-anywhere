package dev.suggestanywhere.localtest

import dev.suggestanywhere.firebase.AndroidEditorGate
import dev.suggestanywhere.firebase.EditorAccess

// While the picker is open there is no frame. After return, the live editor session owns every action.
internal data class EditorTarget(val uid: Int, val owner: String, val fieldId: Int, val inputType: Int)
/** Both source paths use the same ordinary-editor privacy gate. */
internal fun manualScreenTarget(uid: Int, owner: String, fieldId: Int, inputType: Int,
                                imeOptions: Int, markedSensitive: Boolean): EditorTarget? {
    val result = AndroidEditorGate.classify(inputType, imeOptions, hasConnection = true, markedSensitive)
    if (result != EditorAccess.ELIGIBLE) return null
    return EditorTarget(uid, owner, fieldId, inputType)
}

/** Identity token for one live editor binding; an identical target does not make sessions interchangeable. */
internal class EditorSession(val target: EditorTarget)
internal enum class Phase { EMPTY, PICKING, READY, SENDING, CARDS }

/** Owned by the IME main thread. Epochs are input sessions, including restarts of the same field. */
internal class CaptureSession<F : Any>(private val now: () -> Long, private val dispose: (F) -> Unit) {
    var phase = Phase.EMPTY
        private set
    var expires = 0L
        private set
    var active: EditorSession? = null
        private set
    private var origin: EditorTarget? = null
    private var owner: EditorSession? = null
    private var image: F? = null
    private var returnedSession: EditorSession? = null

    fun start(session: EditorSession, allowPickerReconnect: Boolean = true) {
        clear()
        active = session
        if (!allowPickerReconnect) returnedSession = session
        origin = session.target
        phase = Phase.PICKING
        expires = now() + 60_000
    }

    fun focus(session: EditorSession?) {
        if (phase == Phase.PICKING) {
            if (session == null || session.target != origin ||
                (returnedSession != null && session !== returnedSession)) clear()
        } else if (session !== active) clear()
        active = session
    }

    fun hide() {
        active = null
        // The only thing allowed through the system picker is a pending request with no pixels.
        if (phase != Phase.PICKING || returnedSession != null) clear()
    }

    /** Pins the first verified editor after a picker round-trip; later samples must use that same session. */
    fun sampling(session: EditorSession?): Boolean {
        if (!fresh() || phase != Phase.PICKING || active !== session || session == null || session.target != origin) return false
        if (returnedSession != null && returnedSession !== session) return false
        returnedSession = session
        return true
    }

    fun receive(frame: F, session: EditorSession?): Boolean {
        if (!sampling(session)) {
            dispose(frame)
            clear()
            return false
        }
        image = frame
        owner = session
        phase = Phase.READY
        expires = now() + 30_000
        return true
    }

    fun readyFrame(session: EditorSession?): F? =
        if (session != null && phase == Phase.READY && owns(session)) image else null

    fun send(session: EditorSession): F? {
        if (phase != Phase.READY || !owns(session)) return null
        phase = Phase.SENDING
        return image
    }

    /** Submit an explicit field-only request without starting Android screen sharing. */
    fun sendDirect(session: EditorSession, input: F): Boolean {
        if (active !== session || (phase != Phase.EMPTY && phase != Phase.CARDS)) return false
        clear()
        owner = session
        image = input
        phase = Phase.SENDING
        return true
    }

    fun sending(session: EditorSession, submitted: F): Boolean =
        phase == Phase.SENDING && image === submitted && owns(session)

    /** Only the exact submitted input can complete this session; release it before exposing cards. */
    fun complete(session: EditorSession, submitted: F): Boolean {
        if (!sending(session, submitted)) return false
        clearImage()
        phase = Phase.CARDS
        expires = now() + 90_000
        return true
    }

    /** Consume before invoking the external editor, including on a failed commit. */
    fun consumeInsert(session: EditorSession): Boolean {
        if (phase != Phase.CARDS || !owns(session)) return false
        clear()
        return true
    }

    fun owns(session: EditorSession) = fresh() && session === owner && active === session
    fun fresh(): Boolean {
        if (phase != Phase.EMPTY && phase != Phase.SENDING && now() >= expires) clear()
        return phase != Phase.EMPTY
    }
    fun clear() {
        clearImage()
        phase = Phase.EMPTY
        origin = null
        owner = null
        returnedSession = null
        expires = 0
    }

    private fun clearImage() {
        image?.let(dispose)
        image = null
    }
}
