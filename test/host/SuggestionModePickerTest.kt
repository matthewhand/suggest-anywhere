package dev.suggestanywhere.localtest

import android.view.ContextThemeWrapper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class SuggestionModePickerTest {
    @Test fun spacedLabelsAndIndicatorsAreDistinctAndSelectable() {
        val choices = mutableListOf<SuggestionMode>()
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), android.R.style.Theme_Material)
        fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
        val content = createSuggestionModePickerContent(context, SuggestionMode.REWRITE_CLIPBOARD) { choices.add(it) }
        val width = dp(250)
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        content.layout(0, 0, content.measuredWidth, content.measuredHeight)
        assertEquals(3, content.childCount)
        assertEquals(3, SuggestionMode.entries.map { it.icon }.toSet().size)
        assertTrue(choices.isEmpty())
        for ((index, mode) in SuggestionMode.entries.withIndex()) {
            val row = content.getChildAt(index) as LinearLayout
            val icon = row.getChildAt(0) as ImageView
            val label = row.getChildAt(1) as TextView
            val radio = row.getChildAt(2) as RadioButton
            assertEquals(mode.label, label.text.toString())
            assertTrue("48dp target", row.height >= dp(48))
            assertTrue("icon and title must not overlap", label.left - icon.right >= dp(14))
            assertTrue("title and radio must not overlap", radio.left - label.right >= dp(8))
            val selected = mode == SuggestionMode.REWRITE_CLIPBOARD
            assertEquals(selected, radio.isChecked)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, row.importantForAccessibility)
            val info = row.createAccessibilityNodeInfo()
            assertEquals(mode.label, info.text.toString())
            assertTrue(info.isCheckable)
            assertEquals(selected, info.isChecked)
            assertTrue(info.isClickable)
            assertEquals(RadioButton::class.java.name, info.className.toString())
            assertTrue(info.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK))
            assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        assertEquals(SuggestionMode.entries.toList(), choices)
    }
}
