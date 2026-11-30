package dev.suggestanywhere.localtest

import android.app.Activity
import android.os.Binder
import android.text.InputType
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputBinding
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class SuggestionModePickerTest {
    @Test fun toolbarShowsAllModesInsideImeAndClosesWithoutReadingSelection() {
        val ime = Robolectric.buildService(LocalTestKeyboard::class.java).create().get()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var textReads = 0
        var requests = 0
        val editor = EditorInfo().apply {
            packageName = "org.fiction.notes"; inputType = InputType.TYPE_CLASS_TEXT
            initialSelStart = 0; initialSelEnd = 4
        }
        val connection = object : BaseInputConnection(View(ime), false) {
            override fun getSelectedText(flags: Int): CharSequence { textReads++; return "test" }
        }
        ReflectionHelpers.setField(ime, "mIsInputViewShown", true)
        ReflectionHelpers.setField(ime, "mDecorViewVisible", true)
        ReflectionHelpers.setField(ime, "mStartedInputConnection", connection)
        ReflectionHelpers.setField(ime, "mInputBinding", InputBinding(connection, Binder(), 11001, 200))
        ReflectionHelpers.setField(ime, "mInputEditorInfo", editor)
        SuggestionApps(ime).save(AppMode.ALL, emptySet())
        CloudConsent(ime).permit(true)
        KeyboardTour.claim(ime)
        ime.requestSuggestions = { _, _ -> requests++; SearchOutcome.Unavailable("Synthetic") }
        ime.onStartInput(editor, false)
        val view = ime.onCreateInputView()
        activity.setContentView(view)
        fun descendants(node: View): Sequence<View> = sequence {
            yield(node)
            if (node is ViewGroup) for (i in 0 until node.childCount) yieldAll(descendants(node.getChildAt(i)))
        }
        fun modeButton() = descendants(view).single {
            it.contentDescription?.toString()?.startsWith("Suggestion mode:") == true
        }
        fun visibleModes() = descendants(view).filterIsInstance<TextView>()
            .filter { it.text.toString() in SuggestionMode.entries.map { mode -> mode.label } }.toList()
        try {
            assertTrue(visibleModes().isEmpty())
            assertTrue(modeButton().performClick())
            assertEquals("All three choices must be descendants of the IME, not a popup window",
                SuggestionMode.entries.map { it.label }, visibleModes().map { it.text.toString() })
            val selection = visibleModes().last().parent as View
            assertTrue(selection.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertTrue(visibleModes().isEmpty())
            assertEquals("Suggestion mode: Rewrite selection", modeButton().contentDescription.toString())
            assertTrue(modeButton().performClick())
            val back = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
            assertTrue(ime.onKeyDown(KeyEvent.KEYCODE_BACK, back))
            assertTrue(ime.onKeyUp(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            assertTrue(visibleModes().isEmpty())
            assertTrue(modeButton().performClick())
            ime.onStartInput(editor, true)
            assertTrue(visibleModes().isEmpty())
            assertEquals(0, textReads)
            assertEquals(0, requests)
        } finally {
            ime.onDestroy()
            activity.finish()
        }
    }

    @Test fun spacedLabelsAndIndicatorsAreDistinctAndSelectable() {
        val choices = mutableListOf<SuggestionMode>()
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), android.R.style.Theme_Material)
        fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
        val content = createSuggestionModePickerContent(context, SuggestionMode.REWRITE_CLIPBOARD) { choices.add(it) }
        val width = dp(320)
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        content.layout(0, 0, content.measuredWidth, content.measuredHeight)
        assertEquals(3, content.childCount)
        assertEquals(3, SuggestionMode.entries.map { it.icon }.toSet().size)
        assertTrue(choices.isEmpty())
        for ((index, mode) in SuggestionMode.entries.withIndex()) {
            val row = content.getChildAt(index) as LinearLayout
            val indicators = row.getChildAt(0) as LinearLayout
            val icon = indicators.getChildAt(0) as ImageView
            val label = row.getChildAt(1) as TextView
            val radio = indicators.getChildAt(1) as RadioButton
            assertEquals(mode.label, label.text.toString())
            assertTrue("48dp target", row.height >= dp(48) && row.width >= dp(48))
            assertTrue("title and indicators must not overlap", label.top >= indicators.bottom)
            assertTrue("icon and radio must not overlap", radio.left - icon.right >= dp(4))
            assertTrue("All choices fit in one short row", row.top == content.getChildAt(0).top && row.right <= width)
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
