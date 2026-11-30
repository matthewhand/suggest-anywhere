package dev.suggestanywhere.localtest

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import dev.suggestanywhere.firebase.Origin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class RewriteSelectedTextActivityTest {
    private val caller = ComponentName("org.fiction.notes", "org.fiction.notes.Editor")
    private val app get() = RuntimeEnvironment.getApplication()
    private val source = "Original selected words."
    private val revised = "Rewritten selected words."
    private var calls = 0
    private var handler: suspend (SuggestionInput.FieldText, () -> Boolean) -> SearchOutcome =
        { _, _ -> ready() }

    @Before fun setUp() {
        CloudConsent(app).permit(true)
        SuggestionApps(app).save(AppMode.ALL, emptySet())
    }

    @After fun tearDown() {
        CloudConsent(app).permit(false)
        SuggestionApps(app).save(AppMode.ALL, emptySet())
    }

    private fun ready(value: String = revised, origin: Origin = Origin.CLOUD, count: Int = 1) =
        SearchOutcome.Ready(origin, List(count) { SearchSuggestion("id-$it", "Preview", value, value, value) })

    private fun processText(readOnly: Boolean = false) =
        Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, source).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, readOnly)

    private fun open(
        intent: Intent = processText(),
        from: ComponentName? = caller,
        saved: Bundle? = null,
    ): ActivityController<RewriteSelectedTextActivity> {
        val controller = Robolectric.buildActivity(RewriteSelectedTextActivity::class.java, intent)
        val activity = controller.get()
        if (from != null) shadowOf(activity).setCallingActivity(from)
        activity.rewriteQuota = CloudQuota { 0L }
        activity.rewriteRequest = { input, current -> calls++; handler(input, current) }
        controller.create(saved)
        if (!activity.isFinishing) controller.start().resume().visible()
        return controller
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }
    private fun texts(activity: Activity) =
        views(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
    private fun button(activity: Activity, label: String) =
        views(activity.window.decorView).filterIsInstance<Button>().single { it.text.toString() == label }
    private fun result(activity: Activity, code: Int, value: String? = null) {
        val shadow = shadowOf(activity)
        assertEquals(code, shadow.resultCode)
        assertEquals(value, shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
    }

    @Test fun writableSelectionRequiresTwoExplicitTapsAndReturnsOnlyToCaller() {
        handler = { input, stillCurrent ->
            assertTrue(stillCurrent())
            assertEquals(source, input.text)
            assertEquals("selection", input.source)
            assertEquals(1, input.count)
            assertTrue(input.steering.orEmpty().contains("Preserve meaning"))
            ready()
        }
        val ctl = open()
        val activity = ctl.get()
        val rewrite = button(activity, "Rewrite with Firebase")
        val replace = button(activity, "Replace selection")
        assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertNull(activity.intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))
        assertFalse(replace.isEnabled)
        idle()
        assertEquals(0, calls)
        result(activity, Activity.RESULT_CANCELED)
        rewrite.performClick()
        idle()
        assertEquals(1, calls)
        assertTrue(revised in texts(activity))
        assertTrue(replace.isEnabled)
        result(activity, Activity.RESULT_CANCELED)
        replace.performClick()
        assertTrue(activity.isFinishing)
        result(activity, Activity.RESULT_OK, revised)
        ctl.pause().stop().destroy()
    }

    @Test fun readOnlyCallerReceivesPreviewButNoResultEvenIfHiddenButtonInvoked() {
        val ctl = open(processText(readOnly = true))
        val activity = ctl.get()
        val replace = button(activity, "Replace selection")
        assertEquals(View.GONE, replace.visibility)
        button(activity, "Rewrite with Firebase").performClick()
        idle()
        assertTrue(revised in texts(activity))
        assertFalse(replace.isEnabled)
        replace.performClick()
        result(activity, Activity.RESULT_CANCELED)
        button(activity, "Close").performClick()
        assertTrue(activity.isFinishing)
        assertEquals(1, calls)
        ctl.pause().stop().destroy()
    }

    @Test fun invalidCallerPolicyLaunchAndRestoredStateCannotStartRequest() {
        fun denied(intent: Intent = processText(), from: ComponentName? = caller, saved: Bundle? = null) {
            val ctl = open(intent, from, saved)
            assertTrue(ctl.get().isFinishing)
            result(ctl.get(), Activity.RESULT_CANCELED)
            ctl.destroy()
        }
        denied(from = null)
        denied(intent = processText().setAction(Intent.ACTION_SEND))
        denied(saved = Bundle())
        SuggestionApps(app).save(AppMode.BLOCK, setOf(caller.packageName))
        denied()
        assertEquals(0, calls)
    }

    @Test fun cloudAndCallerAreRecheckedBeforeSendAndReplace() {
        CloudConsent(app).permit(false)
        val cold = open()
        val a = cold.get()
        val coldButton = button(a, "Rewrite with Firebase")
        assertFalse(coldButton.isEnabled)
        coldButton.performClick()
        idle()
        assertEquals(0, calls)
        cold.pause().stop().destroy()
        CloudConsent(app).permit(true)
        val ctl = open()
        val activity = ctl.get()
        val rewrite = button(activity, "Rewrite with Firebase")
        val replace = button(activity, "Replace selection")
        SuggestionApps(app).save(AppMode.BLOCK, setOf(caller.packageName))
        rewrite.performClick()
        idle()
        assertEquals(0, calls)
        SuggestionApps(app).save(AppMode.ALL, emptySet())
        rewrite.performClick()
        idle()
        assertTrue(replace.isEnabled)
        CloudConsent(app).permit(false)
        replace.performClick()
        result(activity, Activity.RESULT_CANCELED)
        assertFalse(activity.isFinishing)
        ctl.pause().stop().destroy()
    }

    @Test fun pauseClearsTextAndLateReplyCannotReappear() {
        val reply = CompletableDeferred<SearchOutcome>()
        lateinit var current: () -> Boolean
        handler = { _, stillCurrent ->
            current = stillCurrent
            withContext(NonCancellable) { reply.await() }
        }
        val ctl = open()
        val activity = ctl.get()
        val rewrite = button(activity, "Rewrite with Firebase")
        rewrite.performClick()
        idle()
        assertTrue(current())
        rewrite.performClick()
        idle()
        assertEquals(1, calls)
        ctl.pause()
        assertTrue(activity.isFinishing)
        assertFalse(current())
        assertFalse(source in texts(activity))
        reply.complete(ready())
        idle()
        assertFalse(revised in texts(activity))
        result(activity, Activity.RESULT_CANCELED)
        ctl.stop().destroy()
    }

    @Test fun oneValidRewriteIsUsableWhenEquivalentStylesWereOmitted() {
        handler = { input, _ ->
            assertEquals(1, input.count)
            val card = SearchSuggestion("one", "Revised", revised, revised, revised,
                pair = RewritePair.LENGTH, firstVariant = null, secondVariant = null)
            SearchOutcome.Ready(Origin.CLOUD, listOf(card))
        }
        val ctl = open()
        val activity = ctl.get()
        button(activity, "Rewrite with Firebase").performClick()
        idle()
        assertEquals(1, calls)
        assertTrue(revised in texts(activity))
        assertTrue(button(activity, "Replace selection").isEnabled)
        result(activity, Activity.RESULT_CANCELED)
        button(activity, "Replace selection").performClick()
        assertEquals(1, calls)
        result(activity, Activity.RESULT_OK, revised)
        ctl.pause().stop().destroy()
    }

    @Test fun failedWrongOriginAmbiguousAndInvalidResponsesCannotReplace() {
        val errors = listOf(
            ready(origin = Origin.ON_DEVICE) to "No usable rewrite returned.",
            ready(count = 2) to "No usable rewrite returned.",
            ready(value = " ") to "No usable rewrite returned.",
            SearchOutcome.Rewritten(revised) to "No usable rewrite returned.",
            SearchOutcome.Unavailable("Synthetic offline failure") to "Synthetic offline failure",
            SearchOutcome.Quota(5000) to null,
        )
        for ((response, message) in errors) {
            handler = { _, _ -> response }
            val ctl = open()
            val activity = ctl.get()
            val replace = button(activity, "Replace selection")
            button(activity, "Rewrite with Firebase").performClick()
            idle()
            assertFalse(replace.isEnabled)
            assertFalse(revised in texts(activity))
            if (message != null) assertTrue(message in texts(activity))
            replace.performClick()
            result(activity, Activity.RESULT_CANCELED)
            ctl.pause().stop().destroy()
        }
        assertEquals(errors.size, calls)
    }
}
