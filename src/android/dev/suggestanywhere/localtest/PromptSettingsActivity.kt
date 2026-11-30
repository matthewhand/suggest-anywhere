package dev.suggestanywhere.localtest

import android.app.AlertDialog
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.ScrollView
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.suggestanywhere.firebase.Instruction

/** Edits the saved instruction or returns a one-shot spoken instruction to the originating IME. */
class PromptSettingsActivity : Activity() {
    private val origin get() = intent.getLongExtra(VoiceRecognition.EXTRA_REQUEST, -1)
    private lateinit var draft: EditText
    private lateinit var message: TextView
    private var listening = false
    private var disclosure: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val saved = GlobalPrompt(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            isFocusableInTouchMode = true
        }
        layout.addView(TextView(this).apply {
            text = "Suggestion steering"
            textSize = 22f
        })
        layout.addView(TextView(this).apply {
            text = "Save for the next Firebase request you start. Firebase receives the instruction with that request. " +
                "Opening settings clears the selected screen."
        })
        draft = EditText(this).apply {
            id = DRAFT_ID
            hint = "What should the keyboard help you write?"
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter.LengthFilter(500))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            minLines = 3
            setText(saved.customInstruction() ?: Instruction.Default.text)
        }
        layout.addView(draft)
        fun button(label: String, onTap: () -> Unit): Button = Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { onTap() }
            }.also(layout::addView)
        listening = state?.getBoolean("listening") == true
        message = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val mic = button("Speak a prompt") { speak() }
        mic.contentDescription = "Speak a prompt"
        mic.tooltipText = "Record or re-record the instruction"
        val colors = KeyboardStyle(this)
        mic.setCompoundDrawablesRelativeWithIntrinsicBounds(colors.glyph(ToolIcon.MIC, 20), null, null, null)
        mic.compoundDrawablePadding = colors.dp(8)
        mic.minHeight = colors.dp(48)
        layout.addView(message)
        button("Recent prompts ▾") {
            val history = saved.recents()
            val picker = AlertDialog.Builder(this).setTitle("Recent prompts").setNegativeButton("Close", null)
            if (history.isEmpty()) picker.setMessage("No recent prompts yet. Save or record a prompt to add it here.")
            else {
                val active = saved.customInstruction() ?: Instruction.Default.text
                picker.setSingleChoiceItems(history.toTypedArray(),history.indexOf(active)) { dialog, index ->
                    val value = history[index]
                    if (saved.selectRecent(value)) {
                        draft.setText(value); draft.setSelection(draft.length()); draft.error = null; message.text = "Prompt selected"
                    }
                    dialog.dismiss()
                }
                picker.setNeutralButton("Clear history") { _,_ -> saved.clearHistory(); message.text = "Prompt history cleared" }
            }
            picker.show()
        }.contentDescription = "Recent prompts"
        button("Save") {
            if (saved.save(draft.text.toString())) finish()
            else draft.error = "Enter a short instruction or use Reset"
        }
        button("Advanced prompt") { editAdvanced(saved) }
        button("Cancel") { finish() }
        button("Reset") {
            draft.setText(Instruction.Default.text)
            draft.error = null
        }
        button("Switch keyboard") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        button("Keyboard settings") { startActivity(Intent(this, TestSetupActivity::class.java)) }
        setSettingsContent(ScrollView(this).apply { addView(layout) })
        if (state == null) layout.requestFocus()
    }

    private fun editAdvanced(saved: GlobalPrompt) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        panel.addView(TextView(this).apply {
            text = "Optional template. Affects cloud suggestions, not the response format. " +
                "Variables: {count}, {steering}, {screenAttached}, {contextSource}, " +
                "{firstLabel}, {firstInstruction}, {secondLabel}, {secondInstruction}."
        })
        val editor = EditText(this).apply {
            hint = "Cloud prompt template"
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(2000))
            minLines = 5
            setText(saved.advancedTemplate() ?: GlobalPrompt.DEFAULT_ADVANCED)
        }
        panel.addView(editor)
        val dialog = AlertDialog.Builder(this).setTitle("Advanced prompt")
            .setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Use simple") { _, _ ->
                saved.saveAdvanced(null)
                message.text = "Using simple steering"
            }
            .setPositiveButton("Save template", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (!saved.saveAdvanced(editor.text.toString())) editor.error = "Use only the variables shown above"
            else { message.text = "Advanced prompt saved"; dialog.dismiss() }
        }
    }

    private fun speak() {
        if (listening) return
        val preferences = getPreferences(MODE_PRIVATE)
        val disclosureKey = if (origin >= 0) "speech_generate_history_disclosed" else "speech_edit_history_disclosed"
        if (preferences.getBoolean(disclosureKey, false)) { recognize(); return }
        disclosure = AlertDialog.Builder(this).setTitle("Speak a suggestion prompt?")
            .setMessage(if (origin >= 0) "Your speech provider may process audio online. When you finish, the keyboard returns to your original field and sends the transcript, saved instruction and field text to Firebase for one suggestion request. The transcript is kept in Recent prompts on this device until cleared. The screen is excluded."
                else "Your Android speech provider may process audio online. Your transcript stays editable and is kept in Recent prompts on this device until cleared. Tap Save to make it your active instruction.")
            .setNegativeButton("Cancel", null).setPositiveButton("Speak") { _, _ ->
                preferences.edit().putBoolean(disclosureKey, true).apply()
                recognize()
            }.show()
    }

    private fun recognize() {
        val action = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak a suggestion prompt")
        try { startActivityForResult(action, SPEAK); listening = true }
        catch (_: ActivityNotFoundException) { message.text = "Speech recognition unavailable" }
        catch (_: SecurityException) { message.text = "Speech recognition permission denied" }
    }
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != SPEAK || !listening) return
        listening = false
        if (result != RESULT_OK) {
            message.text = when (result) {
                RESULT_CANCELED -> "Voice prompt canceled"
                RecognizerIntent.RESULT_AUDIO_ERROR -> "Audio unavailable · check microphone access"
                RecognizerIntent.RESULT_NO_MATCH -> "No speech recognized"
                else -> "Speech recognition unavailable"
            }
            return
        }
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        val value = text?.let(Instruction::fromDraft)
        if (value == null) {
            message.text = if (text.isNullOrBlank()) "No speech recognized" else "Voice prompt is too long"
        } else {
            // Recording updates recent history; it does not replace the saved instruction.
            GlobalPrompt(this).rememberRecording(value.text)
            draft.setText(value.text); draft.setSelection(draft.length()); draft.error = null
            if (origin < 0) {
                message.text = "Prompt updated"
            } else if (VoiceRecognition.pending(origin) && CloudConsent(this).enabled()) {
                VoiceRecognition.deliver(origin, VoiceResult.Transcript(value.text))
                finish()
            } else {
                message.text = "Suggestions unavailable · return to the original field"
            }
        }
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("listening",listening)
        super.onSaveInstanceState(state)
    }
    override fun onDestroy() {
        disclosure?.dismiss()
        if (!isChangingConfigurations) VoiceRecognition.deliver(origin, VoiceResult.Dismissed)
        super.onDestroy()
    }
    companion object { internal const val DRAFT_ID = 0x1420; private const val SPEAK = 61 }
}
