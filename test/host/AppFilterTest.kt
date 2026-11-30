package dev.suggestanywhere.localtest

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.os.Looper
import android.widget.RadioButton
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31], manifest=Config.NONE)
class AppFilterTest {
    @Test fun defaultAndPersistedTruthTable() {
        val context = RuntimeEnvironment.getApplication()
        val policy = SuggestionApps(context)
        val selected = "org.example.notes"
        val other = "org.example.mail"
        assertEquals(AppMode.ALL, policy.mode())
        assertTrue(policy.selected().isEmpty())
        for ((mode, expected) in listOf(AppMode.ALL to listOf(true, true), AppMode.ONLY to listOf(true, false),
            AppMode.BLOCK to listOf(false, true))) {
            assertTrue(policy.save(mode, setOf(selected)))
            val reopened = SuggestionApps(context)
            assertEquals(mode, reopened.mode())
            assertEquals(setOf(selected), reopened.selected())
            assertEquals(expected, listOf(reopened.allows(selected), reopened.allows(other)))
        }
        policy.save(AppMode.ONLY, emptySet())
        assertFalse(policy.allows(other))
        policy.save(AppMode.BLOCK, emptySet())
        assertTrue(policy.allows(other))
    }

    @Test fun settingsPickerSavesSelectedAppsAndCancelsUncommittedEdits() {
        fun open(saved: Bundle? = null) = Robolectric.buildActivity(AppFilterActivity::class.java)
            .create(saved).start().resume().visible()
        val setup = Robolectric.buildActivity(TestSetupActivity::class.java).setup()
        click(setup.get().window.decorView, "Suggestion apps")
        assertEquals(AppFilterActivity::class.java.name, shadowOf(setup.get()).nextStartedActivity.component!!.className)
        setup.pause().stop().destroy()
        val ctl = open()
        val a = ctl.get()
        val root = a.window.decorView
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = shadowOf(a.packageManager)
        fun add(pkg: String, name: String) {
            val record = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply { packageName = pkg; this.name = "$pkg.Main" }
                nonLocalizedLabel = name
            }
            pm.addResolveInfoForIntent(intent, record)
        }
        add("org.fiction.mail", "Mail")
        add("org.fiction.notes", "Notes")
        add(a.packageName, "Suggest Anywhere")
        assertTrue(descendants(root).filterIsInstance<RadioButton>().single { it.text == "All apps" }.isChecked)
        assertFalse(button(root, "Choose apps (0)").isEnabled)
        click(root, "Only selected apps")
        click(root, "Choose apps (0)")
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val list = dialog.listView
        val names = (0 until list.count).map { list.adapter.getItem(it).toString() }
        assertEquals(listOf("Mail\norg.fiction.mail","Notes\norg.fiction.notes"), names)
        list.performItemClick(TextView(a), 1, 1)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(button(root, "Choose apps (1)").isEnabled)
        assertEquals(AppMode.ALL, SuggestionApps(a).mode())
        val state = Bundle()
        ctl.saveInstanceState(state).pause().stop().destroy()
        val restored = open(state)
        val r = restored.get()
        assertTrue(descendants(r.window.decorView).filterIsInstance<RadioButton>().single { it.text == "Only selected apps" }.isChecked)
        click(r.window.decorView, "Save")
        assertTrue(r.isFinishing)
        val stored = SuggestionApps(r)
        assertEquals(AppMode.ONLY, stored.mode())
        assertEquals(setOf("org.fiction.notes"), stored.selected())
        restored.pause().stop().destroy()

        val edit = open()
        val er = edit.get().window.decorView
        click(er, "Block selected apps")
        click(er, "Choose apps (1)")
        val cancel = ShadowAlertDialog.getLatestAlertDialog()
        val idx = (0 until cancel.listView.count).single { cancel.listView.adapter.getItem(it).toString().contains("org.fiction.notes") }
        cancel.listView.performItemClick(TextView(edit.get()), idx, idx.toLong())
        cancel.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(button(er, "Choose apps (1)").isEnabled)
        click(er, "Cancel")
        assertEquals(AppMode.ONLY, stored.mode())
        assertEquals(setOf("org.fiction.notes"), stored.selected())
        edit.pause().stop().destroy()
    }

    @Test fun emptyPickerAndPreviouslySelectedUnavailableAppRemainUsable() {
        val ctl = Robolectric.buildActivity(AppFilterActivity::class.java).setup()
        val a = ctl.get()
        val root = a.window.decorView
        click(root, "Block selected apps")
        click(root, "Choose apps (0)")
        val empty = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(descendants(empty.window!!.decorView).filterIsInstance<TextView>().any { it.text == "No launchable apps found." })
        empty.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        click(root, "Save")
        assertEquals(AppMode.BLOCK, SuggestionApps(a).mode())
        SuggestionApps(a).save(AppMode.ONLY, setOf("org.fiction.removed"))
        ctl.pause().stop().destroy()
        val second = Robolectric.buildActivity(AppFilterActivity::class.java).setup()
        click(second.get().window.decorView, "Choose apps (1)")
        val picker = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("org.fiction.removed", picker.listView.adapter.getItem(0))
        shadowOf(Looper.getMainLooper()).idle()
        val list = picker.listView
        list.measure(android.view.View.MeasureSpec.makeMeasureSpec(420, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(480, android.view.View.MeasureSpec.AT_MOST))
        list.layout(0, 0, list.measuredWidth, list.measuredHeight)
        assertTrue(list.isItemChecked(0))
        picker.listView.performItemClick(TextView(second.get()), 0, 0)
        picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        click(second.get().window.decorView, "Save")
        assertTrue(SuggestionApps(a).selected().isEmpty())
        second.pause().stop().destroy()
    }
}
