package dev.suggestanywhere.localtest

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class CloudRequestOrchestrationTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val screen = SuggestionInput.Screen(byteArrayOf(1, 2, 3), count = 1)

    @Test fun revokingConsentDuringAppCheckNeverPreparesOrDispatches() = runBlocking {
        val consent = CloudConsent(ctx)
        consent.permit(true)
        var checks = 0
        val transport = CloudRequestBackend(attest = {
            checks++
            consent.permit(false)
            Attestation.READY
        }) { _, _, _ -> error("The revoked capture must not enter model preparation") }
        val result = FirebaseScreenSuggestions(ctx, transport).request(screen) { true }
        assertEquals(1, checks)
        assertEquals("Screen or permission expired", (result as SearchOutcome.Unavailable).reason)
    }

    @Test fun changingEditorDuringModelPreparationDispatchesZeroPayloads() = runBlocking {
        CloudConsent(ctx).permit(true)
        var editorCurrent = true
        var prepared = 0
        val transport = CloudRequestBackend(attest = { Attestation.READY }) { input, _, _ ->
            assertSame(screen, input)
            prepared++
            editorCurrent = false
            suspend { error("The former editor's payload must never be dispatched") }
        }
        val result = FirebaseScreenSuggestions(ctx, transport).request(screen) { editorCurrent }
        assertEquals(1, prepared)
        assertEquals("Screen or permission expired", (result as SearchOutcome.Unavailable).reason)
    }

    @Test fun explicitRewriteUsesOneSnapshottedDispatchAndReturnsItsResult() = runBlocking {
        CloudConsent(ctx).permit(true)
        val input = SuggestionInput.FieldText("Chosen text", count = 1, source = "selection")
        val ready = SearchOutcome.Ready(dev.suggestanywhere.firebase.Origin.CLOUD,
            listOf(SearchSuggestion("test-card", "Clearer text", "Clear", "Clearer text", "A more complete rewrite")))
        val events = mutableListOf<String>()
        val transport = CloudRequestBackend(attest = { events += "attest"; Attestation.READY }) { chosen, pair, explicit ->
            events += "prepare"
            assertSame(input, chosen)
            assertTrue(explicit)
            assertEquals(RewritePair.LENGTH, pair)
            suspend { events += "dispatch"; ready }
        }
        assertSame(ready, FirebaseScreenSuggestions(ctx, transport).request(input) { true })
        assertEquals(listOf("attest", "prepare", "dispatch"), events)
    }

    @Test fun editorChangeDuringDispatchDiscardsTheReply() = runBlocking {
        CloudConsent(ctx).permit(true)
        var editorCurrent = true
        var requests = 0
        val transport = CloudRequestBackend(attest = { Attestation.READY }) { _, _, _ ->
            suspend {
                requests++
                editorCurrent = false
                SearchOutcome.Rewritten("Response for prior editor")
            }
        }
        val result = FirebaseScreenSuggestions(ctx, transport).request(screen) { editorCurrent }
        assertEquals(1, requests)
        assertEquals("Screen or permission expired", (result as SearchOutcome.Unavailable).reason)
    }

    @Test fun cloudCancellationPropagatesWithoutAnOutcomeOrRetry() = runBlocking {
        CloudConsent(ctx).permit(true)
        val cancellation = CancellationException("test cancellation")
        var attempts = 0
        val transport = CloudRequestBackend(attest = { Attestation.READY }) { _, _, _ ->
            suspend { attempts++; throw cancellation }
        }
        try {
            FirebaseScreenSuggestions(ctx, transport).request(screen) { true }
            fail("Cancellation must not be converted into an unavailable result")
        } catch (caught: CancellationException) {
            assertSame(cancellation, caught)
        }
        assertEquals(1, attempts)
    }

    @Test fun badAttestationDoesNotDispatchAndManualRetryCanSucceed() = runBlocking {
        CloudConsent(ctx).permit(true)
        val states = ArrayDeque(listOf(
            appCheckAttestation(true, "  ", 120L, 100L, null),
            appCheckAttestation(true, "test", 100L, 100L, null),
            appCheckAttestation(false, null, null, 100L, java.net.UnknownHostException()),
            appCheckAttestation(false, null, null, 100L, java.net.SocketTimeoutException()),
            appCheckAttestation(true, "test", 101L, 100L, null),
        ))
        val accepted = SearchOutcome.Rewritten("Accepted")
        var requests = 0
        val service = FirebaseScreenSuggestions(ctx, CloudRequestBackend(attest = { states.removeFirst() }) { _, _, _ ->
            suspend { requests++; accepted }
        })
        for (expected in listOf(Attestation.UNKNOWN, Attestation.UNKNOWN, Attestation.OFFLINE, Attestation.TIMED_OUT)) {
            val rejected = service.request(screen) { true } as SearchOutcome.Unavailable
            assertTrue(rejected.appCheckHelp)
            assertEquals(expected.message, rejected.reason)
            assertEquals(0, requests)
        }
        assertSame(accepted, service.request(screen) { true })
        assertEquals(1, requests)
        assertTrue(states.isEmpty())
    }

    @Test fun requestsTimeOutWithoutAutomaticRetry() = runBlocking {
        CloudConsent(ctx).permit(true)
        var attempts = 0
        val transport = CloudRequestBackend(attest = { Attestation.READY }) { _, _, _ ->
            suspend { attempts++; throw java.net.SocketTimeoutException() }
        }
        val result = FirebaseScreenSuggestions(ctx, transport).request(screen) { true }
        assertEquals("Firebase request timed out", (result as SearchOutcome.Unavailable).reason)
        assertEquals(1, attempts)
    }
}
