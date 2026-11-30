package dev.suggestanywhere.localtest

import android.app.Activity
import android.content.ClipDescription
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.suggestanywhere.firebase.Origin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Android PROCESS_TEXT sends only the selection. This activity never binds to the caller's editor. */
internal data class ProcessTextRewriteSource(val text: String, val canReplace: Boolean) {
    companion object {
        fun fromIntent(intent: Intent, callerAllowed: Boolean): ProcessTextRewriteSource? {
            if (!callerAllowed || intent.action != Intent.ACTION_PROCESS_TEXT ||
                intent.type != ClipDescription.MIMETYPE_TEXT_PLAIN || intent.data != null ||
                intent.clipData != null || intent.selector != null || intent.flags and URI_GRANTS != 0) return null
            return try {
                val source = ExplicitRewriteSources.boundedText(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))
                    ?: return null
                // Missing or malformed values are read-only by default.
                @Suppress("DEPRECATION")
                val explicitlyWritable = intent.extras?.get(Intent.EXTRA_PROCESS_TEXT_READONLY) == false
                ProcessTextRewriteSource(source, explicitlyWritable)
            } catch (_: RuntimeException) { null }
        }

        private const val URI_GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    }
}

class RewriteSelectedTextActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val consent by lazy { CloudConsent(this) }
    private val apps by lazy { SuggestionApps(this) }
    private val cloud by lazy { FirebaseScreenSuggestions(this) }
    internal var rewriteRequest: suspend (SuggestionInput.FieldText, () -> Boolean) -> SearchOutcome =
        { input, stillCurrent -> cloud.request(input, stillCurrent) }
    internal var rewriteQuota = CloudQuota.device
    private var source: ProcessTextRewriteSource? = null
    private var caller: String? = null
    private var draft: String? = null
    private var job: Job? = null
    private var resumed = false
    private lateinit var status: TextView
    private lateinit var originalText: TextView
    private lateinit var preview: TextView
    private lateinit var submit: Button
    private lateinit var replace: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        caller = callingActivity?.packageName
        val original = if (savedInstanceState == null) {
            ProcessTextRewriteSource.fromIntent(intent, callerAllowed())
        } else null
        // Keep the original payload out of subsequent Activity intent reads or UI state.
        setIntent(Intent())
        // The input or reply is never restored from saved state or shared storage.
        if (original == null) { finish(); return }
        source = original

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (16 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        val scroll = ScrollView(this).apply { addView(list) }
        setContentView(scroll)
        fun text(value: String) = TextView(this).apply {
            this.text = value
            isSaveEnabled = false
            list.addView(this)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            this.text = value
            setOnClickListener { action() }
            list.addView(this)
        }
        text("Selected text")
        originalText = text(original.text)
        status = text(if (!consent.enabled()) "Enable cloud suggestions in Suggest Anywhere first."
            else if (original.canReplace) "Only this selection will be sent to Firebase. No screen access."
            else "Preview only. This app does not allow replacing its selection. No screen access.")
        preview = text("")
        submit = button("Rewrite with Firebase") { requestRewrite() }
        submit.isEnabled = consent.enabled()
        replace = button("Replace selection") { returnRewrite() }
        replace.isEnabled = false
        if (!original.canReplace) replace.visibility = android.view.View.GONE
        button("Close") { finish() }
    }

    private fun callerAllowed(): Boolean = caller?.let { it == callingActivity?.packageName && apps.allows(it) } == true
    private fun allowed(input: ProcessTextRewriteSource): Boolean =
        resumed && !isFinishing && source === input && callerAllowed() && consent.enabled()

    private fun requestRewrite() {
        val input = source ?: return
        if (!allowed(input) || job?.isActive == true) return
        draft = null
        preview.text = ""
        replace.isEnabled = false
        submit.isEnabled = false
        status.text = "Rewriting…"
        job = scope.launch {
            val result = rewriteRequest(SuggestionInput.FieldText(
                text = input.text, count = 1, source = "selection",
                steering = "Rewrite only the selected text for clarity and concision. Preserve meaning, facts, language and voice.",
            )) { allowed(input) }
            if (!allowed(input)) return@launch
            val quota = rewriteQuota
            if (result is SearchOutcome.Quota) quota.record(result.retryAfterMs, result.confirmed)
            submit.isEnabled = true
            when (result) {
                is SearchOutcome.Ready -> {
                    val rewritten = result.suggestions.singleOrNull()?.query
                        ?.takeIf { result.origin == Origin.CLOUD && validRewriteDraft(it) }
                    draft = rewritten
                    preview.text = rewritten.orEmpty()
                    status.text = when {
                        rewritten == null -> "No usable rewrite returned."
                        input.canReplace -> "Review before replacing the selection."
                        else -> "Rewrite preview"
                    }
                    replace.isEnabled = input.canReplace && rewritten != null
                }
                is SearchOutcome.Quota -> status.text = quota.message
                is SearchOutcome.Unavailable -> status.text = result.reason
                else -> status.text = "No usable rewrite returned."
            }
        }
    }

    private fun returnRewrite() {
        val input = source ?: return
        val result = draft ?: return
        if (!allowed(input) || !input.canReplace || !validRewriteDraft(result)) return
        setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, result))
        finish()
    }

    override fun onResume() { super.onResume(); resumed = true }

    override fun onPause() {
        resumed = false
        clear()
        if (!isFinishing) finish()
        super.onPause()
    }

    override fun onDestroy() { clear(); scope.cancel(); super.onDestroy() }

    private fun clear() {
        job?.cancel()
        job = null
        source = null
        caller = null
        draft = null
        if (::originalText.isInitialized) originalText.text = ""
        if (::preview.isInitialized) preview.text = ""
    }
}
