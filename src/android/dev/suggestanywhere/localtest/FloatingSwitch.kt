package dev.suggestanywhere.localtest

import android.app.Activity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast

/** Only a direct selection in the foreground Settings screen may start the overlay. */
internal object FloatingSwitch {
    private var requested = false
    private var awaitingPermission = false

    internal fun prefs(context: Context) = context.getSharedPreferences("floating_keyboard_switch", Context.MODE_PRIVATE)

    fun isEnabled(context: Context) = Settings.canDrawOverlays(context) && requested
    internal fun saveEnabled(enabled: Boolean) { requested = enabled }

    fun toggleFromKeyboard(context: Context) {
        if (isEnabled(context)) {
            saveEnabled(false)
            context.stopService(Intent(context, FloatingSwitchService::class.java))
            return
        }
        try {
            context.startActivity(Intent(context, FloatingSwitchToggleActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            Toast.makeText(context, "Open Suggest Anywhere settings to enable the shortcut", Toast.LENGTH_SHORT).show()
        }
    }

    /** Returns true while the external permission screen is open. */
    fun select(activity: Activity, enabled: Boolean): Boolean {
        awaitingPermission = false
        if (!enabled) {
            saveEnabled(false)
            activity.stopService(Intent(activity, FloatingSwitchService::class.java))
            return false
        }
        if (Settings.canDrawOverlays(activity)) {
            start(activity)
            return false
        }
        return try {
            awaitingPermission = true
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + activity.packageName)))
            true
        } catch (_: RuntimeException) {
            awaitingPermission = false
            Toast.makeText(activity, "Android overlay settings are unavailable", Toast.LENGTH_SHORT).show()
            false
        }
    }

    /** Called only by the foreground settings Activity after returning from the permission UI. */
    fun resume(activity: Activity) {
        if (!awaitingPermission) return
        awaitingPermission = false
        if (Settings.canDrawOverlays(activity)) start(activity)
    }

    private fun start(activity: Activity) {
        try {
            saveEnabled(true)
            activity.startForegroundService(Intent(activity, FloatingSwitchService::class.java))
        } catch (_: RuntimeException) {
            saveEnabled(false)
            Toast.makeText(activity, "Could not start the floating keyboard shortcut", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Android may ignore a non-focused app's picker request when it is not the selected IME.
 * The fallback gives the request a focused Activity. It never selects an IME itself.
 */
class FloatingSwitchPickerActivity : Activity() {
    private var pickerRequested = false
    private var pickerTookFocus = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!FloatingSwitch.isEnabled(this) || state != null) {
            finish()
            return
        }
        setSettingsContent(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val margin = (24 * resources.displayMetrics.density).toInt()
            setPadding(margin, margin, margin, margin)
            addView(TextView(this@FloatingSwitchPickerActivity).apply {
                text = "Choose a keyboard with Android’s keyboard picker."
                textSize = 18f
            })
            addView(Button(this@FloatingSwitchPickerActivity).apply {
                text = "Open picker"
                isAllCaps = false
                setOnClickListener { requestPicker() }
            })
            addView(Button(this@FloatingSwitchPickerActivity).apply {
                text = "Back"
                isAllCaps = false
                setOnClickListener { finish() }
            })
        })
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            if (pickerRequested) pickerTookFocus = true
        } else if (pickerTookFocus) {
            finish()
        } else if (!pickerRequested) {
            // Wait one UI turn so the newly focused window can register as an IME client.
            window.decorView.post { if (hasWindowFocus() && !pickerRequested) requestPicker() }
        }
    }

    private fun requestPicker() {
        if (!hasWindowFocus() || !FloatingSwitch.isEnabled(this)) return
        try {
            pickerRequested = true
            getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Open a text field and use Android’s keyboard switcher", Toast.LENGTH_LONG).show()
        }
    }
}

/** Gives a deliberate toolbar tap a foreground permission and service-start path. */
class FloatingSwitchToggleActivity : Activity() {
    private var permissionLaunched = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        permissionLaunched = state?.getBoolean("requested") ?: false
        setContentView(TextView(this).apply {
            text = "Turning on the floating keyboard switcher"
            textSize = 18f
            setPadding(24, 24, 24, 24)
        })
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("requested", permissionLaunched)
        super.onSaveInstanceState(state)
    }

    override fun onPostResume() {
        super.onPostResume()
        if (permissionLaunched) {
            FloatingSwitch.resume(this)
            finish()
        } else if (FloatingSwitch.isEnabled(this)) {
            finish()
        } else {
            permissionLaunched = FloatingSwitch.select(this, true)
            if (!permissionLaunched) finish()
        }
    }
}
