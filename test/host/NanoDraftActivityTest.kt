package dev.suggestanywhere.localtest

import android.os.Looper
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import dev.suggestanywhere.firebase.Origin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class NanoDraftActivityTest {
    private class Screen(
        private val controller: ActivityController<NanoDraftActivity>,
    ) : AutoCloseable {
        val activity = controller.get()
        private val root = activity.window.decorView
        private val optIn = descendants(root).filterIsInstance<CheckBox>().single()
        private val editor = descendants(root).filterIsInstance<EditText>().single()
        private val output = descendants(root).filterIsInstance<TextView>().single { it !is EditText && it.isTextSelectable }
        private var paused = false

        val localInputs = mutableListOf<SuggestionInput.FieldText>()
        val cloudInputs = mutableListOf<SuggestionInput.FieldText>()
        val requestPermissions = mutableListOf<Boolean>()
        var local: suspend () -> SearchOutcome = { SearchOutcome.Unavailable("Unsupported fixture") }
        var cloud: suspend () -> SearchOutcome = { error("Unexpected cloud call in offline test") }

        init {
            editor.setText("Find a museum on a rainy day.")
            activity.draftLocal = { input -> localInputs.add(input); local() }
            activity.draftCloud = { input, stillCurrent ->
                cloudInputs.add(input)
                requestPermissions.add(stillCurrent())
                cloud()
            }
        }

        val status get() = output.text.toString()
        val cloudChoiceEnabled get() = optIn.isEnabled
        val cloudChoiceChecked get() = optIn.isChecked

        fun allowFallback() {
            assertTrue(cloudChoiceEnabled)
            assertFalse(cloudChoiceChecked)
            assertTrue("Cloud fallback checkbox is clickable", optIn.isClickable)
            // CompoundButton toggles even when View.performClick reports no OnClickListener.
            optIn.performClick()
            assertTrue(cloudChoiceChecked)
        }

        fun setContext(value: String) { editor.setText(value) }
        fun getSuggestions() { click(root, "Get suggestions"); idle() }
        fun idle() { shadowOf(Looper.getMainLooper()).idle() }
        fun pause() { controller.pause(); paused = true }
        fun revoke() { CloudConsent(activity).permit(false) }
        override fun close() {
            if (!paused) pause()
            controller.stop().destroy()
            idle()
        }
    }

    private fun open(consent: Boolean = true): Screen {
        val app = RuntimeEnvironment.getApplication()
        CloudConsent(app).permit(consent)
        SuggestionCount(app).save(1)
        return Screen(Robolectric.buildActivity(NanoDraftActivity::class.java).setup())
    }

    private fun result(origin: Origin, text: String) = SearchOutcome.Ready(
        origin, listOf(SearchSuggestion("fixture-one", text, text, text, text)),
    )

    private fun assertOneLocal(screen: Screen) {
        val input = screen.localInputs.single()
        assertEquals("Find a museum on a rainy day.", input.text)
        assertEquals(1, input.count)
    }

    @Test fun localReadyIgnoresFallbackEvenIfExplicitlyOptedIn() = open().use { screen ->
        screen.allowFallback()
        screen.local = { result(Origin.ON_DEVICE, "Local-only museum suggestion") }
        screen.getSuggestions()
        assertOneLocal(screen)
        assertTrue(screen.cloudInputs.isEmpty())
        assertTrue(screen.status.contains("on this device"))
        assertTrue(screen.status.contains("Local-only museum suggestion"))
        assertFalse(screen.status.contains("cloud fallback"))
    }

    @Test fun unsupportedDoesNotFallBackWithoutPerRequestOptInOrGlobalConsent() {
        for (consent in listOf(false, true)) open(consent).use { screen ->
            assertEquals(consent, screen.cloudChoiceEnabled)
            assertFalse(screen.cloudChoiceChecked)
            screen.getSuggestions()
            assertOneLocal(screen)
            assertTrue(screen.cloudInputs.isEmpty())
            assertEquals("Unsupported fixture", screen.status)
        }
    }

    @Test fun blankContextDoesNotCallEitherBackendEvenWithFallbackOptedIn() = open().use { screen ->
        screen.allowFallback()
        screen.setContext("   ")
        screen.getSuggestions()
        assertTrue(screen.localInputs.isEmpty())
        assertTrue(screen.cloudInputs.isEmpty())
        assertEquals("Enter some draft context first", screen.status)
    }

    @Test fun cloudOriginFromLocalAdapterCannotLookLikeAnOnDeviceResult() = open().use { screen ->
        screen.local = { result(Origin.CLOUD, "Mislabelled fixture response") }
        screen.getSuggestions()
        assertOneLocal(screen)
        assertTrue(screen.cloudInputs.isEmpty())
        assertEquals("Gemini Nano returned no usable suggestions", screen.status)
        assertFalse(screen.status.contains("Mislabelled fixture response"))
    }

    @Test fun explicitFallbackSendsSameInputOnceAndLabelsOnlyCloudResult() = open().use { screen ->
        screen.allowFallback()
        screen.cloud = { result(Origin.CLOUD, "Cloud-only museum suggestion") }
        screen.getSuggestions()
        assertOneLocal(screen)
        assertSame(screen.localInputs.single(), screen.cloudInputs.single())
        assertEquals(listOf(true), screen.requestPermissions)
        assertTrue(screen.status.contains("cloud fallback"))
        assertTrue(screen.status.contains("Cloud-only museum suggestion"))
        assertFalse(screen.status.contains("on this device"))
    }

    @Test fun pauseWhileLocalRunsCannotStartFallbackDespiteLateCompletion() = open().use { screen ->
        screen.allowFallback()
        val completion = CompletableDeferred<SearchOutcome>()
        screen.local = { withContext(NonCancellable) { completion.await() } }
        screen.getSuggestions()
        assertOneLocal(screen)
        val busy = screen.status
        screen.pause()
        completion.complete(SearchOutcome.Unavailable("Late local failure must not render"))
        screen.idle()
        assertTrue(screen.cloudInputs.isEmpty())
        assertEquals(busy, screen.status)
    }

    @Test fun revokeWhileLocalRunsCannotStartFallbackEvenWithSnapshottedOptIn() = open().use { screen ->
        screen.allowFallback()
        val completion = CompletableDeferred<SearchOutcome>()
        screen.local = { completion.await() }
        screen.getSuggestions()
        assertOneLocal(screen)
        screen.revoke()
        completion.complete(SearchOutcome.Unavailable("Unsupported fixture after revocation"))
        screen.idle()
        assertTrue(screen.cloudInputs.isEmpty())
        assertFalse(screen.cloudChoiceEnabled)
        assertEquals("Unsupported fixture after revocation", screen.status)
    }

    @Test fun pauseAfterOptedInCloudRequestDiscardsLateCloudResult() = open().use { screen ->
        screen.allowFallback()
        val completion = CompletableDeferred<SearchOutcome>()
        screen.cloud = { withContext(NonCancellable) { completion.await() } }
        screen.getSuggestions()
        assertOneLocal(screen)
        assertEquals(1, screen.cloudInputs.size)
        assertEquals(listOf(true), screen.requestPermissions)
        val busy = screen.status
        screen.pause()
        completion.complete(result(Origin.CLOUD, "Late cloud result must not render"))
        screen.idle()
        assertEquals(1, screen.cloudInputs.size)
        assertEquals(busy, screen.status)
        assertFalse(screen.status.contains("Late cloud result"))
    }
}
