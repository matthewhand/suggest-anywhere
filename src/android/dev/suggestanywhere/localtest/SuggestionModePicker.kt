package dev.suggestanywhere.localtest

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import dev.suggestanywhere.competition.R

internal enum class SuggestionMode(val label: String, val icon: Int) {
    SUGGEST("Suggest", R.drawable.ic_mode_suggest),
    REWRITE_CLIPBOARD("Rewrite clipboard", R.drawable.ic_mode_clipboard),
    REWRITE_SELECTION("Rewrite selection", R.drawable.ic_mode_selection),
}

/** Three choices inside the keyboard's own scroll surface. No floating window or source reads. */
internal fun createSuggestionModePickerContent(
    context: Context,
    selected: SuggestionMode,
    onSelected: (SuggestionMode) -> Unit,
): LinearLayout = LinearLayout(context).apply {
    val colors = KeyboardStyle(context)
    orientation = LinearLayout.HORIZONTAL
    setPadding(0, colors.dp(4), 0, colors.dp(4))
    if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = "Suggestion mode choices"
    for (mode in SuggestionMode.entries) {
        val checked = mode == selected
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = colors.dp(48)
            setPadding(colors.dp(4), colors.dp(4), colors.dp(4), colors.dp(4))
            background = colors.insetFace(active = checked)
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener { onSelected(mode) }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.text = mode.label
                    info.isCheckable = true
                    info.isChecked = checked
                    info.isClickable = host.isClickable
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                }

                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    if (action == AccessibilityNodeInfo.ACTION_CLICK) return host.performClick()
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
        val indicators = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        indicators.addView(ImageView(context).apply {
            setImageResource(mode.icon)
            setColorFilter(colors.ink)
        }, LinearLayout.LayoutParams(colors.dp(20), colors.dp(20)).apply {
            marginEnd = colors.dp(4)
        })
        indicators.addView(RadioButton(context).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
            minWidth = 0
            minHeight = 0
            setPadding(0, 0, 0, 0)
        }, LinearLayout.LayoutParams(colors.dp(28), colors.dp(28)))
        cell.addView(indicators)
        cell.addView(TextView(context).apply {
            text = mode.label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(colors.ink)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
    }
}
