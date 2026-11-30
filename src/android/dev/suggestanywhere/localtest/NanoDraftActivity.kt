package dev.suggestanywhere.localtest

import android.app.Activity
import android.os.Bundle
import android.text.InputFilter
import android.view.WindowManager
import android.widget.*
import dev.suggestanywhere.firebase.Origin
import kotlinx.coroutines.*

/** AICore needs this app in the foreground; external app keyboard sessions are unchanged. */
class NanoDraftActivity : Activity() {
    private val engine by lazy { FirebaseScreenSuggestions(this) }
    // Host QA substitutes only the provider calls; activity, routing and consent stay real.
    internal var draftLocal: suspend (SuggestionInput.FieldText) -> SearchOutcome = { engine.draftOnDevice(it) }
    internal var draftCloud: suspend (SuggestionInput.FieldText, () -> Boolean) -> SearchOutcome =
        { input, stillCurrent -> engine.request(input, stillCurrent) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pending: Job? = null
    private var foreground = false

    override fun onResume() { super.onResume(); foreground = true }
    // AICore runs with this app in front; leaving also revokes any pending cloud retry.
    override fun onPause() { foreground = false; pending?.cancel(); super.onPause() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val consent = CloudConsent(this)
        val countSetting = SuggestionCount(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = KeyboardStyle(this@NanoDraftActivity).dp(16)
            setPadding(pad, pad, pad, pad)
            isFocusableInTouchMode = true
        }
        val context = EditText(this).apply {
            hint = "Enter draft context"
            setText("Plan a rainy-day museum outing.")
            filters = arrayOf(InputFilter.LengthFilter(600))
            // Drafts and context are not persisted when this screen is recreated.
            isSaveEnabled = false
        }
        val useCloud = CheckBox(this).apply {
            text = "If needed, send this text and my prompt to Firebase cloud"
            isEnabled = consent.enabled()
        }
        val result = TextView(this).apply { setTextIsSelectable(true) }
        val generate = Button(this).apply { text = "Get suggestions"; isAllCaps = false }
        val prepare = Button(this).apply { text = "Check or download Gemini Nano"; isAllCaps = false }
        fun begin(status: String, work: suspend () -> String) {
            if (!foreground || pending?.isActive == true) return
            generate.isEnabled = false
            prepare.isEnabled = false
            context.isEnabled = false
            useCloud.isEnabled = false
            result.text = status
            pending = scope.launch {
                try {
                    val outcome = work()
                    if (foreground) result.text = outcome
                } finally {
                    generate.isEnabled = true
                    prepare.isEnabled = true
                    context.isEnabled = true
                    useCloud.isEnabled = consent.enabled()
                }
            }
        }
        prepare.setOnClickListener { begin("Checking the local model…") { engine.prepareNano() } }
        generate.setOnClickListener {
            val prompt = context.text.toString().trim()
            if (prompt.isBlank()) { result.text = "Enter some draft context first"; return@setOnClickListener }
            val count = countSetting.read()
            val input = SuggestionInput.FieldText(prompt, count = count)
            // Snapshot the per-request choice, but recheck the global consent at dispatch.
            val fallback = useCloud.isChecked
            begin("Trying Gemini Nano on this device…") {
                val outcome = draftLocalFirst(
                    count = count,
                    allowCloud = { fallback && consent.enabled() },
                    stillCurrent = { foreground },
                    device = { draftLocal(input) },
                    cloud = { draftCloud(input) { foreground && fallback && consent.enabled() } },
                )
                when (outcome) {
                    is SearchOutcome.Ready -> {
                        val label = if (outcome.origin == Origin.ON_DEVICE) "Gemini Nano · on this device" else "Firebase · cloud fallback"
                        label + "\n\n" + outcome.suggestions.joinToString("\n\n") { it.query }
                    }
                    is SearchOutcome.Quota -> "Firebase cloud quota reached"
                    is SearchOutcome.Unavailable -> outcome.reason
                    is SearchOutcome.Rewritten -> "No usable suggestions"
                }
            }
        }
        layout.addView(TextView(this).apply { text = "Try on-device suggestions"; textSize = 24f })
        layout.addView(TextView(this).apply { text = "This screen tries Gemini Nano first. It does not capture the display." })
        layout.addView(context)
        layout.addView(useCloud)
        layout.addView(generate)
        layout.addView(prepare)
        layout.addView(result)
        setSettingsContent(ScrollView(this).apply { addView(layout) })
    }
}
