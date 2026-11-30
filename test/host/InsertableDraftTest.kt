package dev.suggestanywhere.localtest

import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.TextPart
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

private const val question = "What did you enjoy most about the conference?"

// A synthetic blank form. Only the JPEG contains the field question.
internal fun conferenceScreen(): ByteArray {
    val image = BufferedImage(560, 160, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
        graphics.color = Color.WHITE
        graphics.fillRect(0, 0, image.width, image.height)
        graphics.color = Color.BLACK
        graphics.drawString(question, 18, 38)
        graphics.drawRect(18, 53, 510, 42)
        graphics.drawString("Submit", 20, 129)
    } finally {
        graphics.dispose()
    }
    return ByteArrayOutputStream().use { stream ->
        check(ImageIO.write(image, "jpeg", stream))
        stream.toByteArray()
    }
}

internal fun conferenceResponse(): JsonObject {
    val json = """
        {"version":1,"suggestions":[
          {"id":"overall","teaser":"I enjoyed the conference overall.","shortQuery":"I enjoyed it overall.","query":"I enjoyed the conference overall.","extendedQuery":"I enjoyed the conference overall and would find it hard to choose just one highlight."},
          {"id":"reflect","teaser":"I’m still reflecting","shortQuery":"I’m still reflecting.","query":"I’m still reflecting on what I enjoyed most.","extendedQuery":"I’m still reflecting on what I enjoyed most and would like a little more time to answer."},
          {"id":"no-favorite","teaser":"No single part","shortQuery":"No single favorite.","query":"No single part stands out as my favorite.","extendedQuery":"No single part stands out as my favorite when I think back on the conference as a whole."}
        ]}
    """.trimIndent()
    return Json.parseToJsonElement(json).jsonObject
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class InsertableDraftTest {
    private fun systemRule(input: SuggestionInput): String =
        (input.firebaseSystemInstruction().parts.single() as TextPart).text

    @Test fun blankConferenceFormAsksForAnAnswerToTheFocusedQuestion() {
        val jpeg = conferenceScreen()
        val screen = SuggestionInput.Screen(jpeg)
        val parts = screen.firebaseMessage(RuntimeEnvironment.getApplication()).parts
        assertEquals(2, parts.size)
        assertArrayEquals(jpeg, (parts.first() as InlineDataPart).inlineData)
        assertFalse((parts.last() as TextPart).text.contains(question))
        val rule = systemRule(screen)
        assertTrue("Use the visible field question instead of the page controls", rule.contains("answer its visible question"))
        assertTrue("Avoid invented conference experiences", rule.contains("Do not invent specific experiences"))
    }

    @Test fun everyRequestInstructsTheModelToWriteThreeInsertableDrafts() {
        val sources = listOf(
            SuggestionInput.Screen(conferenceScreen()),
            SuggestionInput.FieldText("I liked"),
            SuggestionInput.FieldText("I liked", "Be concise"),
            SuggestionInput.Starter(),
            SuggestionInput.Starter("Ask a friendly question")
        )
        for (source in sources) {
            val rule = systemRule(source)
            assertTrue("Each source must ask for verbatim draft text", rule.contains("insert verbatim"))
            assertTrue(rule.contains("exactly three distinct"))
            assertTrue(rule.contains("complete answer in query"))
            assertTrue(rule.contains("four or five longerQueries"))
            assertTrue(rule.contains("click, navigate, submit, or review"))
            assertFalse(rule.contains("next-step suggestions"))
        }
    }

    @Test fun structuredConferenceFixtureKeepsTheFullAnswerForEachLength() {
        val response = conferenceResponse()
        val cards = (response.toCloudCards() as SearchOutcome.Ready).suggestions
        assertEquals(3, cards.size)
        assertEquals("I enjoyed it overall.", cards.first().shortQuery)
        assertEquals("I enjoyed the conference overall.", cards.first().query)
        assertEquals(response.getValue("suggestions").jsonArray.map { it.jsonObject.getValue("extendedQuery").jsonPrimitive.content }, cards.map { it.extendedQuery })
    }
}
