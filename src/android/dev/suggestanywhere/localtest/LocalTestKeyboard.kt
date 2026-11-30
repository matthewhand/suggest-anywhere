package dev.suggestanywhere.localtest

import android.app.KeyguardManager
import android.content.SharedPreferences
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.Gravity
import android.view.KeyEvent
import android.widget.HorizontalScrollView
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import android.widget.TextView
import dev.suggestanywhere.firebase.EditorText
import dev.suggestanywhere.firebase.Origin
import kotlinx.coroutines.*

/**
 * Owns suggestions and capture leases on the IME main thread. A request with pixels, text or cards
 * cannot move to a new editor session, even when Android reports the same package and field ID.
 */
class LocalTestKeyboard : InputMethodService() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val capture = CaptureSession<SuggestionInput>(SystemClock::elapsedRealtime) {
        if (it is SuggestionInput.Screen) it.jpeg.fill(0)
    }
    private val appPolicy by lazy { SuggestionApps(this) }
    private val onPolicyChange = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        clearVoice()
        reset("")
        if (isInputViewShown) bind(currentInputEditorInfo, true) else hidden()
        render()
    }
    private val consent by lazy { CloudConsent(this) }
    private val count by lazy { SuggestionCount(this) }
    private val options by lazy { RewriteOptions(this) }
    private val cloud by lazy { FirebaseScreenSuggestions(this) }
    internal var requestSuggestions: suspend (SuggestionInput, () -> Boolean) -> SearchOutcome =
        { input, stillCurrent -> cloud.request(input, stillCurrent) }
    // Local editor tracking also supports Return; only app-policy-approved sessions own suggestions.
    private var session: EditorSession? = null
    private var localEditor: EditorSession? = null
    private var boundInfo: EditorInfo? = null
    private var boundConnection: InputConnection? = null
    private var request: Long? = null
    private var work: Job? = null
    private var cards = emptyList<SearchSuggestion>()
    private var selected: SearchSuggestion? = null
    private var length = 1
    private var suggestionMode = SuggestionMode.SUGGEST
    private var modePickerOpen = false
    private var modeBackPressed = false
    private var selectedSource: String? = null
    private var previewVariant: Int? = null
    private var rewritten: String? = null
    private var pendingRewrite: SuggestionInput.Rewrite? = null
    private val rewriteCache = mutableMapOf<Pair<String,String>,String>()
    private var position = -1 to -1
    private var status = ""
    private var appCheckHelp = false
    internal var quota = CloudQuota.device
    private val refreshQuotaControls = Runnable { if (isInputViewShown) render() }
    private var tourStep: Int? = null
    internal var switchPrevious: () -> Boolean = {
        if (android.os.Build.VERSION.SDK_INT >= 28) switchToPreviousInputMethod()
        else @Suppress("DEPRECATION") getSystemService(InputMethodManager::class.java)
            .switchToLastInputMethod(window.window?.attributes?.token)
    }
    internal var showPicker: () -> Unit = { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
    internal var toggleFloating: () -> Unit = { FloatingSwitch.toggleFromKeyboard(this) }
    private var panel: LinearLayout? = null
    private var toolbar: LinearLayout? = null
    private var rightKeys: LinearLayout? = null
    private var style: KeyboardStyle? = null
    private val timeout = Runnable { reset("Screen or suggestions expired"); render() }

    // Each speech result belongs to one operation in the originating live editor.
    private class VoiceDraft(val info: EditorInfo, val connection: InputConnection, var editor: EditorSession, val dictate: Boolean) {
        var returning = false
        var requestId = -1L
        var transcript: String? = null
    }
    private var voice: VoiceDraft? = null
    private val expireVoice = Runnable {
        val expired = if (voice?.dictate == true) "Dictation expired" else "Voice prompt expired"
        clearVoice()
        voiceMessage(expired)
        render()
    }

    private val useVoicePrompt = Runnable {
        val pending = voice ?: return@Runnable
        val transcript = pending.transcript ?: return@Runnable
        // The recognizer can finish before Android gives the IME its original editor back.
        if (pending.returning || session == null || !isInputViewShown) return@Runnable
        val focused = current()
        clearVoice()
        when {
            focused == null || focused !== pending.editor -> voiceMessage(voiceLostPlace(pending.dictate))
            pending.dictate -> {
                if (!FieldDictation.enabled(this)) {
                    status = "Dictation is off"
                    render()
                    return@Runnable
                }
                val inserted = try { pending.connection.commitText(transcript, 1) } catch (_: RuntimeException) { false }
                status = if (inserted) "Dictation inserted" else "Dictation unavailable"
            }
            !consent.enabled() -> voiceMessage("Cloud suggestions are off")
            quota.remaining() > 0 -> voiceMessage(quota.message)
            else -> {
                Toast.makeText(this, "Prompt updated", Toast.LENGTH_SHORT).show()
                suggestFromField(focused, transcript)
            }
        }
        render()
    }

    private fun scheduleVoicePrompt() {
        if (voice?.transcript != null) {
            main.removeCallbacks(useVoicePrompt)
            main.post(useVoicePrompt)
        }
    }

    private fun voiceLostPlace(dictation: Boolean): String = if (dictation)
        "Dictation lost its place. Nothing was inserted. Tap the text field, then tap the mic again."
    else "Your prompt wasn’t sent. Tap the original text field, then record again."

    private fun voiceMessage(message: String) {
        status = message
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun clearVoice() {
        main.removeCallbacks(useVoicePrompt)
        main.removeCallbacks(expireVoice)
        val pending = voice ?: return
        voice = null
        VoiceRecognition.cancel(pending.requestId)
    }

    private val onSharingEnded: () -> Unit = {
        reset("Screen sharing stopped")
        render()
    }
    override fun onCreate() {
        super.onCreate()
        ActiveProjection.onEnded = onSharingEnded
        appPolicy.watch(onPolicyChange)
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onCreateInputView(): View {
        val colors = KeyboardStyle(this)
        style = colors
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.surface)
            setPadding(colors.dp(6), colors.dp(2), colors.dp(6), colors.dp(3))
        }
        val row = LinearLayout(this).apply { gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL }
        val pinned = LinearLayout(this)
        toolbar = row
        rightKeys = pinned
        val strip = ToolbarStrip(this, row, pinned, colors.dp(48))
        root.addView(strip)
        strip.addView(HorizontalScrollView(this).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            addView(row)
        }, LinearLayout.LayoutParams(0, colors.dp(52), 1f))
        strip.addView(pinned)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel = body
        root.addView(ScrollView(this).apply { addView(body) })
        render()
        return root
    }

    private fun localTarget(info: EditorInfo?): EditorTarget? {
        if (info == null || currentInputConnection == null || !getSystemService(PowerManager::class.java).isInteractive || getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
        val uid = currentInputBinding?.uid ?: return null
        val pkg = info.packageName?.takeIf { it.isNotBlank() && it != packageName } ?: return null
        val privateFlags = info.privateImeOptions.orEmpty()
        val sensitive = privateFlags.contains("incognito", true) || privateFlags.contains("sensitive", true) ||
            privateFlags.contains("noPersonalizedLearning", true)
        return manualScreenTarget(uid, pkg, info.fieldId, info.inputType, info.imeOptions, sensitive)
    }

    // Android verifies the package/UID pair before delivering EditorInfo. This identifies the destination only.
    private fun bind(info: EditorInfo?, forceEpoch: Boolean) {
        val local = localTarget(info)
        val owner = local?.takeIf { appPolicy.allows(it.owner) }
        if (forceEpoch || local != localEditor?.target || owner != session?.target || currentInputConnection !== boundConnection || info !== boundInfo) {
            localEditor = local?.let(::EditorSession)
            val pickerPlaceholder = capture.phase == Phase.PICKING && (info == null ||
                info.inputType == InputType.TYPE_NULL)
            if (pickerPlaceholder) {
                capture.hide()
            } else {
                val next = if (owner == null) null else localEditor
                capture.focus(next)
                session = next
            }
            boundInfo = info
            boundConnection = currentInputConnection
            position = (info?.initialSelStart ?: -1) to (info?.initialSelEnd ?: -1)
            if (pickerPlaceholder) session = null
        } else {
            capture.focus(session)
        }
        if (capture.phase == Phase.EMPTY) reset("")
        val pending = voice
        if (pending != null && info != null && info.inputType != InputType.TYPE_NULL) {
            // Our own prompt textbox can temporarily take focus, but cannot be a suggestion destination.
            if (!pending.dictate && info.packageName == packageName && info.fieldId == PromptSettingsActivity.DRAFT_ID &&
                VoiceRecognition.pending(pending.requestId)) { pending.returning = true; return }
            val focused = session
            // A host may reuse a view ID. Direct insertion requires the original editor object and connection.
            val sameField = info === pending.info || (!pending.dictate && pending.editor.target.fieldId > 0)
            if (focused != null && focused.target == pending.editor.target && sameField &&
                currentInputConnection === pending.connection && (focused === pending.editor || pending.returning)) {
                pending.editor = focused
                pending.returning = false
            } else {
                clearVoice()
                voiceMessage(voiceLostPlace(pending.dictate))
            }
        }
    }

    private fun currentLocalEditor(): EditorSession? = localEditor?.takeIf {
        isInputViewShown && boundInfo === currentInputEditorInfo && boundConnection === currentInputConnection &&
            it.target == localTarget(currentInputEditorInfo)
    }

    private fun current(): EditorSession? = session?.takeIf {
        it === capture.active && it === currentLocalEditor() && appPolicy.allows(it.target.owner)
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        modePickerOpen = false
        modeBackPressed = false
        bind(attribute, true)
        render()
    }
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        bind(info, false)
        if (session != null && tourStep == null && voice == null && KeyboardTour.claim(this)) tourStep = 0
        scheduleVoicePrompt()
        render()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        scheduleVoicePrompt()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && modePickerOpen) {
            modeBackPressed = true
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && modeBackPressed) {
            modeBackPressed = false
            if (!event.isCanceled && modePickerOpen) {
                modePickerOpen = false
                render()
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun hidden() {
        modePickerOpen = false
        modeBackPressed = false
        tourStep = null
        voice?.returning = true
        capture.hide()
        localEditor = null
        session = null
        boundConnection = null
        boundInfo = null
        if (capture.phase == Phase.EMPTY) reset("")
    }
    override fun onFinishInputView(finishingInput: Boolean) { hidden(); super.onFinishInputView(finishingInput) }
    override fun onFinishInput() { hidden(); super.onFinishInput() }
    override fun onWindowHidden() { hidden(); super.onWindowHidden() }
    override fun onDestroy() {
        if (ActiveProjection.onEnded === onSharingEnded) ActiveProjection.onEnded = null
        main.removeCallbacks(refreshQuotaControls)
        appPolicy.unwatch(onPolicyChange)
        clearVoice()
        reset("")
        scope.cancel()
        toolbar = null
        rightKeys = null
        style = null
        panel = null
        super.onDestroy()
    }
    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
                                   candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val next = newSelStart to newSelEnd
        if (position.first >= 0 && next != position && capture.phase != Phase.EMPTY) reset("Field changed")
        position = next
        render()
    }

    private fun reset(message: String) {
        modePickerOpen = false
        val pending = request
        request = null
        if (pending != null) ScreenCaptureResult.cancel(pending)
        main.removeCallbacks(timeout)
        work?.cancel()
        work = null
        capture.clear()
        selectedSource = null
        clearRewrites()
        selected = null
        cards = emptyList()
        status = message
        appCheckHelp = false
    }
    private fun scheduleExpiry() {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, (capture.expires - SystemClock.elapsedRealtime()).coerceAtLeast(1))
    }
    /**
     * A capture tap can survive the system picker without pixels. Suggest with existing sharing
     * [sendTo] requires the same live editor and projection throughout and grabs a fresh frame.
     */
    private fun captureWindow(
        sendTo: EditorSession? = null,
        explicitText: String? = null,
        steering: String? = null,
        replaceSelection: Boolean = false,
    ) {
        val from = current() ?: return
        val requestedCount = count.read()
        val active = ActiveProjection.driver
        if (sendTo != null && (quota.remaining() > 0 || from !== sendTo || active == null || !consent.enabled())) return
        reset("")
        selectedSource = explicitText.takeIf { replaceSelection }
        capture.start(from, allowPickerReconnect = active == null)
        scheduleExpiry()
        val id = ScreenCaptureResult.begin(
            maySample = { (active == null || ActiveProjection.driver === active) && capture.sampling(current()) },
            receiver = { bytes ->
                request = null
                if (bytes == null || !capture.receive(SuggestionInput.Screen(bytes, requestedCount, steering = steering, selectedText = explicitText), current())) {
                    bytes?.fill(0)
                    reset("Screen unavailable or sharing canceled")
                } else if (sendTo != null) {
                    val input = capture.send(sendTo)
                    if (input != null && active != null && ActiveProjection.driver === active && current() === sendTo && consent.enabled())
                        generate(sendTo, active, input)
                    else reset("Field or permission changed")
                } else {
                    status = if (consent.enabled()) "Screen ready" else "Screen ready · cloud off"
                    scheduleExpiry()
                }
                render()
            },
        )
        request = id
        if (active != null) active.grab(id) else {
            try {
                startActivity(Intent(this, ScreenConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(ScreenCaptureResult.EXTRA_REQUEST, id))
            } catch (_: RuntimeException) { reset("Android picker unavailable") }
        }
        render()
    }

    private fun openPrompt(destination: EditorSession?) {
        if (destination == null || !consent.enabled()) { open(PromptSettingsActivity::class.java); return }
        startVoice(destination, dictate = false)
    }

    private fun startVoice(destination: EditorSession, dictate: Boolean) {
        if (current() !== destination || voice != null) return
        val enabled = if (dictate) FieldDictation.enabled(this) else consent.enabled()
        if (!enabled) return
        val info = boundInfo ?: return
        val connection = boundConnection ?: return
        reset("")
        val pending = VoiceDraft(info, connection, destination, dictate)
        voice = pending
        pending.requestId = VoiceRecognition.begin { result ->
            if (voice !== pending) return@begin
            when (result) {
                is VoiceResult.Transcript -> { pending.transcript = result.value; scheduleVoicePrompt() }
                is VoiceResult.Closed -> { clearVoice(); voiceMessage(result.message) }
                VoiceResult.Dismissed -> clearVoice()
            }
            render()
        }
        main.postDelayed(expireVoice, 90_000)
        try {
            val activity = if (dictate) FieldDictationActivity::class.java else PromptSettingsActivity::class.java
            startActivity(Intent(this, activity).addFlags(if (dictate) Intent.FLAG_ACTIVITY_NEW_TASK else editorSettingsTaskFlags())
                .putExtra(VoiceRecognition.EXTRA_REQUEST, pending.requestId))
        } catch (_: RuntimeException) {
            clearVoice()
            voiceMessage(if (dictate) "Dictation unavailable" else "Prompt editor unavailable")
        }
        render()
    }

    /** Choosing a mode is local-only; only the main action may read a source. */
    internal fun chooseSuggestionMode(next: SuggestionMode) {
        val wasOpen = modePickerOpen
        modePickerOpen = false
        if (suggestionMode == next) {
            if (wasOpen) render()
            return
        }
        suggestionMode = next
        clearVoice()
        reset("")
        render()
    }

    private fun suggestionAction(mode: SuggestionMode) = when (mode) {
        SuggestionMode.SUGGEST -> "Suggest"
        SuggestionMode.REWRITE_CLIPBOARD -> "Rewrite clipboard"
        SuggestionMode.REWRITE_SELECTION -> "Rewrite selection"
    }

    private fun modeIcon(mode: SuggestionMode) = when (mode) {
        SuggestionMode.SUGGEST -> ToolIcon.MODES
        SuggestionMode.REWRITE_CLIPBOARD -> ToolIcon.CLIPBOARD
        SuggestionMode.REWRITE_SELECTION -> ToolIcon.SELECTION
    }

    /** Reads one explicit source only, never during render, focus, mode change, or screen permission. */
    private fun suggestExplicit(destination: EditorSession, mode: SuggestionMode, sharing: ProjectionDriver?) {
        fun allowed() = current() === destination && consent.enabled() && suggestionMode == mode &&
            ActiveProjection.driver === sharing && quota.remaining() == 0L
        if (!allowed()) return
        val replacing = mode == SuggestionMode.REWRITE_SELECTION
        val caret = position
        val connection = boundConnection
        val text = if (replacing) {
            val size = kotlin.math.abs(caret.first.toLong() - caret.second.toLong())
            if (caret.first < 0 || caret.second < 0 || size !in 1L..2400L) null
            else ExplicitRewriteSources.selection(connection) { allowed() && position == caret }
        } else ExplicitRewriteSources.clipboard(this, ::allowed)
        if (!allowed()) return
        if (text == null) {
            status = if (replacing) "Highlight text in this field first" else "Copy plain text first"
            render()
            return
        }
        val source = if (replacing) "selection" else "clipboard"
        val steering = "Rewrite the provided $source text, preserving its meaning and using optional screen context only as background."
        if (sharing != null) {
            captureWindow(destination, text, steering, replaceSelection = replacing)
        } else {
            val input = SuggestionInput.FieldText(text, null, count.read(), steering = steering, source = source)
            if (!capture.sendDirect(destination, input)) return
            selectedSource = text.takeIf { replacing }
            clearRewrites()
            selected = null
            cards = emptyList()
            generate(destination, null, input)
        }
    }

    /** Reads bounded cursor context, then rechecks the editor and consent before taking a send lease. */
    private fun suggestFromField(destination: EditorSession, instruction: String? = null) {
        val sharing = ActiveProjection.driver
        if (quota.remaining() > 0 || current() !== destination || (sharing != null && instruction == null) || !consent.enabled()) return
        val connection = boundConnection ?: return
        val requestedCount = count.read()
        val text = try {
            val before = connection.getTextBeforeCursor(EditorText.MAX_PER_SIDE, 0)
            val after = connection.getTextAfterCursor(EditorText.MAX_PER_SIDE, 0)
            val selection = if (position.first != position.second) connection.getSelectedText(0) else ""
            if (before == null || after == null || selection == null) null else {
                val bounded = EditorText.bounded(before, after)
                val selected = EditorText.bounded(null, selection).afterCursor
                bounded.beforeCursor + selected + bounded.afterCursor
            }
        } catch (_: RuntimeException) { null }
        if (current() !== destination || ActiveProjection.driver !== sharing || !consent.enabled()) return
        if (text == null) { status = "Field text unavailable"; render(); return }
        val input = if (text.isBlank()) SuggestionInput.Starter(instruction, requestedCount) else SuggestionInput.FieldText(text, instruction, requestedCount)
        if (!capture.sendDirect(destination, input)) return
        selectedSource = null
        selected = null
        cards = emptyList()
        generate(destination, sharing, input)
    }

    private fun generate(destination: EditorSession, sharing: ProjectionDriver?, input: SuggestionInput) {
        main.removeCallbacks(timeout)
        status = "Requesting suggestions"
        render()
        // Enqueue behind pending OS stop/focus callbacks before handing a frame to Firebase.
        work = scope.launch(Dispatchers.Main) {
            fun allowed() = ActiveProjection.driver === sharing && consent.enabled() &&
                current() === destination && capture.sending(destination, input)
            if (!allowed()) {
                if (capture.sending(destination, input)) { reset("Field or permission changed"); render() }
                return@launch
            }
            val remaining = quota.remaining()
            val outcome = if (remaining > 0) SearchOutcome.Quota(remaining, quota.confirmed) else requestSuggestions(input, ::allowed)
            if (outcome is SearchOutcome.Quota) quota.record(outcome.retryAfterMs, outcome.confirmed)
            if (!capture.sending(destination, input)) return@launch
            if (ActiveProjection.driver !== sharing || current() !== destination || !consent.enabled()) {
                reset("Field or permission changed")
            } else if (outcome is SearchOutcome.Ready && outcome.origin == Origin.CLOUD && acceptsDraftCount(input, outcome.suggestions.size) && capture.complete(destination, input)) {
                cards = outcome.suggestions
                status = "Firebase · cloud"
                scheduleExpiry()
            } else if (outcome is SearchOutcome.Quota) {
                reset(quota.message + " · tap Suggest to retry")
            } else {
                val failure = outcome as? SearchOutcome.Unavailable
                reset(failure?.reason ?: "Unusable response")
                appCheckHelp = failure?.appCheckHelp == true
            }
            render()
        }
    }

    private fun acceptsDraftCount(input: SuggestionInput, size: Int): Boolean {
        val isExplicit = when (input) {
            is SuggestionInput.FieldText -> input.source in setOf("clipboard", "selection")
            is SuggestionInput.Screen -> input.selectedText != null
            else -> false
        }
        return if (isExplicit) size in 1..input.count else size == input.count
    }

    private fun cancelRewrite() {
        if (pendingRewrite != null) {
            pendingRewrite = null
            work?.cancel()
        }
    }

    private fun clearRewrites() {
        cancelRewrite()
        rewritten = null
        previewVariant = null
        rewriteCache.clear()
    }

    /** A rewrite reply can update only the selected card, source text and editor that requested it. */
    private fun rewrite(card: SearchSuggestion, option: RewriteOption) {
        val editor = current() ?: return
        val instruction = option.instruction ?: return
        val source = body(card)
        fun permitted() = selected === card && current() === editor && capture.phase == Phase.CARDS &&
            capture.owns(editor) && consent.enabled() && body(card) == source && options.all().contains(option)
        if (!option.enabled || pendingRewrite != null || !permitted()) return
        val key = source to instruction
        appCheckHelp = false
        val cached = rewriteCache[key]
        if (cached != null) {
            rewritten = cached; status = "Firebase · cloud"; render(); return
        }
        if (quota.remaining() > 0) return
        val input = SuggestionInput.Rewrite(source,instruction)
        pendingRewrite = input
        status = "Rewriting draft"
        render()
        work = scope.launch(Dispatchers.Main) {
            fun allowed() = pendingRewrite === input && permitted()
            val result = if (allowed() && quota.remaining() == 0L) requestSuggestions(input, ::allowed) else null
            if (result is SearchOutcome.Quota) quota.record(result.retryAfterMs, result.confirmed)
            if (pendingRewrite !== input) return@launch
            val stillAllowed = permitted()
            pendingRewrite = null
            if (current() !== editor || !consent.enabled() || !capture.owns(editor)) {
                reset("Field or permission changed")
            } else if (stillAllowed && result is SearchOutcome.Rewritten && validRewriteDraft(result.draft)) {
                rewritten = result.draft
                rewriteCache[key] = result.draft
                status = "Firebase · cloud"
            } else {
                val failure = result as? SearchOutcome.Unavailable
                status = if (result is SearchOutcome.Quota) quota.message else failure?.reason ?: "Rewrite unavailable"
                appCheckHelp = failure?.appCheckHelp == true
            }
            render()
        }
    }

    private fun insert(card: SearchSuggestion) {
        val destination = current() ?: return
        if (pendingRewrite != null || !consent.enabled() || capture.phase != Phase.CARDS || !capture.owns(destination) ||
            selected !== card || position.first < 0 || position.second < 0) return
        val connection = boundConnection ?: return
        val caret = position
        val source = selectedSource
        val draft = body(card)
        val replacing = caret.first != caret.second
        if (replacing != (source != null)) return
        if (source != null && ExplicitRewriteSources.selection(connection) {
            current() === destination && position == caret && consent.enabled()
        } != source) return
        val value = if (!replacing && caret.first > 0 && SentenceSpacing.enabled(this)) {
            try {
                val count = minOf(caret.first, 64)
                val before = connection.getTextBeforeCursor(count, 0)
                val after = connection.getTextAfterCursor(1, 0)
                if (before?.length == count && after?.length == 0) SentenceSpacing.join(before, draft) else draft
            } catch (_: RuntimeException) { draft }
        } else draft
        // Reading adjacent text calls the host. Revalidate immediately before consuming the insert.
        if (selected !== card || body(card) != draft || pendingRewrite != null || current() !== destination || position != caret || !consent.enabled() ||
            !capture.consumeInsert(destination)) return
        reset("")
        status = if (try { connection.commitText(value, 1) } catch (_: RuntimeException) { false }) "Inserted" else "Insertion unavailable"
        render()
    }
    private data class ReturnAction(val label: String, val id: Int? = null)

    private fun returnAction(info: EditorInfo): ReturnAction? {
        if (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) return ReturnAction("Return")
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return null
        val custom = info.actionLabel?.toString()?.trim()
        if (!custom.isNullOrEmpty()) {
            return if (info.actionId != 0) ReturnAction("Return · $custom", info.actionId) else null
        }
        val id = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val label = when (id) {
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_PREVIOUS -> "Previous"
            EditorInfo.IME_ACTION_DONE -> "Done"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_SEND -> "Send"
            else -> return null
        }
        return ReturnAction("Return · $label", id)
    }

    /** Return ends pending suggestion work, then rechecks the host's current action before invoking it. */
    private fun pressReturn(editor: EditorSession, action: ReturnAction) {
        fun stillCurrent() = currentLocalEditor() === editor && boundInfo?.let(::returnAction) == action
        if (!stillCurrent()) return
        val connection = boundConnection ?: return
        clearVoice()
        reset("")
        if (stillCurrent()) {
            val handled = try {
                if (action.id == null) connection.commitText("\n", 1) else connection.performEditorAction(action.id)
            } catch (_: RuntimeException) { false }
            if (!handled && currentLocalEditor() === editor) status = "Return unavailable"
        }
        render()
    }
    private fun body(card: SearchSuggestion): String = when (previewVariant) {
        1 -> card.firstVariant ?: card.textAt(length)
        2 -> card.secondVariant ?: card.textAt(length)
        else -> rewritten ?: card.textAt(length)
    }

    private fun render() {
        val layout = panel ?: return
        val row = toolbar ?: return
        val pinned = rightKeys ?: return
        val colors = style ?: return
        layout.removeAllViews()
        fun label(value: String) = layout.addView(TextView(this).apply {
            text = value; textSize = 16f; setTextColor(colors.ink)
            setPadding(colors.dp(6), colors.dp(3), colors.dp(6), colors.dp(3))
        })
        fun cardAction(title: String, run: () -> Unit) {
            layout.addView(Button(this).apply {
                text = title; isAllCaps = false; contentDescription = title
                setTextColor(colors.ink)
                minimumHeight = colors.dp(48)
                setPadding(colors.dp(10), colors.dp(6), colors.dp(10), colors.dp(6))
                backgroundTintList = null
                background = colors.insetFace()
                setOnClickListener { run() }
            })
        }
        val sharing = ActiveProjection.driver
        val destination = session
        val cloudOn = consent.enabled()
        if (!cloudOn && voice?.dictate == false) {
            clearVoice()
            voiceMessage("Cloud suggestions are off")
        }
        val spoken = voice
        val waitingForQuota = quota.remaining()
        main.removeCallbacks(refreshQuotaControls)
        if (waitingForQuota > 0) main.postDelayed(refreshQuotaControls, minOf(waitingForQuota,86_400_000L))
        val busy = capture.phase == Phase.PICKING || capture.phase == Phase.SENDING || pendingRewrite != null
        val cancel = busy || spoken != null
        fun cancelAction() {
            if (pendingRewrite != null) { cancelRewrite(); status = "Rewrite canceled" }
            else { clearVoice(); reset("") }
            render()
        }

        colors.tool(row, 0, ToolIcon.BUBBLE, "Floating keyboard switcher", true,
            active = FloatingSwitch.isEnabled(this), screenToggle = true) {
            toggleFloating()
            render()
        }
        row.getChildAt(0).setOnLongClickListener {
            val switched = try { switchPrevious() } catch (_: RuntimeException) { false }
            if (!switched) showPicker()
            true
        }
        val mode = suggestionMode
        val modeEditor = current()
        val mayPickMode = modeEditor != null && !busy && spoken == null && tourStep == null
        if (!mayPickMode) modePickerOpen = false
        colors.tool(row, 1, modeIcon(mode), "Suggestion mode: ${suggestionAction(mode)}",
            mayPickMode, active = modePickerOpen, owner = mode) {
            if (modeEditor != null && current() === modeEditor) {
                modePickerOpen = !modePickerOpen
                render()
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            row.getChildAt(1).stateDescription = if (modePickerOpen) "Choices expanded" else "Choices collapsed"
        }
        colors.tool(row, 2, ToolIcon.GEAR, "Settings", !busy && spoken == null, owner = destination) {
            open(TestSetupActivity::class.java)
        }
        row.getChildAt(2).setOnLongClickListener {
            if (!busy && spoken == null && tourStep == null) openPrompt(destination)
            true
        }
        if (FieldDictation.enabled(this)) {
            colors.tool(row, 3, ToolIcon.MIC, "Dictate into field",
                destination != null && !busy && spoken == null && tourStep == null, owner = destination) {
                if (destination != null) startVoice(destination, dictate = true)
            }
        } else if (row.childCount > 3) row.removeViewAt(3)
        val editor = localEditor
        val enter = if (editor != null) boundInfo?.let(::returnAction) else null
        colors.tool(pinned, 0, ToolIcon.RETURN, enter?.label ?: "Return", enter != null, owner = editor) {
            if (editor != null && enter != null) pressReturn(editor, enter)
        }
        colors.tool(pinned, 1, if (sharing == null) ToolIcon.SCREEN else ToolIcon.STOP_SCREEN,
            if (sharing == null) "Use screen" else "Stop screen sharing",
            sharing != null || destination != null && !busy && spoken == null, active = sharing != null, screenToggle = true, owner = sharing ?: destination) {
            if (sharing != null) sharing.stopSharing() else if (current() === destination) captureWindow()
        }
        when {
            cancel -> colors.tool(pinned, 2, ToolIcon.CANCEL, "Cancel", true, owner = spoken ?: destination) { cancelAction() }
            !cloudOn -> colors.tool(pinned, 2, ToolIcon.CLOUD_SETTINGS, "Cloud settings", destination != null) {
                open(TestSetupActivity::class.java)
            }
            else -> colors.tool(pinned, 2, if (mode == SuggestionMode.SUGGEST) ToolIcon.SUGGEST else modeIcon(mode),
                suggestionAction(mode), destination != null && waitingForQuota == 0L, owner = spoken ?: destination,
                primary = destination != null && waitingForQuota == 0L && cards.isEmpty()) {
                if (destination == null || current() !== destination || !consent.enabled()) return@tool
                when {
                    mode != SuggestionMode.SUGGEST -> suggestExplicit(destination, mode, sharing)
                    sharing != null && sharing === ActiveProjection.driver -> captureWindow(sendTo = destination)
                    sharing == null -> suggestFromField(destination)
                }
            }
        }

        val keys = listOf(pinned.getChildAt(2), pinned.getChildAt(1), pinned.getChildAt(0), row.getChildAt(2), row.getChildAt(0))
        val step = tourStep
        keys.forEachIndexed { index, key -> key.alpha = if (step == null || index == step) 1f else 0.40f }
        if (step != null && destination != null) {
            keys.forEach { key ->
                key.setOnClickListener { }; key.setOnLongClickListener { true }
                key.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            KeyboardTour.show(layout, colors, step,
                next = { tourStep = if (step == keys.lastIndex) null else step + 1; render() },
                skip = { tourStep = null; render() })
            return
        }
        keys.forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO }
        if (destination == null) {
            val pkg = boundInfo?.packageName
            label(if (pkg != null && !appPolicy.allows(pkg)) "Suggestions are off for this app" else "Suggestions unavailable for this editor")
            return
        }
        if (modePickerOpen && modeEditor != null) {
            lateinit var picker: LinearLayout
            picker = createSuggestionModePickerContent(this, mode) { next ->
                if (modePickerOpen && picker.parent === layout && current() === modeEditor) {
                    chooseSuggestionMode(next)
                }
            }
            layout.addView(picker)
            (layout.parent as? ScrollView)?.scrollTo(0, 0)
            return
        }
        if (spoken != null) {
            label(if (spoken.dictate) "Listening for dictation" else "Editing prompt")
            return
        }
        if (waitingForQuota > 0 && cloudOn) label(quota.message + " · retry after the cooldown")
        else if (status.isNotBlank()) label(status)
        if (appCheckHelp) cardAction("App Check help") {
            startActivity(Intent(this, TestSetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(TestSetupActivity.SHOW_HELP, true))
        }
        if (capture.phase == Phase.PICKING) label(if (sharing == null) "Waiting for Android screen sharing" else "Getting screen")
        if (capture.phase != Phase.CARDS) return
        val choice = selected
        if (choice == null) {
            cards.forEach { card -> cardAction(card.teaser) {
                if (cards.any { it === card } && current()?.let(capture::owns) == true) {
                    clearRewrites(); selected = card; length = 1; render()
                }
            } }
        } else {
            label(body(choice))
            val controls = PreviewActions(this)
            layout.addView(controls)
            fun nextAction(title: String, icon: ToolIcon, enabled: Boolean = true, run: () -> Unit) {
                controls.addView(PreviewButton(this, colors, title, icon, icon == ToolIcon.INSERT, enabled).apply {
                    setOnClickListener { if (isEnabled && controls.parent === layout && selected === choice) run() }
                })
            }
            val enabled = options.all().filter { it.enabled }
            val localLengths = pendingRewrite == null && rewritten == null
            nextAction("Back", ToolIcon.BACK) {
                clearRewrites(); selected = null; status = "Firebase · cloud"; appCheckHelp = false; render()
            }
            val pair = choice.pair
            if (pair != null && pair != RewritePair.LENGTH) {
                nextAction(pair.first.label, ToolIcon.SHORTER, choice.firstVariant != null && previewVariant != 1) {
                    previewVariant = 1; render()
                }
                nextAction(pair.second.label, ToolIcon.LONGER, choice.secondVariant != null && previewVariant != 2) {
                    previewVariant = 2; render()
                }
                nextAction("Insert", ToolIcon.INSERT) { insert(choice) }
                if (previewVariant != null) cardAction("Original") { previewVariant = null; render() }
                return
            }
            if (pair != null || enabled.any { it.id == "shorter" })
                nextAction("Shorter", ToolIcon.SHORTER, localLengths && length > choice.shortestIndex) { length--; render() }
            if (pair != null || enabled.any { it.id == "longer" })
                nextAction("Longer", ToolIcon.LONGER, localLengths && length < choice.longestIndex) { length++; render() }
            nextAction("Insert", ToolIcon.INSERT, pendingRewrite == null) { insert(choice) }
            val styles = if (pair == null) enabled.filter { !it.local } else emptyList()
            if (styles.isNotEmpty() || rewritten != null) {
                val strip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = true }
                val buttons = LinearLayout(this)
                strip.addView(buttons)
                layout.addView(strip)
                fun styleButton(title: String, icon: ToolIcon, available: Boolean, onTap: () -> Unit) {
                    buttons.addView(Button(this).apply {
                        text = title; contentDescription = title; tooltipText = title; isAllCaps = false
                        isEnabled = available; setSingleLine(true); minHeight = colors.dp(52); textSize = 15f
                        backgroundTintList = null; background = colors.insetFace()
                        setTextColor(colors.actionInk(false,available)); colors.leading(this,icon,false,available)
                        setPadding(colors.dp(12),colors.dp(5),colors.dp(12),colors.dp(5))
                        setOnClickListener { if (isEnabled && strip.parent === layout && selected === choice) onTap() }
                    })
                }
                if (rewritten != null) styleButton("Original", ToolIcon.BACK, pendingRewrite == null) {
                    rewritten = null; status = "Firebase · cloud"; appCheckHelp = false; render()
                }
                for (option in styles) {
                    val cached = rewriteCache.containsKey(body(choice) to option.instruction)
                    styleButton(option.label, ToolIcon.PENCIL, cloudOn && pendingRewrite == null && (waitingForQuota == 0L || cached)) {
                        rewrite(choice,option)
                    }
                }
            }
        }
    }
    private fun editorSettingsTaskFlags() = Intent.FLAG_ACTIVITY_NEW_TASK or
        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS

    private fun open(type: Class<*>) {
        reset("")
        startActivity(Intent(this, type).addFlags(editorSettingsTaskFlags()))
    }
}
