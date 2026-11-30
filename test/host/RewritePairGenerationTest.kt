package dev.suggestanywhere.localtest

import android.content.Context
import com.google.firebase.ai.type.TextPart
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31],manifest=Config.NONE)
class RewritePairGenerationTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Test fun activePairIsExclusiveAndPersistsEditableDirections() {
        val pairs = RewriteOptions(ctx)
        assertEquals(listOf("Shorter", "Formal"), pairs.pairs().map { it.first.label })
        assertEquals(RewritePair.LENGTH, pairs.activePair())
        assertTrue(pairs.savePair("tone", RewriteDirection("Polished", "Use a polished tone"),
            RewriteDirection("Warm", "Use a warm tone")))
        pairs.selectPair("tone")
        assertEquals("Polished", RewriteOptions(ctx).activePair().first.label)
        assertFalse(pairs.savePair("tone", RewriteDirection("Same", "Edit A"), RewriteDirection("same", "Edit B")))
        assertTrue(pairs.removePair("tone"))
        assertEquals(RewritePair.LENGTH, pairs.activePair())
        assertFalse(pairs.removePair("length"))
    }

    @Test fun templateExpandsOnceAndDistinguishesContextSources() {
        val saved = GlobalPrompt(ctx)
        assertFalse(saved.saveAdvanced("Unknown {nope}"))
        assertTrue(saved.saveAdvanced("{count}|{steering}|{screenAttached}|{contextSource}|{firstLabel}|{firstInstruction}|{secondLabel}|{secondInstruction}"))
        val rendered = saved.requestInstruction(2, true, "screen + selection", RewritePair.TONE, "{count}")
        assertTrue(rendered.startsWith("2|") && rendered.contains("{count}|yes|screen + selection|Formal|"))
        assertTrue(rendered.contains("|Casual|"))
        assertTrue(saved.requestInstruction(2, false, "clipboard", RewritePair.LENGTH, "Help").contains("|no|clipboard|"))
    }

    @Test fun selectedAndClipboardPayloadsOnlyCarryChosenInputAndPair() {
        val pair = RewritePair.TONE
        val selected = SuggestionInput.FieldText("Selected source.", count = 1,
            source = "selection", steering = "Keep it clear.")
        val msg = selected.firebaseMessage(ctx, pair).parts
        assertEquals(4, msg.size)
        val parts = msg.filterIsInstance<TextPart>().map { it.text }
        assertEquals("Selected source.", parts.first())
        assertTrue(parts[1].contains("Keep it clear."))
        assertTrue(parts[2].contains(pair.first.instruction))
        assertTrue(parts[3].contains(pair.second.instruction))
        assertTrue(selected.firebaseSystemInstruction(pair).parts.filterIsInstance<TextPart>().single().text
            .contains("preserving its facts"))
        val combined = SuggestionInput.Screen(byteArrayOf(1, 2, 3), 1, "Improve clarity.", "Selected only.")
        val screenMessage = combined.firebaseMessage(ctx, pair).parts
        assertEquals(5, screenMessage.size)
        assertEquals("Selected only.", screenMessage.filterIsInstance<TextPart>().first().text)
    }

    @Test fun cloudSchemaKeepsBothCachedVariantsBoundToSnapshot() {
        val schema = draftResponseSchema(1, RewritePair.TONE)
        val row = schema.properties!!.getValue("suggestions").items!!
        assertTrue(row.properties!!.keys.containsAll(listOf("query","firstVariant","secondVariant")))
        val valid = Json.parseToJsonElement("""{"version":1,"suggestions":[{"query":"Meet tomorrow","firstVariant":"I propose we meet tomorrow.","secondVariant":"See you tomorrow!"}]}""") as JsonObject
        val card = (valid.toCloudCards(1, pair = RewritePair.TONE) as SearchOutcome.Ready).suggestions.single()
        assertEquals(RewritePair.TONE, card.pair)
        assertEquals("I propose we meet tomorrow.", card.firstVariant)
        assertEquals("See you tomorrow!", card.secondVariant)
        val duplicate = Json.parseToJsonElement("""{"version":1,"suggestions":[{"query":"Meet tomorrow","firstVariant":"Meet tomorrow","secondVariant":"See you tomorrow!"}]}""") as JsonObject
        assertTrue(duplicate.toCloudCards(1, pair = RewritePair.TONE) is SearchOutcome.Unavailable)
    }
    @Test fun defaultLengthPairEnablesBothFirstTapsAndAdditionalLongerSteps() {
        val schema = draftResponseSchema(1, RewritePair.LENGTH).properties!!.getValue("suggestions").items!!
        assertEquals(setOf("query","firstVariant","secondVariant"), schema.required!!.toSet())
        assertEquals(4, schema.properties!!.getValue("longerQueries").maxItems)
        val json = Json.parseToJsonElement("""{"version":1,"suggestions":[{
            "query":"Meet tomorrow for lunch",
            "firstVariant":"Lunch tomorrow",
            "secondVariant":"Meet tomorrow for lunch at the station",
            "longerQueries":["Meet tomorrow for lunch at the station","Let's meet tomorrow for lunch at the station if you can make it","Let's meet tomorrow for lunch at the station if you can make it at about noon"]
        }]}""") as JsonObject
        val card = (json.toCloudCards(1, pair = RewritePair.LENGTH) as SearchOutcome.Ready).suggestions.single()
        assertEquals(0, card.shortestIndex)
        assertEquals("Lunch tomorrow", card.textAt(0))
        assertEquals(4, card.longestIndex)
        assertEquals("Meet tomorrow for lunch at the station", card.textAt(2))
        assertTrue(card.textAt(3).length > card.textAt(2).length && card.textAt(4).length > card.textAt(3).length)
        val minimal = Json.parseToJsonElement("""{"version":1,"suggestions":[{
            "query":"Meet tomorrow for lunch",
            "firstVariant":"Lunch tomorrow",
            "secondVariant":"Meet tomorrow for lunch at the station"
        }]}""") as JsonObject
        val minCard = (minimal.toCloudCards(1, pair = RewritePair.LENGTH) as SearchOutcome.Ready).suggestions.single()
        assertEquals(0, minCard.shortestIndex)
        assertEquals(2, minCard.longestIndex)
    }
    @Test fun invalidAdvancedTemplatesDontReplaceSavedTemplateAndResetToSimpleMode() {
        val prompt = GlobalPrompt(ctx)
        assertTrue(prompt.save("Saved preference"))
        assertTrue(prompt.saveAdvanced("Valid {count}"))
        for (bad in listOf("", "Bad {nope}", "Bad {count", "Bad count}", "Bad {{count}}", "x".repeat(2001), "Bad\u0000")) {
            assertFalse(bad, prompt.saveAdvanced(bad))
            assertEquals("Valid {count}", prompt.advancedTemplate())
        }
        assertTrue(prompt.saveAdvanced(null))
        assertNull(prompt.advancedTemplate())
        assertEquals("Saved preference", prompt.requestInstruction(2, false, "selection", RewritePair.TONE, " "))
    }

    @Test fun corruptPairStorageAndUnknownSelectionRecoverToDefaults() {
        val prefs = ctx.getSharedPreferences("preview_rewrite_options", Context.MODE_PRIVATE)
        val store = RewriteOptions(prefs)
        for (value in listOf("{", "[]", kotlinx.serialization.json.Json.encodeToString(listOf(RewritePair.TONE, RewritePair.TONE)),
            kotlinx.serialization.json.Json.encodeToString(listOf(RewritePair.TONE.copy(first = RewriteDirection("Insert", "Change tone.")))))) {
            prefs.edit().putString("pairs", value).putString("active_pair", "missing").apply()
            assertEquals(listOf(RewritePair.LENGTH, RewritePair.TONE), store.pairs())
            assertEquals(RewritePair.LENGTH, store.activePair())
        }
        store.selectPair("no-such-pair")
        assertEquals(RewritePair.LENGTH, store.activePair())
        assertFalse(store.savePair("missing", RewritePair.TONE.first, RewritePair.TONE.second))
        assertFalse(store.removePair("missing"))
        repeat(RewriteOptions.MAX_PAIRS - 2) {
            assertTrue(store.savePair(null, RewriteDirection("Light", "Use clear language."),
                RewriteDirection("Detailed", "Use examples.")))
        }
        assertFalse(store.savePair(null, RewritePair.TONE.first, RewritePair.TONE.second))
        assertTrue(store.savePair("tone", RewritePair.TONE.first, RewritePair.TONE.second))
    }

    @Test fun pairParserRejectsMalformedMissingDuplicateAndReversedVariants() {
        fun outcome(fields: String, pair: RewritePair = RewritePair.TONE) = cloudCards(fields, pair)
        assertTrue(outcome("") is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":"Short only"""") is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":17,"secondVariant":"Alternative wording"""") is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":"Short","secondVariant":"   """") is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":"Short","secondVariant":"newline\nnot allowed"""") is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":"Same","secondVariant":" SAME """") is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":"first","secondVariant":"second","extra":"value"""") is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":"A longer first version","secondVariant":"Short"""", RewritePair.LENGTH)
            is SearchOutcome.Unavailable)
        assertTrue(outcome(""","firstVariant":"Short","secondVariant":"Exactly 16 chars"""", RewritePair.LENGTH)
            is SearchOutcome.Unavailable)
    }

    @Test fun lengthLadderSkipsBadOptionalItemsWithoutPoisoningBaseDraft() {
        val result = cloudCards(""","firstVariant":"Meet",
            "secondVariant":"Meet for lunch at noon",
            "longerQueries":[0,"Sorted\nout","Late","Meet for lunch at noon!!!","Meet for lunch at noon on Monday"]""",
            RewritePair.LENGTH) as SearchOutcome.Ready
        val card = result.suggestions.single()
        assertEquals(3, card.longestIndex)
        assertEquals("Meet for lunch at noon on Monday", card.textAt(3))
        assertEquals("Meet for lunch at noon", card.textAt(2))
    }

    @Test fun cloudSystemInstructionsKeepContextAndRewriteOperationsSeparate() {
        fun rules(input: SuggestionInput, pair: RewritePair? = null) =
            input.firebaseSystemInstruction(pair).parts.filterIsInstance<TextPart>().single().text
        assertTrue(rules(SuggestionInput.Screen(byteArrayOf(1), 1), RewritePair.LENGTH).contains("focused editable field"))
        val chosen = rules(SuggestionInput.Screen(byteArrayOf(1), 1, selectedText = "Chosen text"), RewritePair.LENGTH)
        assertTrue(chosen.contains("Rewrite the user-selected text"))
        assertTrue(chosen.contains("Use the image only for background context"))
        assertFalse(chosen.contains("answer its visible question"))
        assertTrue(chosen.contains("Do not shorten the source unless requested"))
        assertTrue(rules(SuggestionInput.FieldText("Raw source", source = "clipboard"), RewritePair.TONE).contains("preserving its facts"))
        assertTrue(rules(SuggestionInput.FieldText("Editor"), RewritePair.TONE).contains("editor context"))
        assertTrue(rules(SuggestionInput.Starter(count = 5), RewritePair.TONE).contains("five varied standalone starter ideas"))
        assertTrue(rules(SuggestionInput.Rewrite("Draft", "Edit it")).contains("one complete ready-to-insert draft"))
    }

    @Test fun explicitRewriteKeepsDistinctDraftsAndDisablesEquivalentVariants() {
        val json = Json.parseToJsonElement("""{"version":1,"suggestions":[
            {"query":"Please call today.","firstVariant":"Please call today",
             "secondVariant":"Could you give me a ring today?"},
            {"query":" PLEASE CALL TODAY! ","firstVariant":"Call today.","secondVariant":"Please give me a call today."},
            {"query":"Give me a call this afternoon.","firstVariant":"Could you ring this afternoon?",
             "secondVariant":"Could you ring this afternoon."}
        ]}""") as JsonObject
        val strict = json.toCloudCards(3, pair = RewritePair.TONE) as SearchOutcome.Ready
        assertEquals(3, strict.suggestions.size) // Normal Suggest keeps its prior definition of duplicate.
        val relaxed = json.toCloudCards(3, pair = RewritePair.TONE, explicitRewrite = true) as SearchOutcome.Ready
        assertEquals(listOf("Please call today.", "Give me a call this afternoon."), relaxed.suggestions.map { it.query })
        assertNull(relaxed.suggestions[0].firstVariant)
        assertEquals("Could you give me a ring today?", relaxed.suggestions[0].secondVariant)
        assertEquals("Could you ring this afternoon?", relaxed.suggestions[1].firstVariant)
        assertNull(relaxed.suggestions[1].secondVariant)
        val exact = JsonObject(json + ("suggestions" to kotlinx.serialization.json.JsonArray(
            listOf((json.getValue("suggestions") as kotlinx.serialization.json.JsonArray).first()).let { it + it })))
        assertEquals(DraftFailure.DRAFT_DUPLICATE.unavailable().reason,
            (exact.toCloudCards(2, pair = RewritePair.TONE) as SearchOutcome.Unavailable).reason)
        assertEquals(1,(exact.toCloudCards(2, pair = RewritePair.TONE, explicitRewrite = true) as SearchOutcome.Ready).suggestions.size)
        assertEquals(DraftFailure.COUNT.unavailable().reason,
            (exact.toCloudCards(3, pair = RewritePair.TONE, explicitRewrite = true) as SearchOutcome.Unavailable).reason)
    }

    @Test fun explicitRewriteRejectsMalformedDuplicateRowsAndUsesNextLongerCachedCandidate() {
        val json = Json.parseToJsonElement("""{"version":1,"suggestions":[
            {"query":"Please call today.","firstVariant":"Call today.","secondVariant":"Please call today !!!",
            "longerQueries":["Please call today before the office closes."]}
        ]}""") as JsonObject
        val result = json.toCloudCards(1, pair = RewritePair.LENGTH, explicitRewrite = true) as SearchOutcome.Ready
        assertEquals("Call today.",result.suggestions.single().textAt(0))
        assertEquals("Please call today before the office closes.",result.suggestions.single().textAt(2))
        val invalid = Json.parseToJsonElement("""{"version":1,"suggestions":[
            {"query":"A valid draft","firstVariant":"First valid alternative","secondVariant":"Second valid alternative"},
            {"query":"A valid draft","firstVariant":"First valid alternative","secondVariant":"\nInvalid"}
        ]}""") as JsonObject
        assertEquals(DraftFailure.VARIANTS.unavailable().reason,
            (invalid.toCloudCards(2, pair = RewritePair.TONE, explicitRewrite = true) as SearchOutcome.Unavailable).reason)
    }

    private fun cloudCards(fields: String, pair: RewritePair): SearchOutcome =
        (Json.parseToJsonElement("""{"version":1,"suggestions":[{"query":"Exactly 16 chars"$fields}]}""") as JsonObject)
            .toCloudCards(1, pair = pair)
}
