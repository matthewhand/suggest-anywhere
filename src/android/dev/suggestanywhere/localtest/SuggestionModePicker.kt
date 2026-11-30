package dev.suggestanywhere.localtest

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.TextView
import dev.suggestanywhere.competition.R

internal enum class SuggestionMode(val label: String, val icon: Int) {
    SUGGEST("Suggest", R.drawable.ic_mode_suggest),
    REWRITE_CLIPBOARD("Rewrite clipboard", R.drawable.ic_mode_clipboard),
    REWRITE_SELECTION("Rewrite selection", R.drawable.ic_mode_selection),
}

/** Choosing a mode never accesses the selected source. The keyboard action owns the read. */
internal fun showSuggestionModePicker(
    anchor: View,
    selected: SuggestionMode,
    onSelected: (SuggestionMode) -> Unit,
) {
    val night = anchor.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    val theme = if (night) android.R.style.Theme_Material else android.R.style.Theme_Material_Light
    val context = ContextThemeWrapper(anchor.context, theme)
    val popup = PopupWindow().apply {
        isFocusable = true
        isOutsideTouchable = true
        inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        elevation = context.modeDp(8).toFloat()
        width = context.modeDp((context.resources.configuration.screenWidthDp - 24).coerceIn(160, 280))
        height = LinearLayout.LayoutParams.WRAP_CONTENT
        val colors = context.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground))
        val surface = colors.getColor(0, if (night) Color.BLACK else Color.WHITE)
        colors.recycle()
        setBackgroundDrawable(GradientDrawable().apply {
            setColor(surface)
            cornerRadius = context.modeDp(12).toFloat()
        })
    }
    popup.contentView = createSuggestionModePickerContent(context, selected) {
        popup.dismiss()
        onSelected(it)
    }
    popup.showAsDropDown(anchor, 0, 0, Gravity.END)
}

internal fun createSuggestionModePickerContent(
    context: Context,
    selected: SuggestionMode,
    onSelected: (SuggestionMode) -> Unit,
): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(0, context.modeDp(4), 0, context.modeDp(4))
    for (mode in SuggestionMode.entries) {
        val checked = mode == selected
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.modeDp(48)
            setPaddingRelative(context.modeDp(16), 0, context.modeDp(12), 0)
            val attrs = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = attrs.getDrawable(0)
            attrs.recycle()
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
                    // This is a single interactive row, not the decorative radio child.
                    info.isClickable = host.isClickable
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                }

                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    if (action == AccessibilityNodeInfo.ACTION_CLICK) return host.performClick()
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
        row.addView(ImageView(context).apply {
            setImageResource(mode.icon)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(context.modeDp(24), context.modeDp(24)).apply {
            marginEnd = context.modeDp(14)
        })
        row.addView(TextView(context).apply {
            text = mode.label
            textSize = 16f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.modeDp(8)
        })
        row.addView(RadioButton(context).apply {
            isChecked = checked
            isClickable = false
            isFocusable = false
            minWidth = 0
            minHeight = 0
            setPadding(0, 0, 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(context.modeDp(32), context.modeDp(32)))
        addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
}

private fun Context.modeDp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
