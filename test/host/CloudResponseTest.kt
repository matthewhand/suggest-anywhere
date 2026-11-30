package dev.suggestanywhere.localtest

import com.google.firebase.ai.InferenceSource
import com.google.firebase.ai.type.*
import kotlinx.serialization.json.JsonObject
import dev.suggestanywhere.firebase.Origin
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31],manifest=Config.NONE)
@OptIn(PublicPreviewAPI::class)
class CloudResponseTest {
    // The SDK constructs these public result classes internally. No model, app, credentials or network is involved.
    private fun candidate(parts:Content=content { text("synthetic object") }, finish:FinishReason?=FinishReason.STOP):Candidate =
        Candidate::class.java.constructors.single().newInstance(parts,emptyList<Any>(),null,finish,null,null,null) as Candidate
    private fun response(items:List<Candidate>,origin:InferenceSource=InferenceSource.IN_CLOUD, feedback:PromptFeedback?=null):GenerateContentResponse =
        GenerateContentResponse::class.java.constructors.single().newInstance(items,origin,feedback,null,null) as GenerateContentResponse
    private fun feedback(reason:BlockReason?):PromptFeedback =
        PromptFeedback::class.java.constructors.single().newInstance(reason,emptyList<Any>(),null) as PromptFeedback
    @Test fun rewriteSdkPayloadUsesOnlyDraftAndChosenInstructionAndRejectsMalformedOrUntrustedOutput() {
        val app=org.robolectric.RuntimeEnvironment.getApplication()
        GlobalPrompt(app).save("Private global instruction")
        val input=SuggestionInput.Rewrite("My displayed draft.","Make this more playful.")
        val parts=input.firebaseMessage(app).parts
        assertEquals(listOf(input.draft,input.instruction),parts.filterIsInstance<TextPart>().map { it.text })
        assertEquals(2,parts.size)
        assertTrue(input.firebaseSystemInstruction().parts.filterIsInstance<TextPart>().single().text.contains("one complete"))
        assertEquals(setOf("version","draft"),rewriteResponseSchema().required!!.toSet())
        fun json(s:String)=kotlinx.serialization.json.Json.parseToJsonElement(s) as JsonObject
        val good=json("""{"version":1,"draft":"Precise new wording."}""")
        val edited=validateScreenResponse(response(listOf(candidate())),1,true){good} as SearchOutcome.Rewritten
        assertEquals("Precise new wording.",edited.draft)
        for (bad in listOf("""{"version":"1","draft":"One."}""","""{"version":2,"draft":"One."}""","""{"version":1,"draft":42}""",
            """{"version":1,"draft":"   "}""","""{"version":1,"draft":"secret\nline"}""","""{"version":1,"draft":"Text","extra":"other"}""",
            """{"version":1,"draft":"${"a".repeat(1201)}"}""")) {
            assertTrue(validateScreenResponse(response(listOf(candidate())),1,true){json(bad)} is SearchOutcome.Unavailable)
        }
        assertTrue(validateScreenResponse(response(listOf(candidate()),InferenceSource.ON_DEVICE),1,true){error("no decode")} is SearchOutcome.Unavailable)
        assertTrue(validateScreenResponse(response(listOf(candidate(finish=FinishReason.MAX_TOKENS))),1,true){error("no decode")} is SearchOutcome.Unavailable)
        val cloud=FirebaseScreenSuggestions(app)
        CloudConsent(app).permit(true)
        kotlinx.coroutines.runBlocking {
            val invalid=cloud.request(SuggestionInput.Rewrite("","Change tone")) { true } as SearchOutcome.Unavailable
            assertEquals("Rewrite unavailable",invalid.reason)
            assertEquals("Rewrite unavailable",(cloud.request(SuggestionInput.Rewrite("Draft."," ")) { true } as SearchOutcome.Unavailable).reason)
        }
    }

    @Test fun pinnedSdkPromptSchemaAndDecoderUseTheSnapshottedGenerationCount() {
        for (n in listOf(1,3,5)) {
            val sources=listOf(SuggestionInput.Screen(byteArrayOf(1),n),SuggestionInput.FieldText("Typed",count=n),
                SuggestionInput.Starter(count=n),SuggestionInput.FieldText("Typed","One use",n))
            for(source in sources) assertTrue(source.firebaseSystemInstruction().parts.filterIsInstance<TextPart>()
                .single().text.contains("exactly "+source.countWord))
            val schema=draftResponseSchema(n).properties!!.getValue("suggestions")
            assertEquals(n,schema.minItems); assertEquals(n,schema.maxItems)
            val rows=(1..n).joinToString(",") { """{"query":"Distinct draft $it."}""" }
            val payload=kotlinx.serialization.json.Json.parseToJsonElement("""{"version":1,"suggestions":[$rows]}""") as JsonObject
            assertEquals(n,(validateScreenResponse(response(listOf(candidate())),n){payload} as SearchOutcome.Ready).suggestions.size)
            assertTrue(payload.toCloudCards(if(n==1) 5 else 1) is SearchOutcome.Unavailable)
        }
    }

    @Test fun malformedOptionalTiersKeepTheirBaseAndTruncatedStructuredResponsesStayUnavailable() {
        val json = kotlinx.serialization.json.Json.parseToJsonElement("""{"version":1,"suggestions":[
            {"query":"Keep scope.","longerQueries":["KEEP SCOPE!!!","Keep the scope small.","Keep the scope small.","Too short.","Keep the scope small and agree on one goal."]},
            {"query":"Check timing.","longerQueries":[null,3,"hidden\ncontrol",{"x":"y"},"Check timing before you begin."]},
            {"query":"Track cost.","longerQueries":false}]}""") as JsonObject
        val cards=(validateScreenResponse(response(listOf(candidate()))){json} as SearchOutcome.Ready).suggestions
        assertEquals(3,cards.size)
        assertEquals(listOf("Keep the scope small.","Keep the scope small and agree on one goal."),(2..cards[0].longestIndex).map(cards[0]::textAt))
        assertEquals("Check timing before you begin.",cards[1].textAt(2))
        assertEquals(1,cards[2].longestIndex)
        val truncated=validateScreenResponse(response(listOf(candidate(finish=FinishReason.MAX_TOKENS)))) { error("Truncated JSON must never be decoded") }
        assertTrue(truncated is SearchOutcome.Unavailable)
    }

    @Test fun firebaseMessageUsesSameSavedInstructionWithExactlyTheChosenSource() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val prompt = "Suggest ways to wrap up this thread"
        assertTrue(GlobalPrompt(context).save(prompt))
        val screen = SuggestionInput.Screen(byteArrayOf(7, 9)).firebaseMessage(context).parts
        assertEquals(2, screen.size)
        assertTrue(screen.first() is InlineDataPart)
        assertEquals(prompt, (screen.last() as TextPart).text)

        val field = SuggestionInput.FieldText("Try an overnight train").firebaseMessage(context).parts
        assertEquals(listOf("Try an overnight train", prompt), field.map { (it as TextPart).text })

        val starter = SuggestionInput.Starter()
        val blank = starter.firebaseMessage(context).parts
        assertEquals(listOf(prompt), blank.map { (it as TextPart).text })
        assertTrue(starter.contextRule().contains("three varied standalone starter ideas"))
    }

    @Test fun oneTimeVoiceAndSavedInstructionsReachOnlyTextPartsInTheSdkMessage() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        GlobalPrompt(context).save("Plan an outing")
        val field = SuggestionInput.FieldText("Tuesday", "Keep it local")
        val blank = SuggestionInput.Starter("Keep it local")
        fun parts(input: SuggestionInput) = input.firebaseMessage(context).parts.map { (it as TextPart).text }
        assertEquals(listOf("Tuesday","Plan an outing","One-time voice instruction: Keep it local"),parts(field))
        assertEquals(listOf("Plan an outing","One-time voice instruction: Keep it local"),parts(blank))
        assertEquals(listOf("Plan an outing"),parts(SuggestionInput.Starter()))
        assertEquals("Plan an outing",GlobalPrompt(context).customInstruction())
    }

    @Test fun unusableResponsesAreRejectedBeforeObjectDecoding() {
        val ok=candidate()
        val bad=listOf(response(listOf(ok),InferenceSource.ON_DEVICE),response(listOf(ok),feedback=feedback(BlockReason.SAFETY)),
            response(emptyList()),response(listOf(ok,ok)),response(listOf(candidate(content {}))),
            response(listOf(candidate(content { inlineData(byteArrayOf(2),"image/jpeg") }))),
            response(listOf(candidate(finish=FinishReason.MAX_TOKENS))),response(listOf(candidate(finish=null))))
        for(case in bad) {
            assertTrue(validateScreenResponse(case){error("must not decode this candidate")} is SearchOutcome.Unavailable)
        }
    }
    @Test fun onlyThreeValidatedObjectsCanProduceCloudCards() {
        val good = response(listOf(candidate()), feedback=feedback(null))
        fun reason(value: SearchOutcome) = (value as SearchOutcome.Unavailable).reason
        assertEquals(DraftFailure.DECODE.unavailable().reason, reason(validateScreenResponse(good) { null }))
        assertEquals(DraftFailure.DECODE.unavailable().reason, reason(validateScreenResponse(good) { error("fictional private marker") }))
        assertEquals(DraftFailure.DECODE.unavailable().reason, reason(sdkResult("fictional malformed wire")))
        assertEquals(DraftFailure.COUNT.unavailable().reason, reason(sdkResult("""{"version":1,"suggestions":[]}""")))
        val cancelled = java.util.concurrent.CancellationException()
        try {
            validateScreenResponse(good) { throw cancelled }
            fail("Cancellation was swallowed")
        } catch (expected: java.util.concurrent.CancellationException) {
            assertSame(cancelled, expected)
        }
        val result = validateScreenResponse(good) { conferenceResponse() } as SearchOutcome.Ready
        assertEquals(Origin.CLOUD, result.origin)
        assertEquals(3, result.suggestions.size)
    }
    private val workshop = listOf("Testing one change at a time helps isolate its effect.",
        "A small project makes it easier to learn from an early prototype.",
        "Building an early prototype makes assumptions easier to test.")

    @Suppress("UNCHECKED_CAST")
    private fun sdkResult(wire: String): SearchOutcome {
        val raw = response(listOf(candidate(content { text(wire) })))
        val parsed = GenerateObjectResponse::class.java.constructors.single { it.parameterCount == 3 }
            .newInstance(raw, draftResponseSchema(), null) as GenerateObjectResponse<JsonObject>
        return validateScreenResponse(raw) { parsed.getObject() }
    }

    private fun workshopWire(metadata: (String) -> String): String {
        val rows = workshop.joinToString { draft -> """{"query":"$draft"${metadata(draft)}}""" }
        return """{"version":1,"suggestions":[$rows]}"""
    }

    @Test fun threeWorkshopAnswersSurviveDuplicatePresentationAndUnorderedLengths() {
        val wire = workshopWire { draft -> ""","id":"1","teaser":"Workshop","shortQuery":"$draft","extendedQuery":"$draft" """ }
        val result = sdkResult(wire)
        assertTrue("Three distinct, insertable workshop answers must survive", result is SearchOutcome.Ready)
        assertEquals(workshop, (result as SearchOutcome.Ready).suggestions.map { it.query })
    }

    @Test fun incorrectlyTypedOrOversizedOptionalValuesKeepTheirCanonicalWorkshopAnswers() {
        val wire = workshopWire { ""","shortQuery":123,"extendedQuery":"${"x".repeat(MAX_DRAFT_CODE_POINTS + 1)}" """ }
        val result = sdkResult(wire) as SearchOutcome.Ready
        assertEquals(workshop, result.suggestions.map { it.query })
        assertTrue(result.suggestions.all { it.shortQuery == it.query && it.extendedQuery == it.query })
    }

    @Test fun threeWorkshopAnswersNeedNoModelOwnedPresentation() {
        val result = sdkResult(workshopWire { "" })
        assertTrue("Three distinct workshop answers need only the canonical field", result is SearchOutcome.Ready)
    }
}
