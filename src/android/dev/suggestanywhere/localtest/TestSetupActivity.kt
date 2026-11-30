package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlinx.coroutines.*

class TestSetupActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    companion object { internal const val SHOW_HELP = "show_app_check_help" }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val consent = CloudConsent(this)
        val cloud = FirebaseScreenSuggestions(this)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val info = TextView(this)
        val help = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (intent.getBooleanExtra(SHOW_HELP, false)) android.view.View.VISIBLE else android.view.View.GONE
            addView(TextView(this@TestSetupActivity).apply {
                text = "Private build · App Check setup\n1. Tap Check App Check to initialize this installation.\n" +
                    "2. Privately find this installation’s debug token in Android Studio Logcat or ADB logs.\n" +
                    "3. In Firebase Console, open App Check → Apps → this Android app → Manage debug tokens and register it.\n" +
                    "4. Tap Check App Check again. Keep the token private."
            })
            addView(Button(this@TestSetupActivity).apply {
                text = "Google’s App Check guide"; isAllCaps = false
                setOnClickListener {
                    try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://firebase.google.com/docs/app-check/android/debug-provider"))) }
                    catch (_: android.content.ActivityNotFoundException) { info.text = "No browser available" }
                }
            })
        }
        val toggle = CheckBox(this).apply {
            text = "Allow Firebase cloud suggestions"
            isChecked = consent.enabled()
            setOnClickListener {
                if (!isChecked) { consent.permit(false); isChecked = consent.enabled(); return@setOnClickListener }
                isChecked = false
                AlertDialog.Builder(this@TestSetupActivity).setTitle("Allow cloud suggestions?")
                    .setMessage("Suggest sends your saved prompt to Google through Firebase AI. A one-use spoken prompt includes its transcript and the current field text when you finish speaking from a keyboard-opened prompt editor. Without screen sharing, tapping Suggest also includes current field text if present. With Android screen sharing, Suggest sends a fresh image of your entire display. Field text and images may contain sensitive information. Other apps and notifications may be visible. Sharing lasts until you or Android stop it. You can turn cloud suggestions off here.")
                    .setNegativeButton("Keep off", null).setPositiveButton("Allow") { _, _ ->
                        consent.permit(true); isChecked = consent.enabled()
                    }.show()
            }
        }
        fun action(label: String, run: (Button) -> Unit) {
            layout.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { run(this) } })
        }
        val style = KeyboardStyle(this)
        layout.setPadding(style.dp(16),style.dp(12),style.dp(16),style.dp(12))
        fun heading(title: String, size: Float) {
            layout.addView(TextView(this).apply {
                text = title; textSize = size; setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setPadding(0,style.dp(10),0,style.dp(4))
                androidx.core.view.ViewCompat.setAccessibilityHeading(this,true)
            })
        }
        heading("Suggest Anywhere settings",24f)
        layout.addView(TextView(this).apply { text = "Adjust writing behavior, cloud access and device verification." })
        heading("Keyboard behavior",18f)
        layout.addView(CheckBox(this).apply {
            text = "Add sentence punctuation and spacing on Insert"
            isChecked = SentenceSpacing.enabled(this@TestSetupActivity)
            setOnCheckedChangeListener { _, enabled -> SentenceSpacing.setEnabled(this@TestSetupActivity, enabled) }
        })
        layout.addView(CheckBox(this).apply {
            text = "Show dictation button"
            isChecked = FieldDictation.enabled(this@TestSetupActivity)
            setOnCheckedChangeListener { _, value -> FieldDictation.setEnabled(this@TestSetupActivity,value) }
        })
        val count = SuggestionCount(this)
        action("Suggestion count · " + count.read()) { button ->
            AlertDialog.Builder(this).setTitle("Suggestion count")
                .setSingleChoiceItems((1..5).map(Int::toString).toTypedArray(), count.read()-1) { dialog, index ->
                    count.save(index+1); button.text = "Suggestion count · " + count.read(); dialog.dismiss()
                }.setNegativeButton("Cancel", null).show()
        }
        action("Rewrite buttons") { startActivity(Intent(this, RewriteSettingsActivity::class.java)) }
        action("Edit prompt") { startActivity(Intent(this, PromptSettingsActivity::class.java)) }
        action("Suggestion apps") { startActivity(Intent(this, AppFilterActivity::class.java)) }
        action("Keyboard settings") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        action("Replay keyboard tour") {
            KeyboardTour.replay(this); info.text = "Tour ready for the next time the keyboard opens"
        }
        action("Switch keyboard") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        action("Try on-device suggestions") { startActivity(Intent(this, NanoDraftActivity::class.java)) }
        heading("Cloud and privacy",18f)
        layout.addView(toggle)
        action("Check local config") { info.text = cloud.localConfigStatus() }
        heading("App Check",18f)
        layout.addView(TextView(this).apply { text = "App Check provider · Developer token" })
        action("Check App Check") { button ->
            button.isEnabled = false
            scope.launch {
                try {
                    val result = cloud.prepareAppCheck()
                    info.text = result
                    help.visibility = if (Attestation.entries.any { it != Attestation.READY && it.message == result })
                        android.view.View.VISIBLE else android.view.View.GONE
                } finally { button.isEnabled = true }
            }
        }
        layout.addView(info)
        layout.addView(help)
        setSettingsContent(ScrollView(this).apply { addView(layout) })
    }
}
