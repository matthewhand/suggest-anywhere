package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.WindowManager

/** Runs the Android recognizer for one IME request; the originating IME owns insertion of its result. */
class FieldDictationActivity : Activity() {
    private val id get() = intent.getLongExtra(VoiceRecognition.EXTRA_REQUEST, -1L)
    private var launched = false
    private var explanation: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        if (!VoiceRecognition.pending(id)) { finish(); return }
        VoiceRecognition.attach(id) { finishActivity(SPEAK); finish() }
        launched = state?.getBoolean("launched") == true
        if (launched) return
        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getBoolean("direct_dictation_disclosed", false)) launchRecognizer()
        else explanation = AlertDialog.Builder(this)
            .setTitle("Dictate into this field?")
            .setMessage("Your Android speech provider may process audio online. Finishing dictation inserts its transcript into the original field. Suggest Anywhere does not save the transcript or send it to Firebase.")
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setPositiveButton("Speak") { _, _ ->
                if (VoiceRecognition.pending(id)) {
                    prefs.edit().putBoolean("direct_dictation_disclosed", true).apply()
                    launchRecognizer()
                } else finish()
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun launchRecognizer() {
        val recognize = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Dictate into field")
        try {
            startActivityForResult(recognize, SPEAK)
            launched = true
        } catch (_: ActivityNotFoundException) {
            closeWith("Speech recognition unavailable")
        } catch (_: SecurityException) {
            closeWith("Speech recognition permission denied")
        }
    }

    private fun closeWith(message: String) {
        VoiceRecognition.deliver(id, VoiceResult.Closed(message))
        finish()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != SPEAK || !launched || !VoiceRecognition.pending(id)) return
        launched = false
        if (result != RESULT_OK) {
            closeWith(when (result) {
                RESULT_CANCELED -> "Dictation canceled"
                RecognizerIntent.RESULT_AUDIO_ERROR -> "Audio unavailable · check microphone access"
                RecognizerIntent.RESULT_NO_MATCH -> "No speech recognized"
                else -> "Speech recognition unavailable"
            })
            return
        }
        val hypothesis = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (hypothesis.isNullOrBlank()) {
            closeWith("No speech recognized")
        } else {
            VoiceRecognition.deliver(id, VoiceResult.Transcript(hypothesis))
            finish()
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("launched", launched)
        super.onSaveInstanceState(state)
    }

    override fun onDestroy() {
        explanation?.dismiss()
        if (!isChangingConfigurations) VoiceRecognition.deliver(id, VoiceResult.Closed("Dictation canceled"))
        super.onDestroy()
    }

    private companion object { const val SPEAK = 61 }
}

internal object FieldDictation {
    private fun settings(context: android.content.Context) =
        context.getSharedPreferences("field_dictation",android.content.Context.MODE_PRIVATE)
    fun enabled(context: android.content.Context) = settings(context).getBoolean("show_button", false)
    fun setEnabled(context: android.content.Context, enabled: Boolean) {
        settings(context).edit().putBoolean("show_button", enabled).apply()
    }
}
