package dev.suggestanywhere.localtest

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

internal object KeyboardTour {
    private val steps = listOf(
        "Suggest" to "Generate drafts. Choose a draft to preview it.",
        "Screen capture" to "Optionally share your screen with Android’s permission. Suggest uses a fresh image while sharing.",
        "Return" to "Insert a newline in a multiline field or use the action offered by a single-line field.",
        "Settings" to "Find Suggestion prompts at the top of Settings. Hold this key to open the prompt directly.",
        "Floating keyboard switcher" to "Tap to turn the floating shortcut on or off. Hold here for the previous keyboard or Android picker."
    )
    private fun prefs(context: Context) = context.getSharedPreferences("keyboard_tour", Context.MODE_PRIVATE)
    fun replay(context: Context) = prefs(context).edit().remove("offered").apply()
    fun claim(context: Context): Boolean {
        val store = prefs(context)
        if (store.getBoolean("offered",false)) return false
        store.edit().putBoolean("offered",true).apply()
        return true
    }
    fun show(layout: LinearLayout, colors: KeyboardStyle, step: Int, next: () -> Unit, skip: () -> Unit) {
        val (name, instruction) = steps[step]
        val description = "Keyboard tour · ${step+1} of ${steps.size}\n$name — $instruction"
        val info = TextView(layout.context).apply {
            text = description; textSize = 16f; setTextColor(colors.ink)
            setPadding(colors.dp(8),colors.dp(4),colors.dp(8),0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        layout.addView(info)
        info.announceForAccessibility(description)
        val row = LinearLayout(layout.context)
        layout.addView(row)
        fun action(title: String, tap: () -> Unit) {
            row.addView(Button(layout.context).apply {
                text = title; isAllCaps = false; minHeight = colors.dp(48)
                setOnClickListener { if (row.parent === layout) tap() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        action("Skip tour", skip)
        action(if (step == steps.lastIndex) "Done" else "Next", next)
    }
}
