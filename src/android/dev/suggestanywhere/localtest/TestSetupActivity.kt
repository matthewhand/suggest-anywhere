package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlinx.coroutines.*

class TestSetupActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var floatingToggle: CheckBox? = null
    override fun onResume() {
        super.onResume()
        FloatingSwitch.resume(this)
        floatingToggle?.isChecked = FloatingSwitch.isEnabled(this)
    }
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
                    .setMessage("Suggest sends your saved prompt to Google through Firebase AI. A one-use spoken prompt includes its transcript and the current field text when you finish speaking from a keyboard-opened prompt editor. Without screen sharing, tapping Suggest also includes current field text if present. Rewrite selection and Rewrite clipboard send the text you explicitly choose. With Android screen sharing, Suggest sends a fresh image of your entire display. Field text and images may contain sensitive information. Other apps and notifications may be visible. Sharing lasts until you or Android stop it. You can turn cloud suggestions off here.")
                    .setNegativeButton("Keep off", null).setPositiveButton("Allow") { _, _ ->
                        consent.permit(true); isChecked = consent.enabled()
                    }.show()
            }
        }
        val style = KeyboardStyle(this)
        val night = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val panel = if (night) 0xff262d34.toInt() else 0xffffffff.toInt()
        val divider = if (night) 0xff3a464f.toInt() else 0xffe2e8ec.toInt()
        val accent = if (night) 0xffa2cef5.toInt() else 0xff215c91.toInt()
        layout.setBackgroundColor(style.surface)
        layout.setPadding(style.dp(16),style.dp(12),style.dp(16),style.dp(24))
        fun shape(color: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = style.dp(12).toFloat()
        }
        fun heading(title: String, size: Float) {
            layout.addView(TextView(this).apply {
                text = title; textSize = size
                setTextColor(if (size >= 24f) style.ink else accent)
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setPadding(0,style.dp(if (size >= 24f) 8 else 20),0,style.dp(7))
                androidx.core.view.ViewCompat.setAccessibilityHeading(this,true)
            })
        }
        lateinit var group: LinearLayout
        fun section(title: String) {
            heading(title,16f)
            group = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = shape(panel)
                clipToOutline = true
            }
            layout.addView(group)
        }
        fun row(view: View) {
            if (group.childCount > 0) {
                group.addView(View(this).apply {
                    setBackgroundColor(divider)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-1,style.dp(1)).apply {
                    marginStart = style.dp(14); marginEnd = style.dp(14)
                })
            }
            group.addView(view,LinearLayout.LayoutParams(-1,-2))
        }
        fun action(label: String, run: (Button) -> Unit) {
            row(Button(this).apply {
                text = label; isAllCaps = false; textSize = 15f
                setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),
                    intArrayOf(style.groupLine,style.ink)))
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minHeight = style.dp(48); minimumHeight = style.dp(48)
                background = RippleDrawable(ColorStateList.valueOf(divider),null,shape(panel))
                setPadding(style.dp(14),style.dp(8),style.dp(14),style.dp(8))
                setOnClickListener { run(this) }
            })
        }
        fun checkbox(view: CheckBox) {
            view.minHeight = style.dp(48)
            view.setTextColor(style.ink)
            view.buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),
                intArrayOf(accent,style.groupLine))
            view.setPadding(style.dp(10),style.dp(4),style.dp(12),style.dp(4))
            row(view)
        }
        fun detail(textValue: String) = TextView(this).apply {
            text = textValue; setTextColor(style.ink); textSize = 13f
            setPadding(style.dp(14),style.dp(5),style.dp(14),style.dp(10))
        }

        heading("Suggest Anywhere settings",24f)
        layout.addView(TextView(this).apply {
            text = "Make the keyboard work the way you write."
            setTextColor(style.ink); textSize = 14f
        })
        section("Writing")
        action("Suggestion prompts") { startActivity(Intent(this, PromptSettingsActivity::class.java)) }
        section("Keyboard behavior")
        action("Switch keyboard") { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        action("Keyboard settings") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        checkbox(CheckBox(this).apply {
            text = "Show dictation button"
            isChecked = FieldDictation.enabled(this@TestSetupActivity)
            setOnCheckedChangeListener { _, value -> FieldDictation.setEnabled(this@TestSetupActivity,value) }
        })
        val floating = CheckBox(this).apply {
            text = "Show floating keyboard switcher"
            isChecked = FloatingSwitch.isEnabled(this@TestSetupActivity)
            setOnClickListener {
                FloatingSwitch.select(this@TestSetupActivity, isChecked)
                isChecked = FloatingSwitch.isEnabled(this@TestSetupActivity)
            }
        }
        floatingToggle = floating
        checkbox(floating)
        group.addView(detail("Drag into either edge to tuck it away. Swipe the tab inward to bring it back."))
        action("Replay keyboard tour") {
            KeyboardTour.replay(this); info.text = "Tour ready for the next time the keyboard opens"
        }
        section("Suggestions")
        val count = SuggestionCount(this)
        action("Suggestion count · " + count.read()) { button ->
            AlertDialog.Builder(this).setTitle("Suggestion count")
                .setSingleChoiceItems((1..5).map(Int::toString).toTypedArray(), count.read()-1) { dialog, index ->
                    count.save(index+1); button.text = "Suggestion count · " + count.read(); dialog.dismiss()
                }.setNegativeButton("Cancel", null).show()
        }
        action("Rewrite buttons") { startActivity(Intent(this, RewriteSettingsActivity::class.java)) }
        checkbox(CheckBox(this).apply {
            text = "Add sentence punctuation and spacing on Insert"
            isChecked = SentenceSpacing.enabled(this@TestSetupActivity)
            setOnCheckedChangeListener { _, enabled -> SentenceSpacing.setEnabled(this@TestSetupActivity, enabled) }
        })
        section("Cloud and privacy")
        checkbox(toggle)
        action("Suggestion apps") { startActivity(Intent(this, AppFilterActivity::class.java)) }
        action("Try on-device suggestions") { startActivity(Intent(this, NanoDraftActivity::class.java)) }
        action("Check local config") { info.text = cloud.localConfigStatus() }
        section("App Check")
        group.addView(detail("App Check provider · Developer token"))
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
        androidx.core.view.ViewCompat.setAccessibilityLiveRegion(info, View.ACCESSIBILITY_LIVE_REGION_POLITE)
        info.setTextColor(style.ink)
        info.setPadding(style.dp(4),style.dp(8),style.dp(4),0)
        layout.addView(info)
        layout.addView(help)
        setSettingsContent(ScrollView(this).apply { addView(layout) })
    }
}
