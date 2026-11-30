package dev.suggestanywhere.localtest

import android.os.Binder
import android.os.Looper
import android.os.PowerManager
import android.app.KeyguardManager
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputBinding
import android.widget.Button
import android.widget.TextView
import dev.suggestanywhere.firebase.Origin
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31], manifest=Config.NONE)
class KeyboardTest {
    private lateinit var ime: LocalTestKeyboard
    private lateinit var view: View
    private lateinit var info: EditorInfo
    private lateinit var connection: BaseInputConnection
    private val commits=mutableListOf<String>()
    private val reads=mutableListOf<ByteArray>()
    private val sent=mutableListOf<Int>()
    private val cards=(1..3).map { SearchSuggestion(it.toString(),"Choice "+it,"Short "+it,"Medium choice "+it,"Extended longer choice "+it) }
    private val textRequests = mutableListOf<SuggestionInput>()
    private var fieldBefore: String? = null
    private var fieldAfter: String? = null
    private var fieldSelected: String? = null
    private var textReads = 0
    private var visible=1
    private var automatic=true
    private var lastGrab=0L
    private var permitCommit=true
    private var expectedReturnAction: Int? = null
    private val editorActions = mutableListOf<Int>()
    private val driver=object:ProjectionDriver {
        override fun grab(id:Long) {
            lastGrab=id
            if(automatic) deliver(id)
        }
        override fun stopSharing() = ActiveProjection.detach(this)
    }
    private fun deliver(id:Long){
        assertTrue(ScreenCaptureResult.maySample(id))
        val bytes=byteArrayOf(visible.toByte())
        reads.add(bytes)
        ScreenCaptureResult.deliver(id,bytes)
    }
    private fun bind(pkg:String="com.android.chrome", type:Int=0x8c0a1, flags:Int=0x12000005, privateFlag:String?=null) {
        info=EditorInfo().apply { packageName=pkg;inputType=type;imeOptions=flags;fieldId=-1
            privateImeOptions=privateFlag;initialSelStart=0;initialSelEnd=0 }
        connection=object:BaseInputConnection(View(ime),false){
            override fun commitText(text:CharSequence,newCursorPosition:Int):Boolean {
                assertEquals(1,newCursorPosition);commits.add(text.toString());return permitCommit
            }
            override fun performEditorAction(actionCode:Int):Boolean {
                assertEquals("Only explicit Return may run an advertised action", expectedReturnAction, actionCode)
                editorActions.add(actionCode)
                return permitCommit
            }
            override fun sendKeyEvent(event: android.view.KeyEvent): Boolean = error("No implicit Enter key event")
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? {
                textReads++
                return fieldBefore?.takeLast(length)
            }
            override fun getTextAfterCursor(length: Int, flags: Int): CharSequence? {
                textReads++
                return fieldAfter?.take(length)
            }
            override fun getSelectedText(flags: Int): CharSequence? {
                textReads++
                return fieldSelected
            }
        }
        ReflectionHelpers.setField(ime,"mInputBinding",InputBinding(connection,Binder(),11001,200))
        ReflectionHelpers.setField(ime,"mStartedInputConnection",connection)
        ReflectionHelpers.setField(ime,"mInputEditorInfo",info)
        ime.onStartInput(info,false)
    }
    @Before fun setup() {
        ime=Robolectric.buildService(LocalTestKeyboard::class.java).create().get()
        ReflectionHelpers.setField(ime,"mIsInputViewShown",true)
        ReflectionHelpers.setField(ime,"mDecorViewVisible",true)
        CloudConsent(ime).permit(true)
        KeyboardTour.claim(ime)
        bind()
        ActiveProjection.attach(driver)
        view=ime.onCreateInputView()
        ime.requestSuggestions = { input, current ->
            assertTrue(current())
            if (input is SuggestionInput.Screen) sent.add(input.jpeg.single().toInt())
            else textRequests.add(input)
            SearchOutcome.Ready(Origin.CLOUD, cards)
        }
    }
    @After fun clean() { driver.stopSharing();ime.onDestroy() }
    private fun has(text:String)=descendants(view).filterIsInstance<TextView>().any { it.text==text }
    // Start through the actual Use screen control. The fake driver supplies Android's approved frame.
    private fun primeCapture() {
        driver.stopSharing()
        click(view, "Use screen")
        val intent = shadowOf(ime).nextStartedActivity
        assertEquals(ScreenConsentActivity::class.java.name, intent.component!!.className)
        lastGrab = intent.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST, -1)
        ActiveProjection.attach(driver)
        if (automatic) deliver(lastGrab)
    }
    private fun generate() {
        primeCapture();visible++;click(view,"Suggest")
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun returnKey() = descendants(view).filterIsInstance<Button>().single { it.contentDescription?.startsWith("Return") == true }

    @Test fun toolbarKeepsReturnAndSuggestAtRightAcrossStatesAndNarrowWidths() {
        val switcher = button(view, "Floating keyboard switcher")
        fun checkToolbar(screen: String, primary: String) {
            assertSame(switcher, button(view, "Floating keyboard switcher"))
            val labels = listOf("Floating keyboard switcher", "Suggestion mode: Suggest", "Settings", "Return · Next", screen, primary)
            val controls = descendants(view).filterIsInstance<Button>().take(6)
            assertEquals(labels, controls.map { it.contentDescription.toString() })
            val root = view as android.view.ViewGroup
            val touch = (48 * ime.resources.displayMetrics.density).toInt()
            for (dp in listOf(280, 320, 360, 480)) {
                val width = (dp * ime.resources.displayMetrics.density).toInt()
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                root.layout(0, 0, width, root.measuredHeight)
                val boxes = controls.map { control ->
                    assertEquals(control.contentDescription, control.tooltipText)
                    assertTrue(control.width >= touch && control.height >= touch)
                    android.graphics.Rect(0, 0, control.width, control.height).also { root.offsetDescendantRectToMyCoords(control, it) }
                }
                assertEquals(width - root.paddingRight, boxes.last().right)
                assertTrue("Toolbar at ${dp}dp: $boxes", boxes.drop(3).zipWithNext().all { (a,b) -> a.right == b.left })
                assertTrue(boxes.drop(3).maxOf { it.width() } - boxes.drop(3).minOf { it.width() } <= 1)
            }
            val node = controls[4].createAccessibilityNodeInfo()
            assertTrue(node.isCheckable)
            assertEquals(screen == "Stop screen sharing", node.isChecked)
        }
        driver.stopSharing()
        checkToolbar("Use screen", "Suggest")
        ActiveProjection.attach(driver); bind()
        checkToolbar("Stop screen sharing", "Suggest")
        primeCapture()
        checkToolbar("Stop screen sharing", "Suggest")
        click(view, "Suggest")
        checkToolbar("Stop screen sharing", "Cancel")
        shadowOf(Looper.getMainLooper()).idle()
        checkToolbar("Stop screen sharing", "Suggest")
        click(view, "Choice 2")
        checkToolbar("Stop screen sharing", "Suggest")
    }

    @Test fun explicitReturnUsesNewlineOrTheAdvertisedSingleLineActionOnly() {
        for (code in listOf(EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_PREVIOUS,
            EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEND)) {
            bind(type=1, flags=code)
            expectedReturnAction = code
            val size = editorActions.size
            returnKey().performClick()
            assertEquals(size+1, editorActions.size)
            assertTrue(commits.isEmpty())
        }
        bind(type=1 or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE, flags=EditorInfo.IME_ACTION_SEND)
        expectedReturnAction=null
        returnKey().performClick()
        assertEquals(listOf("\n"), commits)
        assertTrue(sent.isEmpty() && textRequests.isEmpty() && reads.isEmpty() && textReads == 0)
    }

    @Test fun multilineReturnReplacesSelectionInAnAndroidEditorAndNeverTriggersSend() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val field = android.widget.EditText(activity.get()).apply {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                imeOptions = EditorInfo.IME_ACTION_SEND
                setText("left DELETE right")
                setSelection(5, 11)
                setOnEditorActionListener { _, _, _ -> error("Multiline Return must not submit") }
            }
            activity.get().setContentView(field)
            val actualInfo = EditorInfo()
            val actual = requireNotNull(field.onCreateInputConnection(actualInfo))
            actualInfo.packageName = "org.fiction.host"
            ReflectionHelpers.setField(ime,"mInputBinding",InputBinding(actual,Binder(),11001,200))
            ReflectionHelpers.setField(ime,"mStartedInputConnection",actual)
            ReflectionHelpers.setField(ime,"mInputEditorInfo",actualInfo)
            ime.onStartInput(actualInfo,false)
            assertEquals("Return", returnKey().contentDescription)
            returnKey().performClick()
            assertEquals("left \n right", field.text.toString())
            assertEquals(6, field.selectionStart)
            assertTrue(sent.isEmpty() && textRequests.isEmpty() && reads.isEmpty())
        } finally { activity.pause().stop().destroy() }
    }

    @Test fun singleLineUnspecifiedSuppressedOrUnknownActionCannotSubmit() {
        for (flags in listOf(EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_UNSPECIFIED,
            EditorInfo.IME_FLAG_NAVIGATE_NEXT, EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_ACTION_SEND, 0xab)) {
            bind(type = 1 or android.text.InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE, flags=flags)
            assertFalse(returnKey().isEnabled)
            returnKey().performClick()
        }
        bind(type=1,flags=EditorInfo.IME_ACTION_SEND)
        info.actionLabel="My action"; info.actionId=0
        ime.onStartInputView(info, false)
        assertFalse(returnKey().isEnabled)
        assertTrue(editorActions.isEmpty() && commits.isEmpty())
        assertEquals(0, textReads)
    }

    @Test fun customReturnRevalidatesTheCurrentActionAndDoesNotRetryAnUnhandledAction() {
        bind(type=1,flags=EditorInfo.IME_ACTION_NONE)
        info.actionLabel="Continue"; info.actionId=128
        ime.onStartInputView(info,false)
        val old = returnKey()
        assertEquals("Return · Continue", old.contentDescription)
        info.actionId=129
        old.performClick()
        assertTrue(editorActions.isEmpty())
        ime.onStartInputView(info,false)
        expectedReturnAction=129
        permitCommit=false
        returnKey().performClick()
        assertEquals(listOf(129), editorActions)
        assertTrue(commits.isEmpty())
        assertTrue(has("Return unavailable"))
        val stale=returnKey()
        bind("org.fiction.another", type=1, flags=EditorInfo.IME_ACTION_SEND)
        stale.performClick()
        ime.onWindowHidden()
        returnKey().performClick()
        assertEquals(listOf(129), editorActions)
    }

    @Test fun ordinaryReturnRemainsLocalWhenCloudAndAppSuggestionsAreOff() {
        bind(type=0xac001, flags=EditorInfo.IME_ACTION_SEND)
        CloudConsent(ime).permit(false)
        SuggestionApps(ime).save(AppMode.BLOCK,setOf(info.packageName))
        assertTrue(has("Suggestions are off for this app"))
        returnKey().performClick()
        assertEquals(listOf("\n"),commits)
        assertEquals(0,textReads)
        assertTrue(sent.isEmpty() && reads.isEmpty() && textRequests.isEmpty() && editorActions.isEmpty())
    }

    @Test fun geminiMultilineEditorSupportsExplicitSuggestInsertAndLocalNewline() {
        for (pkg in listOf("com.google.android.googlequicksearchbox", "org.fiction.chat")) {
            bind(pkg, type=0xac001, flags=0x44000006, privateFlag="handlesSendAction")
            assertTrue("Ordinary multiline editor must support explicit generation", button(view, "Suggest").isEnabled)
            val previous = sent.size
            click(view, "Suggest")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(previous+1, sent.size)
            click(view, "Choice 2")
            val writes = commits.size
            click(view, "Insert")
            assertEquals(writes+1, commits.size)
            assertEquals("Medium choice 2", commits.last())
            returnKey().performClick()
            assertEquals("\n", commits.last())
            assertEquals(previous+1, sent.size)
        }
        for ((type, flags, hint) in listOf(Triple(0xac081, 0x44000006, ""), Triple(0xac0e1, 0x44000006, ""),
            Triple(0xac001, 0x45000006, ""), Triple(0xac001, 0x44000006, "incognito"),
            Triple(0xac001, 0x44000006, "sensitive"), Triple(2, 0x44000006, ""))) {
            bind(type=type, flags=flags, privateFlag=hint)
            assertFalse(button(view, "Suggest").isEnabled)
            assertFalse(returnKey().isEnabled)
        }
        assertTrue(editorActions.isEmpty())
    }

    @Test fun blockedEditorDoesNotReadOrDispatchOnSuggest() {
        driver.stopSharing()
        fieldBefore = "Fictional text"
        fieldAfter = ""
        val saved = button(view, "Suggest")
        SuggestionApps(ime).save(AppMode.BLOCK, setOf("com.android.chrome"))
        saved.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, textReads)
        assertTrue(textRequests.isEmpty())
        assertTrue(commits.isEmpty())
    }

    @Test fun blockingDuringCaptureRetiresPixelsAndReallowingCannotResurrectTheRequest() {
        val policy = SuggestionApps(ime)
        val priorSuggest = button(view, "Suggest")
        automatic = false
        click(view, "Suggest")
        val grab = lastGrab
        assertTrue(ScreenCaptureResult.maySample(grab))
        policy.save(AppMode.ONLY, setOf("com.google.android.youtube"))
        assertFalse(ScreenCaptureResult.maySample(grab))
        assertTrue(has("Suggestions are off for this app"))
        assertFalse(button(view, "Suggest").isEnabled)
        assertTrue(button(view, "Stop screen sharing").isEnabled)
        priorSuggest.performClick()
        assertNull(shadowOf(ime).nextStartedActivity)
        val late = byteArrayOf(67)
        ScreenCaptureResult.deliver(grab, late)
        assertEquals(0, late.single().toInt())
        assertTrue(sent.isEmpty())
        assertEquals(0, textReads)
        assertSame(driver, ActiveProjection.driver)
        bind("com.google.android.youtube")
        assertTrue(button(view, "Suggest").isEnabled)
        assertFalse(has("Choice 1"))
        bind("com.google.android.youtube", type=0x81)
        assertFalse(button(view, "Suggest").isEnabled)
        click(view, "Stop screen sharing")
        assertNull(ActiveProjection.driver)
    }

    @Test fun blockingInFlightAndReallowingNeverPresentsTheOldReply() {
        driver.stopSharing()
        fieldBefore = ""; fieldAfter = ""
        val pending = CompletableDeferred<SearchOutcome>()
        lateinit var allowed: () -> Boolean
        ime.requestSuggestions = { _, current ->
            allowed = current
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { pending.await() }
        }
        click(view,"Suggest")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(allowed())
        val policy = SuggestionApps(ime)
        policy.save(AppMode.BLOCK, setOf(info.packageName))
        assertFalse(allowed())
        policy.save(AppMode.ALL, emptySet())
        assertFalse(allowed())
        pending.complete(SearchOutcome.Ready(Origin.CLOUD, cards))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(has("Choice 1"))
        assertTrue(commits.isEmpty())
    }

    @Test fun blockingWhileVoiceReturnsWipesTranscriptAndBlocksDispatchAndOldInsert() {
        val policy = SuggestionApps(ime)
        generate(); click(view, "Choice 1")
        val oldInsert = button(view, "Insert")
        val speechForm = openPrompt()
        ime.onFinishInputView(false)
        startRecording(speechForm.get())
        policy.save(AppMode.BLOCK, setOf(info.packageName))
        speech(speechForm.get(),"Use short phrases")
        policy.save(AppMode.ALL, emptySet())
        ime.onStartInputView(info, true)
        oldInsert.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, textReads)
        assertTrue(textRequests.isEmpty())
        assertEquals(1, sent.size)
        assertTrue(commits.isEmpty())
        speechForm.pause().stop().destroy()
    }

    @Test fun suggestIsPrimaryOnlyWhenEligibleIdleAndEmptyAndPreviewActionsHaveLeadingIcons() {
        val primary = buttonFill(button(view, "Suggest"))
        val normal = buttonFill(button(view, "Floating keyboard switcher"))
        assertNotEquals(normal, primary)
        click(view, "Suggest")
        assertEquals(normal, buttonFill(button(view, "Cancel")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(normal, buttonFill(button(view, "Suggest")))
        for (preview in cards) assertNull(button(view, preview.teaser).compoundDrawablesRelative[0])
        click(view, "Choice 1")
        val actions = listOf("Back", "Shorter", "Longer", "Insert").map { button(view, it) }
        assertEquals(listOf(ToolIcon.BACK, ToolIcon.SHORTER, ToolIcon.LONGER, ToolIcon.INSERT).map { it.shape },
            actions.map { glyphShape(it.compoundDrawablesRelative[0]) })
        val width = (320 * ime.resources.displayMetrics.density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, width, view.measuredHeight)
        assertTrue(actions.all { it.left >= 0 && it.right <= width })
        for (action in actions) {
            assertEquals(action.text, action.contentDescription)
            assertNotNull(action.compoundDrawablesRelative[0])
        }
        assertEquals(normal, buttonFill(button(view, "Suggest")))
        click(view, "Insert")
        assertEquals(primary, buttonFill(button(view, "Suggest")))
        bind(type=0x81)
        assertFalse(button(view, "Suggest").isEnabled)
        assertEquals(normal, buttonFill(button(view, "Suggest")))
        CloudConsent(ime).permit(false); bind()
        assertEquals(normal, buttonFill(button(view, "Cloud settings")))
    }

    @Test fun previewActionsUseEqualCardAlignedCellsAtEachWidth() {
        generate()
        val root = view as android.view.ViewGroup
        val density = ime.resources.displayMetrics.density
        fun resize(dp:Int) {
            val width = (dp*density).toInt()
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),0)
            root.layout(0,0,width,root.measuredHeight)
        }
        fun bounds(v:View) = android.graphics.Rect(0,0,v.width,v.height).also { root.offsetDescendantRectToMyCoords(v,it) }
        resize(480)
        val card = bounds(button(view,"Choice 1"))
        click(view,"Choice 1")
        for (dp in listOf(480,360,320,280)) {
            resize(dp)
            val controls = listOf("Back","Shorter","Longer","Insert").map { button(view,it) }
            val boxes = controls.map(::bounds)
            assertTrue("Equal action widths at $dp dp", boxes.maxOf { it.width() } - boxes.minOf { it.width() } <= 1)
            assertTrue(boxes.all { it.height() == boxes.first().height() && it.height() >= (48*density).toInt() })
            assertEquals(card.left,boxes.first().left)
            assertEquals((dp*density).toInt()-card.left, boxes.last().right)
            assertTrue(controls.all { it.compoundDrawablePadding >= (7*density).toInt() && it.textSize >= 14*ime.resources.displayMetrics.scaledDensity })
            assertTrue(controls.all { it.lineCount == 1 })
            assertNotEquals(buttonFill(controls.first()), buttonFill(controls.last()))
            if (dp >= 480) assertEquals(1, boxes.map { it.top }.distinct().size)
            else assertTrue(boxes.map { it.top }.distinct().size <= 2)
        }
    }

    @Test fun screenReadyStatusReflectsCloudConsent() {
        primeCapture()
        assertTrue("Cloud-on capture should show Screen ready", has("Screen ready"))

        CloudConsent(ime).permit(false)
        bind()
        primeCapture()
        assertTrue(has("Screen ready · cloud off"))
        assertTrue(sent.isEmpty())
    }

    @Test fun conferenceCardPreviewsAndInsertsItsFullDraftOnlyAfterTap() {
        val jpeg = conferenceScreen()
        val drafts = (conferenceResponse().toCloudCards() as SearchOutcome.Ready).suggestions
        ime.requestSuggestions = { input, stillCurrent ->
            assertTrue(stillCurrent())
            assertArrayEquals(jpeg, (input as SuggestionInput.Screen).jpeg)
            SearchOutcome.Ready(Origin.CLOUD, drafts)
        }
        primeCapture()
        automatic = false
        click(view, "Suggest")
        assertTrue(ScreenCaptureResult.maySample(lastGrab))
        ScreenCaptureResult.deliver(lastGrab, jpeg.copyOf())
        shadowOf(Looper.getMainLooper()).idle()

        drafts.forEach { card ->
            assertTrue(has(card.teaser))
            click(view, card.teaser)
            assertTrue(has(card.query))
            click(view, "Back")
        }
        click(view, drafts[1].teaser)
        assertTrue(commits.isEmpty())
        click(view, "Insert")
        assertEquals(listOf("I’m still reflecting on what I enjoyed most."), commits)
    }

    @Test fun canonicalOnlyCardOffersItsFullDraftAndExplicitInsert() {
        val wire = """{"version":1,"suggestions":[{"query":"Test one change."},{"query":"Start with a small project."},{"query":"Build an early prototype."}]}"""
        ime.requestSuggestions = { _, _ ->
            (kotlinx.serialization.json.Json.parseToJsonElement(wire) as kotlinx.serialization.json.JsonObject).toCloudCards()
        }
        generate()
        click(view, "Test one change.")
        assertTrue(has("Test one change."))
        assertFalse(button(view,"Shorter").isEnabled)
        assertFalse(button(view,"Longer").isEnabled)
        button(view,"Longer").performClick()
        assertTrue(has("Test one change."))
        assertTrue(commits.isEmpty())
        click(view, "Insert")
        assertEquals(listOf("Test one change."), commits)
    }

    @Test fun customStylesRefineDisplayedDraftCacheExactPairsAndOnlyInsertOnTap() {
        val settings=RewriteOptions(ime)
        settings.enable("funnier",true)
        val humor=settings.all().single {it.id=="funnier"}.instruction!!
        assertTrue(settings.save(null,"Same style",humor))
        generate(); click(view,"Choice 2"); click(view,"Shorter")
        val initialReads=reads.size
        val calls=mutableListOf<Pair<String,String>>()
        ime.requestSuggestions={input,allowed->
            assertTrue(allowed())
            val req=input as SuggestionInput.Rewrite
            calls += req.draft to req.instruction
            SearchOutcome.Rewritten("Fictional refinement " + calls.size + ".")
        }
        val old=button(view,"Funnier")
        old.performClick();old.performClick()
        assertFalse(button(view,"Insert").isEnabled)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("Short 2" to humor),calls)
        assertTrue(has("Fictional refinement 1."))
        assertFalse(button(view,"Shorter").isEnabled)
        click(view,"Funnier");shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Fictional refinement 1." to humor,calls.last())
        assertTrue(has("Fictional refinement 2."))
        click(view,"Original");assertTrue(has("Short 2"))
        click(view,"Same style");shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2,calls.size)
        assertTrue(has("Fictional refinement 1."))
        assertEquals(initialReads,reads.size);assertEquals(0,textReads)
        assertTrue(commits.isEmpty() && editorActions.isEmpty())
        click(view,"Back");click(view,"Choice 2");click(view,"Shorter");click(view,"Funnier")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3,calls.size)
        click(view,"Insert")
        assertEquals(listOf("Fictional refinement 3."),commits)
        assertTrue(editorActions.isEmpty())
    }

    @Test fun rewritesRejectStaleErrorsCancelPrivacyAndQuotaWithoutMutatingOriginal() {
        val opts=RewriteOptions(ime);opts.enable("socratic",true)
        for (case in listOf("error","invalid","wrong-type","quota","cancel","back","block","field","revoke","disable","expires")) {
            bind()
            CloudConsent(ime).permit(true)
            SuggestionApps(ime).save(AppMode.ALL,emptySet())
            opts.enable("socratic",true)
            ime.quota=CloudQuota { android.os.SystemClock.elapsedRealtime() }
            ime.requestSuggestions={_,_-> SearchOutcome.Ready(Origin.CLOUD,cards) }
            generate();click(view,"Choice 1")
            val reply=CompletableDeferred<SearchOutcome>()
            lateinit var valid:()->Boolean
            var requests=0
            ime.requestSuggestions={_,allowed -> requests++;valid=allowed;kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){reply.await()} }
            click(view,"Socratic");shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1,requests);assertTrue(valid())
            when(case) {
                "cancel"->click(view,"Cancel")
                "back"->click(view,"Back")
                "block"->SuggestionApps(ime).save(AppMode.BLOCK,setOf(info.packageName))
                "field"->bind("com.google.android.youtube")
                "revoke"->CloudConsent(ime).permit(false)
                "disable"->opts.enable("socratic",false)
                "expires"->shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(91))
            }
            val outcome=when(case) {
                "error"->SearchOutcome.Unavailable("App Check unavailable",true)
                "invalid"->SearchOutcome.Rewritten(" ")
                "wrong-type"->SearchOutcome.Ready(Origin.CLOUD,cards)
                "quota"->SearchOutcome.Quota(5000)
                else->SearchOutcome.Rewritten("Unexpected late output")
            }
            if(case in listOf("cancel","back","block","field","revoke","disable","expires")) assertFalse(case,valid())
            reply.complete(outcome);shadowOf(Looper.getMainLooper()).idle()
            assertFalse(has("Unexpected late output"))
            if(case in listOf("error","invalid","wrong-type","quota","cancel","disable")) {
                assertTrue(case,has("Medium choice 1"));assertFalse(has("Original"))
            }
            if(case=="error") assertTrue(has("App Check help"))
            if(case=="quota") assertFalse(button(view,"Socratic").isEnabled)
            assertTrue(commits.isEmpty() && editorActions.isEmpty())
        }
    }

    @Test fun zeroAndManyOptionsRemainReachableWithoutResizingPrimaryPreviewActions() {
        val opt=RewriteOptions(ime)
        opt.enable("shorter",false);opt.enable("longer",false)
        generate();click(view,"Choice 1")
        assertFalse(has("Shorter") || has("Longer") || has("Funnier"))
        assertTrue(button(view,"Back").isEnabled && button(view,"Insert").isEnabled)
        click(view,"Back")
        for(i in 1..18) assertTrue(opt.save(null,"Style $i","Apply style $i."))
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        click(view,"Choice 1")
        val w=(280*ime.resources.displayMetrics.density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),0)
        view.layout(0,0,w,view.measuredHeight)
        assertTrue(kotlin.math.abs(button(view,"Back").width-button(view,"Insert").width)<=1)
        val last=button(view,"Style 18")
        val scroll=last.parent.parent as android.widget.HorizontalScrollView
        scroll.scrollTo(last.right,0)
        assertTrue(scroll.scrollX>0 && last.right-scroll.scrollX<=scroll.width)
        assertTrue(last.height>=48*ime.resources.displayMetrics.density)
        assertEquals("Style 18",last.contentDescription)
        assertTrue(last.width>=last.paint.measureText(last.text.toString()))
        assertTrue(commits.isEmpty())
    }

    @Test fun generationCountIsSnapshottedForScreenTextStarterAndDictatedPrompts() {
        val pref=SuggestionCount(ime)
        val all=mutableListOf<SuggestionInput>()
        ime.requestSuggestions={input,_ ->
            all+=input
            val rows=(1..input.count).joinToString(",") { """{"query":"Counted draft $it."}""" }
            (kotlinx.serialization.json.Json.parseToJsonElement("""{"version":1,"suggestions":[$rows]}""") as kotlinx.serialization.json.JsonObject).toCloudCards(input.count)
        }
        fun checkCards(n:Int) {
            assertEquals(n,descendants(view).filterIsInstance<Button>().count {it.text.startsWith("Counted draft ")})
        }
        pref.save(5);automatic=false;click(view,"Suggest")
        pref.save(1);deliver(lastGrab);shadowOf(Looper.getMainLooper()).idle()
        checkCards(5);assertEquals(5,(all.single() as SuggestionInput.Screen).count)
        driver.stopSharing();fieldBefore="Typed";fieldAfter=""
        click(view,"Suggest");shadowOf(Looper.getMainLooper()).idle()
        checkCards(1);assertEquals(1,(all.last() as SuggestionInput.FieldText).count)
        fieldBefore="";pref.save(3);click(view,"Suggest");shadowOf(Looper.getMainLooper()).idle()
        checkCards(3);assertEquals(3,(all.last() as SuggestionInput.Starter).count)
        pref.save(5)
        val form=openPrompt();startRecording(form.get())
        ime.onFinishInputView(false);speech(form.get(),"One-time request")
        form.pause().stop().destroy()
        ime.onStartInputView(info,true);shadowOf(Looper.getMainLooper()).idle()
        checkCards(5);assertEquals(5,(all.last() as SuggestionInput.Starter).count)
        assertEquals("One-time request",(all.last() as SuggestionInput.Starter).voiceInstruction)
        assertEquals(4,all.size);assertTrue(commits.isEmpty())
    }

    @Test fun activeTonePairUsesBothCachedDraftsWithoutAnotherRequest() {
        var calls = 0
        val tone = RewritePair.TONE
        ime.requestSuggestions = { _, _ ->
            calls++
            SearchOutcome.Ready(Origin.CLOUD, cards.map {
                it.copy(pair = tone, firstVariant = "Professional wording " + it.id,
                    secondVariant = "Friendly wording " + it.id)
            })
        }
        generate()
        click(view, "Choice 1")
        click(view, "Formal"); assertTrue(has("Professional wording 1"))
        click(view, "Casual"); assertTrue(has("Friendly wording 1"))
        click(view, "Original"); assertTrue(has("Medium choice 1"))
        assertEquals(1, calls)
        assertTrue(commits.isEmpty())
    }

    @Test fun settingsGearStartsFreshTaskAndKeepsDirectPromptShortcut() {
        click(view, "Settings")
        val settings = shadowOf(ime).nextStartedActivity
        assertEquals(TestSetupActivity::class.java.name, settings.component?.className)
        val taskFlags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
            android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK or android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        assertEquals(taskFlags, settings.flags and taskFlags)
        button(view, "Settings").performLongClick()
        val prompt = shadowOf(ime).nextStartedActivity
        assertEquals(PromptSettingsActivity::class.java.name, prompt.component?.className)
        assertEquals(taskFlags, prompt.flags and taskFlags)
    }

    @Test fun aSelectionWithChangedTextAtTheSameRangeCannotBeReplaced() {
        driver.stopSharing()
        ime.onUpdateSelection(0, 0, 0, 8, -1, -1)
        fieldSelected = "Old text"
        ime.chooseSuggestionMode(SuggestionMode.REWRITE_SELECTION)
        click(view, "Rewrite selection")
        shadowOf(Looper.getMainLooper()).idle()
        click(view, "Choice 1")
        fieldSelected = "New text"
        click(view, "Insert")
        assertTrue(commits.isEmpty())
        fieldSelected = "Old text"
        click(view, "Insert")
        assertEquals(listOf("Medium choice 1"), commits)
    }

    @Test fun switchingModesDoesNotReadTextAndExplicitSelectionRequestIsBound() {
        driver.stopSharing()
        ime.onUpdateSelection(0, 0, 0, 7, -1, -1)
        fieldSelected = "Old text"
        val previous = textReads
        ime.chooseSuggestionMode(SuggestionMode.REWRITE_SELECTION)
        assertEquals(previous, textReads)
        assertTrue(textRequests.isEmpty())
        ime.requestSuggestions = { input, stillCurrent ->
            assertTrue(stillCurrent())
            textRequests.add(input)
            SearchOutcome.Ready(Origin.CLOUD, cards.take(1))
        }
        click(view, "Rewrite selection")
        shadowOf(Looper.getMainLooper()).idle()
        val request = textRequests.single() as SuggestionInput.FieldText
        assertEquals("selection", request.source)
        assertTrue(has("Choice 1")); assertFalse(has("Choice 2"))
        assertEquals(previous + 1, textReads)
        assertTrue(commits.isEmpty())
        ime.onUpdateSelection(0, 7, 0, 4, -1, -1)
        assertFalse(has("Choice 1"))
    }

    @Test fun rewriteSettingsAreReachableAndDefaultsPreserveLocalLengthActions() {
        val setup=Robolectric.buildActivity(TestSetupActivity::class.java).setup()
        click(setup.get().window.decorView,"Rewrite buttons")
        val intent=shadowOf(setup.get()).nextStartedActivity
        assertTrue(intent.component!!.className.endsWith("RewriteSettingsActivity"))
        generate();click(view,"Choice 1")
        assertTrue(has("Back") && has("Insert") && has("Shorter") && has("Longer"))
        assertFalse(has("Funnier"))
        setup.pause().stop().destroy()
    }

    @Test fun oneFullThreeCardResponseOffersFiveGenuineLocalLongerStepsPerCard() {
        fun texts(subject:String) = listOf("Keep $subject.",
            "Keep $subject in view.", "Keep $subject in view while planning.",
            "Keep $subject in view while planning the first few steps.",
            "Keep $subject in view while planning the first few steps and checking progress.",
            "Keep $subject in view while planning the first few steps, checking progress, and deciding what to try next.")
        val subjects=listOf("scope","timing","cost")
        val json = kotlinx.serialization.json.buildJsonObject {
            put("version",kotlinx.serialization.json.JsonPrimitive(1))
            put("suggestions",kotlinx.serialization.json.JsonArray(subjects.map { subject ->
                val values=texts(subject)
                kotlinx.serialization.json.buildJsonObject {
                    put("query",kotlinx.serialization.json.JsonPrimitive(values.first()))
                    put("shortQuery",kotlinx.serialization.json.JsonPrimitive(subject.replaceFirstChar {it.uppercase()}+"."))
                    put("longerQueries",kotlinx.serialization.json.JsonArray(values.drop(1).map { kotlinx.serialization.json.JsonPrimitive(it) }))
                }
            }))
        }
        var calls=0
        ime.requestSuggestions={_,_ -> calls++;json.toCloudCards()}
        generate()
        for ((n,subject) in subjects.withIndex()) {
            val values=texts(subject)
            click(view,values.first())
            for (value in values.drop(1)) {
                assertTrue(button(view,"Longer").isEnabled)
                click(view,"Longer"); assertTrue(has(value))
            }
            assertFalse(button(view,"Longer").isEnabled)
            if (n==subjects.lastIndex) {
                click(view,"Insert");assertEquals(listOf(values.last()),commits)
            } else {
                for (value in values.dropLast(1).reversed()) {click(view,"Shorter"); assertTrue(has(value))}
                click(view,"Shorter");assertFalse(button(view,"Shorter").isEnabled)
                click(view,"Back")
            }
        }
        assertEquals(1,calls);assertTrue(editorActions.isEmpty())
    }

    @Test fun lengthActionsStayInTheirSlotsAndOnlyVisitAvailableDrafts() {
        val wire = """{"version":1,"suggestions":[{"query":"Try one change.","shortQuery":"Test it.","extendedQuery":"Try one change at a time."},{"query":"Start small.","shortQuery":"Start small.","extendedQuery":"Start with a small project."},{"query":"Check the result.","shortQuery":"Check.","extendedQuery":"Check the result."}]}"""
        val drafts = (kotlinx.serialization.json.Json.parseToJsonElement(wire) as kotlinx.serialization.json.JsonObject).toCloudCards()
        var calls = 0
        ime.requestSuggestions = { _,_ -> calls++; drafts }
        generate()
        val names = listOf("Back","Shorter","Longer","Insert")
        for (width in listOf(280,360,480)) {
            val w = (width * ime.resources.displayMetrics.density).toInt()
            fun boxes(): List<android.graphics.Rect> {
                val root = view as android.view.ViewGroup
                root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),0)
                root.layout(0,0,w,root.measuredHeight)
                val controls = descendants(view).filterIsInstance<Button>().takeLast(4)
                assertEquals(names,controls.map { it.contentDescription })
                return controls.map { android.graphics.Rect(it.left,it.top,it.right,it.bottom) }
            }
            fun checkState(draft:String, shorter:Boolean, longer:Boolean) {
                assertTrue(has(draft))
                assertEquals(shorter,button(view,"Shorter").isEnabled)
                assertEquals(longer,button(view,"Longer").isEnabled)
                val normalInk=button(view,"Back").currentTextColor
                assertEquals(shorter, button(view,"Shorter").currentTextColor == normalInk)
                assertEquals(longer, button(view,"Longer").currentTextColor == normalInk)
            }
            click(view,"Try one change.")
            val initial = boxes()
            checkState("Try one change.",true,true)
            click(view,"Shorter")
            checkState("Test it.",false,true)
            assertEquals(initial,boxes())
            button(view,"Shorter").performClick()
            checkState("Test it.",false,true)
            click(view,"Longer");click(view,"Longer")
            checkState("Try one change at a time.",true,false)
            assertEquals(initial,boxes())
            click(view,"Back");click(view,"Start small.")
            checkState("Start small.",false,true)
            click(view,"Longer");checkState("Start with a small project.",true,false)
            click(view,"Back");click(view,"Check the result.")
            checkState("Check the result.",true,false)
            click(view,"Shorter");checkState("Check.",false,true)
            click(view,"Back")
        }
        assertEquals(1,calls)
        assertTrue(commits.isEmpty() && editorActions.isEmpty())
    }

    @Test fun insertionAddsOnlyMissingSentenceBoundaryInOneCommit() {
        val cases = listOf(
            Triple("That helped", "", ". "), Triple("That helped.", "", " "),
            Triple("Really?", "", " "), Triple("They said “Yes!”", "", " "), Triple("Ask Dr.", "", " "),
            Triple("That helped ", "", ""), Triple("First paragraph\n", "", ""),
            Triple("", "", ""), Triple("Consider:", "", ""), Triple("Split", " here", ""),
            Triple(null, "", ""), Triple("Unknown end", null, "")
        )
        for ((before,after,prefix) in cases) {
            bind()
            val pos=before?.length ?: 0
            ime.onUpdateSelection(0,0,pos,pos,-1,-1)
            fieldBefore=before;fieldAfter=after
            generate();click(view,"Choice 1")
            val insert=button(view,"Insert")
            val count=commits.size
            insert.performClick();insert.performClick()
            assertEquals(count+1,commits.size)
            assertEquals(prefix+"Medium choice 1",commits.last())
        }
        assertTrue(editorActions.isEmpty() && textRequests.isEmpty())
        val settings=Robolectric.buildActivity(TestSetupActivity::class.java).setup()
        val check = descendants(settings.get().window.decorView).filterIsInstance<android.widget.CheckBox>()
            .single { it.text == "Add sentence punctuation and spacing on Insert" }
        assertTrue(check.isChecked)
        check.performClick()
        settings.recreate()
        val restored=descendants(settings.get().window.decorView).filterIsInstance<android.widget.CheckBox>()
            .single { it.text == check.text }
        assertFalse(restored.isChecked)
        fieldBefore="That helped";fieldAfter=""
        val count=textReads
        generate();click(view,"Choice 1");click(view,"Insert")
        assertEquals("Medium choice 1",commits.last())
        assertEquals(count,textReads)
        settings.pause().stop().destroy()
    }

    @Test fun tapBindsOneFreshFrameAndOneCommitWithNoSubmit() {
        primeCapture()
        assertTrue(sent.isEmpty())
        val firstTap=button(view,"Suggest")
        visible=2
        firstTap.performClick()
        firstTap.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(2),sent)
        assertEquals(0, textReads)
        assertTrue(textRequests.isEmpty())
        assertEquals(2,reads.size)
        assertTrue(reads.all { it.single()==0.toByte() })
        assertTrue(has("Firebase · cloud"))
        click(view,"Choice 3");assertTrue(has("Medium choice 3"))
        click(view,"Shorter");assertTrue(has("Short 3"));click(view,"Longer");click(view,"Longer")
        assertTrue(has("Extended longer choice 3"))
        assertTrue(commits.isEmpty())
        click(view,"Back");click(view,"Choice 2")
        val insert=button(view,"Insert")
        insert.performClick();insert.performClick()
        assertEquals(listOf("Medium choice 2"),commits)
        assertTrue(has("Inserted"))
        assertFalse(ime.onEvaluateFullscreenMode())
        click(view,"Floating keyboard switcher")
    }
    @Test fun aStopAlreadyInTheMainQueueWinsOverCloudDispatch() {
        primeCapture()
        automatic=false
        click(view,"Suggest")
        val handler=android.os.Handler(Looper.getMainLooper())
        handler.post { deliver(lastGrab) }
        handler.post { driver.stopSharing() }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the frame must not reach Firebase after a queued projection stop",sent.isEmpty())
        assertTrue(reads.all { it.single()==0.toByte() })
        assertFalse(has("Choice 1"))
    }
    @Test fun keyboardUsesOnlyCurrentFieldOnTapAndCanRerollAfterDenial() {
        driver.stopSharing()
        fieldBefore = "Which "
        fieldAfter = "station?"
        click(view, "Use screen")
        val id = shadowOf(ime).nextStartedActivity.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST, 0)
        // The permission activity's negative system result and first-use Cancel both return null.
        ScreenCaptureResult.deliver(id, null)
        assertEquals(0, textReads)
        assertTrue(textRequests.isEmpty())
        click(view, "Suggest")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Which station?", (textRequests.single() as SuggestionInput.FieldText).text)
        assertTrue(reads.isEmpty())
        click(view, "Choice 1")
        assertTrue(commits.isEmpty())
        click(view, "Back")
        fieldBefore = ""
        fieldAfter = ""
        click(view, "Suggest")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textRequests.last() is SuggestionInput.Starter)
        assertEquals(2, textRequests.size)
        assertTrue(reads.isEmpty())
        click(view, "Choice 2")
        val insert = button(view, "Insert")
        insert.performClick()
        insert.performClick()
        assertEquals(listOf("Medium choice 2"), commits)
    }

    @Test fun cancelWithoutSharingStillAllowsStarterAndStalePermissionCannotCapture() {
        driver.stopSharing()
        fieldBefore = ""
        fieldAfter = ""
        click(view, "Use screen")
        val id = shadowOf(ime).nextStartedActivity.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST, 0)
        click(view, "Cancel")
        assertFalse(ScreenCaptureResult.pending(id))
        click(view, "Suggest")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textRequests.single() is SuggestionInput.Starter)
        assertTrue(reads.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun textRequestsRefuseUnavailableAndProtectedEditorsBeforeDispatch() {
        driver.stopSharing()
        click(view, "Suggest")
        assertTrue(has("Field text unavailable"))
        assertTrue(textRequests.isEmpty())
        val old = button(view, "Suggest")
        val allowedReads = textReads
        fieldBefore = "private"
        fieldAfter = ""
        CloudConsent(ime).permit(false)
        old.performClick()
        for (type in listOf(0x81, 0xe1, 2)) {
            CloudConsent(ime).permit(true)
            bind(type = type)
            old.performClick()
            assertTrue(has("Suggestions unavailable for this editor"))
            assertFalse(button(view, "Suggest").isEnabled)
        }
        bind(flags = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        old.performClick()
        assertEquals(allowedReads, textReads)
        assertTrue(textRequests.isEmpty())
        assertTrue(reads.isEmpty())
    }

    @Test fun fieldChangeBetweenTextTapAndDispatchDropsTheRequest() {
        driver.stopSharing()
        fieldBefore = "a".repeat(700)
        fieldAfter = "b".repeat(700)
        click(view, "Suggest")
        bind("com.google.android.youtube")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textRequests.isEmpty())
        click(view, "Suggest")
        shadowOf(Looper.getMainLooper()).idle()
        val bounded = (textRequests.single() as SuggestionInput.FieldText).text
        assertEquals("a".repeat(512) + "b".repeat(512), bounded)
        assertTrue(reads.isEmpty())
    }

    @Test fun directDictationIsOptionalAndItsButtonIsSeparateFromEditPrompt() {
        fun toggle() = Robolectric.buildActivity(TestSetupActivity::class.java).setup().let { setup ->
            val box=descendants(setup.get().window.decorView).filterIsInstance<android.widget.CheckBox>().single { it.text=="Show dictation button" }
            val before=box.isChecked
            box.performClick()
            setup.pause().stop().destroy()
            before
        }
        assertFalse(descendants(view).any { it.contentDescription=="Dictate into field" })
        assertFalse(toggle())
        bind()
        assertTrue(button(view,"Dictate into field").isEnabled)
        assertTrue(button(view,"Settings").isEnabled)
        assertTrue(toggle())
        bind()
        assertFalse(descendants(view).any { it.contentDescription=="Dictate into field" })
    }

    private fun directForm(): org.robolectric.android.controller.ActivityController<FieldDictationActivity> {
        click(view,"Dictate into field")
        val intent=shadowOf(ime).nextStartedActivity
        assertEquals(FieldDictationActivity::class.java.name,intent.component!!.className)
        return Robolectric.buildActivity(FieldDictationActivity::class.java,intent).setup()
    }

    private fun approveSpeech() {
        val dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(descendants(dialog.window!!.decorView).filterIsInstance<TextView>().any { it.text.contains("process audio online") })
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dictationResult(a:FieldDictationActivity,text:String?,result:Int=android.app.Activity.RESULT_OK) {
        val intent=shadowOf(a).nextStartedActivityForResult.intent
        assertEquals(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH,intent.action)
        assertTrue(intent.getBooleanExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE,false))
        val extras=android.content.Intent()
        if (text!=null) extras.putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS,arrayListOf(text))
        shadowOf(a).receiveResult(intent,result,extras)
    }

    @Test fun directSpeechVerbatimExactlyOnceAtTheSameEditorWithoutReadsOrFirebase() {
        FieldDictation.setEnabled(ime,true)
        CloudConsent(ime).permit(false)
        GlobalPrompt(ime).save("Keep the original prompt")
        bind();fieldBefore="Previous sentence"
        info.initialSelStart=17;info.initialSelEnd=17
        val form=directForm();val a=form.get()
        approveSpeech()
        val request=a.intent.getLongExtra(VoiceRecognition.EXTRA_REQUEST,-1)
        ime.onFinishInputView(false)
        val raw="  Verbatim,  with spaces!\nNext paragraph.  "
        dictationResult(a,raw)
        assertTrue(a.isFinishing)
        VoiceRecognition.deliver(request,VoiceResult.Transcript("duplicate ignored"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(commits.isEmpty())
        form.pause().stop().destroy()
        ime.onStartInputView(info,true);ime.onStartInputView(info,false);ime.onWindowShown()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(raw),commits)
        assertTrue(editorActions.isEmpty() && textRequests.isEmpty() && sent.isEmpty() && reads.isEmpty())
        assertEquals(0,textReads)
        assertEquals("Keep the original prompt",GlobalPrompt(ime).customInstruction())
        assertEquals(listOf("Keep the original prompt"),GlobalPrompt(ime).recents())
        assertFalse(CloudConsent(ime).enabled())
    }

    @Test fun dictationCancellationProviderErrorsAndStaleResultsNeverWrite() {
        FieldDictation.setEnabled(ime,true)
        for (case in listOf("decline","missing","cancel","audio","no-match","other","empty","null","wrong-field","wrong-app",
            "password","no-learning","policy","disabled","new-session","locked","expired","cancel-toolbar","late")) {
            shadowOf(ime.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
            SuggestionApps(ime).save(AppMode.ALL,emptySet())
            FieldDictation.setEnabled(ime,true); bind()
            val form=directForm();val a=form.get()
            when(case) {
                "decline" -> {
                    org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
                    shadowOf(Looper.getMainLooper()).idle()
                    assertTrue(shadowOf(a).peekNextStartedActivityForResult()?.intent?.action != android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                }
                "missing" -> {
                    val app=shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                    app.checkActivities(true)
                    try { approveSpeech() } finally { app.checkActivities(false) }
                    assertTrue(a.isFinishing)
                    assertTrue(has("Speech recognition unavailable"))
                }
                else -> {
                    when(case) {
                        "wrong-field" -> bind()
                        "wrong-app" -> bind("com.google.android.youtube")
                        "password" -> bind(type=0x81)
                        "no-learning" -> bind(flags=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
                        "disabled" -> FieldDictation.setEnabled(ime,false)
                        "policy" -> SuggestionApps(ime).save(AppMode.BLOCK,setOf(info.packageName))
                        "expired" -> shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(91))
                        "new-session" -> ime.onStartInput(info,true)
                        "locked" -> shadowOf(ime.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
                        "cancel-toolbar" -> click(view,"Cancel")
                    }
                    val code=when(case) {
                        "cancel" -> android.app.Activity.RESULT_CANCELED
                        "audio" -> android.speech.RecognizerIntent.RESULT_AUDIO_ERROR
                        "no-match" -> android.speech.RecognizerIntent.RESULT_NO_MATCH
                        "other" -> android.app.Activity.RESULT_FIRST_USER+50
                        else -> android.app.Activity.RESULT_OK
                    }
                    dictationResult(a,when(case) { "empty" -> "  "; "null" -> null; else -> "Discard me" },code)
                    if (case=="late") bind("com.google.android.youtube")
                }
            }
            form.pause().stop().destroy();shadowOf(Looper.getMainLooper()).idle()
            assertTrue(case,commits.isEmpty() && editorActions.isEmpty() && textRequests.isEmpty() && sent.isEmpty() && reads.isEmpty())
            assertTrue(GlobalPrompt(ime).recents().isEmpty()); assertEquals(0,textReads)
        }
    }

    @Test fun dictationDoesNotTrustARecycledFieldIdAfterLeavingTheEditor() {
        FieldDictation.setEnabled(ime,true)
        info.fieldId=48
        ime.onStartInput(info,false)
        val form=directForm()
        approveSpeech()
        ime.onFinishInputView(false)
        dictationResult(form.get(),"Only the original field may receive this.")
        val different=EditorInfo().also {
            it.packageName=info.packageName;it.inputType=info.inputType;it.imeOptions=info.imeOptions;it.fieldId=48
        }
        ReflectionHelpers.setField(ime,"mInputEditorInfo",different)
        ime.onStartInputView(different,false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(commits.isEmpty() && textRequests.isEmpty() && reads.isEmpty())
        form.pause().stop().destroy()
    }

    @Test fun optionalDictationRespectsProtectedFieldsAndRemainsReachableOnNarrowToolbar() {
        FieldDictation.setEnabled(ime,true)
        for (field in listOf(0x81,0xe1,0x12)) {
            bind(type=field);assertFalse(button(view,"Dictate into field").isEnabled)
            button(view,"Dictate into field").performClick(); assertNull(shadowOf(ime).nextStartedActivity)
        }
        bind(flags=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);assertFalse(button(view,"Dictate into field").isEnabled)
        bind(privateFlag="incognito");assertFalse(button(view,"Dictate into field").isEnabled)
        SuggestionApps(ime).save(AppMode.BLOCK,setOf(info.packageName));bind();assertFalse(button(view,"Dictate into field").isEnabled)
        SuggestionApps(ime).save(AppMode.ALL,emptySet());bind()
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        val d=ime.resources.displayMetrics.density
        val width=(280*d).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),0)
        view.layout(0,0,width,view.measuredHeight)
        val b=button(view,"Dictate into field");val strip=b.parent.parent as android.widget.HorizontalScrollView
        strip.scrollTo(b.right,0)
        assertTrue(strip.scrollX>0 && b.right-strip.scrollX<=strip.width)
        assertTrue(b.width>=48*d && b.height>=48*d && b.isEnabled)
        assertEquals("Dictate into field",b.tooltipText)
        assertEquals(listOf("Return · Next","Stop screen sharing","Suggest"),descendants(view).filterIsInstance<Button>().takeLast(3).map {it.contentDescription})
    }

    private fun openPrompt() : org.robolectric.android.controller.ActivityController<PromptSettingsActivity> {
        button(view, "Settings").performLongClick()
        val launch = shadowOf(ime).nextStartedActivity
        assertEquals(PromptSettingsActivity::class.java.name, launch.component!!.className)
        return Robolectric.buildActivity(PromptSettingsActivity::class.java, launch).setup()
    }

    private fun startRecording(a: PromptSettingsActivity, disclose: Boolean = true) {
        click(a.window.decorView,"Speak a prompt")
        if (disclose) org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            .getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun speech(a: PromptSettingsActivity, text: String?, code: Int = android.app.Activity.RESULT_OK, idle: Boolean = true) {
        val intent = shadowOf(a).nextStartedActivityForResult.intent
        assertEquals(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH,intent.action)
        assertTrue(intent.getBooleanExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE,false))
        val result=android.content.Intent()
        if(text!=null) result.putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS,arrayListOf(text))
        shadowOf(a).receiveResult(intent,code,result)
        if (idle) shadowOf(Looper.getMainLooper()).idle()
    }
    private fun draft(a: PromptSettingsActivity)=descendants(a.window.decorView).filterIsInstance<android.widget.EditText>().single()

    @Test fun recordedKeyboardPromptAutomaticallyRequestsOnceOnlyOnValidReturn() {
        GlobalPrompt(ime).save("Saved for later")
        fieldBefore="rail";fieldAfter=" pass"
        val form=openPrompt()
        val a=form.get()
        startRecording(a)
        ime.onFinishInputView(false)
        speech(a,"Spoken one-use instruction")
        assertTrue(a.isFinishing)
        assertTrue(textRequests.isEmpty() && reads.isEmpty())
        form.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(textRequests.isEmpty())
        ime.onStartInputView(info,true);ime.onStartInputView(info,false);ime.onWindowShown()
        shadowOf(Looper.getMainLooper()).idle()
        val input=textRequests.single() as SuggestionInput.FieldText
        assertEquals("Spoken one-use instruction",input.voiceInstruction);assertEquals("rail pass",input.text)
        assertEquals("Saved for later",GlobalPrompt(ime).customInstruction())
        assertEquals(listOf("Spoken one-use instruction","Saved for later"),GlobalPrompt(ime).recents())
        assertTrue(has("Choice 1"))
        val reopened=openPrompt()
        click(reopened.get().window.decorView,"Recent prompts")
        val picker=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().listView
        assertEquals("Spoken one-use instruction",picker.getItemAtPosition(0))
        assertEquals("Saved for later",GlobalPrompt(ime).customInstruction())
        picker.performItemClick(null,0,picker.getItemIdAtPosition(0))
        assertEquals("Spoken one-use instruction",draft(reopened.get()).text.toString())
        assertEquals("Spoken one-use instruction",GlobalPrompt(ime).customInstruction())
        reopened.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1,textRequests.size)
        assertTrue(sent.isEmpty() && reads.isEmpty() && commits.isEmpty() && editorActions.isEmpty())
    }

    @Test fun settingsOnlySpeechCancelDenialUnavailableAndRerecordNeverGenerateOrPersist() {
        val form=Robolectric.buildActivity(PromptSettingsActivity::class.java).setup()
        val a=form.get();val root=a.window.decorView
        draft(a).setText("Keep my unsaved words")
        click(root,"Speak a prompt")
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(a).peekNextStartedActivityForResult())
        startRecording(a)
        speech(a,null,android.app.Activity.RESULT_CANCELED)
        fun formHas(value:String)=descendants(root).filterIsInstance<TextView>().any {it.text==value}
        assertTrue(formHas("Voice prompt canceled"))
        assertEquals("Keep my unsaved words",draft(a).text.toString())
        startRecording(a,false);speech(a,null,android.speech.RecognizerIntent.RESULT_AUDIO_ERROR)
        assertTrue(formHas("Audio unavailable · check microphone access"))
        for (invalid in listOf(" ","x".repeat(501))) {
            startRecording(a,false);speech(a,invalid)
            assertEquals("Keep my unsaved words",draft(a).text.toString())
        }
        val system=shadowOf(org.robolectric.RuntimeEnvironment.getApplication());system.checkActivities(true)
        try { startRecording(a,false); assertTrue(formHas("Speech recognition unavailable")) }
        finally { system.checkActivities(false) }
        assertTrue(GlobalPrompt(ime).recents().isEmpty())
        startRecording(a,false);speech(a,"Only in the editor")
        assertEquals("Only in the editor",draft(a).text.toString())
        startRecording(a,false);speech(a,"Replacement transcript")
        assertEquals("Replacement transcript",draft(a).text.toString())
        draft(a).setText("Edited again")
        assertEquals(listOf("Replacement transcript","Only in the editor"),GlobalPrompt(ime).recents())
        assertNull(GlobalPrompt(ime).customInstruction())
        assertTrue(reads.isEmpty() && sent.isEmpty() && textRequests.isEmpty() && commits.isEmpty())
        form.pause().stop().destroy()
    }

    @Test fun promptRequestRejectsConsentLossExpiredTicketAndDifferentEditorBeforeOrAfterReturn() {
        for (case in listOf("revoke","expired","password","after","lock","new-session")) {
            CloudConsent(ime).permit(true)
            shadowOf(ime.getSystemService(PowerManager::class.java)).setIsInteractive(true)
            bind()
            val form=openPrompt();val a=form.get()
            startRecording(a,case=="revoke")
            when(case) {
                "revoke" -> CloudConsent(ime).permit(false)
                "expired" -> shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(91))
                "password" -> bind(type=0x81)
                "new-session" -> ime.onStartInput(info,true)
            }
            speech(a,"Do not send",idle=false)
            if(case=="after") bind("com.google.android.youtube")
            if(case=="lock") shadowOf(ime.getSystemService(PowerManager::class.java)).setIsInteractive(false)
            shadowOf(Looper.getMainLooper()).idle()
            form.pause().stop().destroy()
            assertTrue(case,textRequests.isEmpty() && reads.isEmpty() && commits.isEmpty())
            assertEquals(0,textReads)
        }
    }

    @Test fun systemKeyboardTapAndHoldAndTourUseActualToolbarWithoutDispatch() {
        var pickers=0;var previous=0;var floating=0;var success=true
        ime.toggleFloating={floating++}
        ime.showPicker={pickers++}
        ime.switchPrevious={previous++;success}
        click(view,"Floating keyboard switcher")
        assertEquals(1,floating); assertEquals(0,pickers); assertEquals(0,previous)
        button(view,"Floating keyboard switcher").performLongClick()
        assertEquals(1,previous);assertEquals(0,pickers)
        success=false; button(view,"Floating keyboard switcher").performLongClick()
        assertEquals(2,previous);assertEquals(1,pickers)
        KeyboardTour.replay(ime)
        ime.onStartInputView(info,false)
        val titles=listOf("Suggest","Screen capture","Return","Settings","Floating keyboard switcher")
        for ((n,title) in titles.withIndex()) {
            assertTrue(descendants(view).filterIsInstance<TextView>().any { it.text.startsWith("Keyboard tour") && it.text.contains(title) })
            button(view,"Suggest").performClick()
            button(view,"Stop screen sharing").performClick()
            returnKey().performClick()
            button(view,"Floating keyboard switcher").performLongClick()
            click(view, if(n==4) "Done" else "Next")
        }
        assertTrue(commits.isEmpty() && editorActions.isEmpty() && sent.isEmpty() && reads.isEmpty())
        assertEquals(1,floating);assertEquals(1,pickers);assertEquals(2,previous)
        assertNull(shadowOf(ime).nextStartedActivity)
        ime.onStartInputView(info,false)
        assertFalse(has("Skip tour"))
        KeyboardTour.replay(ime);ime.onStartInputView(info,false);click(view,"Skip tour")
        assertFalse(has("Next"))
        assertSame(driver,ActiveProjection.driver)
    }

    @Test fun quotaDebouncesTapsAndRequiresAManualRetryAfterExpiry() {
        var now=100L
        val clock=CloudQuota { now }
        ime.quota=clock
        var calls=0
        ime.requestSuggestions={ _,_ -> calls++; if(calls==1) SearchOutcome.Quota(5_000) else SearchOutcome.Ready(Origin.CLOUD,cards) }
        click(view,"Suggest");shadowOf(Looper.getMainLooper()).idle()
        assertEquals(5_000L,clock.remaining())
        assertFalse(button(view,"Suggest").isEnabled)
        assertTrue(has("Firebase cloud quota reached · retry after the cooldown"))
        repeat(3) { button(view,"Suggest").performClick() }
        val grabs=reads.size
        assertEquals(1,calls)
        now+=5_000;shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertTrue(button(view,"Suggest").isEnabled)
        assertEquals(grabs,reads.size);assertEquals(1,calls)
        click(view,"Suggest");shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2,calls);assertTrue(has("Choice 1"))
    }

    @Test fun quotaUsesSdkClassificationAndBoundedDefaultWithoutReadingErrorMessages() {
        val k=com.google.firebase.ai.type.QuotaExceededException::class.java
            .getConstructor(String::class.java,Throwable::class.java).newInstance("synthetic",null)
        assertEquals(30_000L,(classifyGenerationFailure(Exception(k)) as SearchOutcome.Quota).retryAfterMs)
        val generic=classifyGenerationFailure(Exception("429 RESOURCE_EXHAUSTED")) as SearchOutcome.Unavailable
        assertFalse(generic.appCheckHelp)
        assertTrue((classifyGenerationFailure(java.net.UnknownHostException()) as SearchOutcome.Unavailable).reason.contains("reached"))
        assertTrue((classifyGenerationFailure(java.net.SocketTimeoutException()) as SearchOutcome.Unavailable).reason.contains("timed out"))
        val limit = checkNotNull(httpRateLimit(429,"12",0))
        assertFalse(limit.confirmed)
        assertEquals(12_000L,limit.retryAfterMs)
        assertNull(httpRateLimit(403,"12",0)); assertNull(httpRateLimit(503,null,0))
        assertEquals(12_000L,retryDelay("12",0))
        assertEquals(10_000L,retryDelay("Thu, 1 Jan 1970 00:00:10 GMT",0))
        assertNull(retryDelay("-2",0));assertNull(retryDelay("invalid",0));assertNull(retryDelay(null,0))
    }

    @Test fun appCheckHelpOpensSetupOnlyForTheAttestationBlocker() {
        var failure=SearchOutcome.Unavailable("Firebase suggestions unavailable")
        ime.requestSuggestions={ _,_ -> failure }
        generate();assertFalse(has("App Check help"))
        failure=SearchOutcome.Unavailable(Attestation.UNKNOWN.message,true)
        generate();assertTrue(has("App Check help"));click(view,"App Check help")
        val help=shadowOf(ime).nextStartedActivity
        assertEquals(TestSetupActivity::class.java.name,help.component!!.className)
        assertTrue(help.getBooleanExtra(TestSetupActivity.SHOW_HELP,false))
        assertEquals(Attestation.UNKNOWN,Attestation.failure(IllegalStateException("unclassified")))
        assertEquals(Attestation.OFFLINE,Attestation.failure(IllegalStateException(java.net.UnknownHostException())))
        assertEquals(Attestation.TIMED_OUT,Attestation.failure(java.net.SocketTimeoutException()))
        val form=Robolectric.buildActivity(TestSetupActivity::class.java,help).setup()
        assertTrue(button(form.get().window.decorView,"Google’s App Check guide").isShown)
        click(form.get().window.decorView,"Google’s App Check guide")
        assertEquals("https://firebase.google.com/docs/app-check/android/debug-provider",shadowOf(form.get()).nextStartedActivity.dataString)
        form.pause().stop().destroy()
    }

    @Test fun changedFieldDeniesOldActionsAndExpiredCardsCannotInsert() {
        generate();val oldCard=button(view,"Choice 1");oldCard.performClick()
        val oldInsert=button(view,"Insert")
        bind("com.google.android.youtube")
        oldInsert.performClick();oldCard.performClick()
        assertTrue(commits.isEmpty());assertFalse(has("Choice 1"))
        generate();click(view,"Choice 2")
        val expired=button(view,"Insert")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(91))
        expired.performClick();assertTrue(commits.isEmpty())
        assertTrue(has("Screen or suggestions expired"))
    }
    @Test fun cursorMoveRejectedCommitAndExplicitCancelAreIndependent() {
        generate();click(view,"Choice 1");val insert=button(view,"Insert")
        ime.onUpdateSelection(0,0,0,1,-1,-1);insert.performClick()
        assertTrue(commits.isEmpty());assertTrue(has("Field changed"))
        ime.onUpdateSelection(0,1,0,0,-1,-1)
        generate();click(view,"Choice 1");permitCommit=false
        val failed=button(view,"Insert");failed.performClick();failed.performClick()
        assertEquals(1,commits.size);assertTrue(has("Insertion unavailable"))
        automatic=false;primeCapture();click(view,"Cancel")
        assertFalse(ScreenCaptureResult.pending(lastGrab))
    }
    @Test fun revocationCancelsPendingRequestAndLateSuccessCannotReachNewField() {
        val pending=CompletableDeferred<SearchOutcome>()
        lateinit var allowed:()->Boolean
        ime.requestSuggestions={ _, current -> allowed=current;pending.await() }
        primeCapture();click(view,"Suggest")
        assertTrue(has("Requesting suggestions"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(allowed())
        click(view,"Stop screen sharing");assertFalse(allowed())
        pending.complete(SearchOutcome.Ready(Origin.CLOUD,cards));shadowOf(Looper.getMainLooper()).idle()
        assertFalse(has("Choice 1"))
        bind("com.openai.chatgpt")
        assertFalse(has("Choice 1"))
        click(view,"Use screen")
        val intent=shadowOf(ime).nextStartedActivity
        assertEquals(ScreenConsentActivity::class.java.name,intent.component!!.className)
        val id=intent.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST,0)
        ime.onWindowHidden()
        bind(type=0);assertFalse(ScreenCaptureResult.maySample(id))
        bind("com.openai.chatgpt");ime.onStartInputView(info,true)
        assertTrue(ScreenCaptureResult.maySample(id))
        ScreenCaptureResult.deliver(id,null)
        assertTrue(has("Screen unavailable or sharing canceled"))
    }
    @Test fun savedTapCannotStartARequestAfterConsentOrEditorChanges() {
        primeCapture()
        val saved=button(view,"Suggest")
        CloudConsent(ime).permit(false)
        saved.performClick()
        assertEquals(1,reads.size)
        CloudConsent(ime).permit(true)
        saved.performClick()
        // The frame arrived. The preflight is still on the main queue.
        CloudConsent(ime).permit(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isEmpty())
        assertTrue(has("Field or permission changed"))
        assertTrue(reads.all { it.single()==0.toByte() })

        CloudConsent(ime).permit(true)
        primeCapture()
        val oldAction=button(view,"Suggest")
        bind("com.openai.chatgpt")
        oldAction.performClick()
        assertTrue(sent.isEmpty())
        assertEquals(3,reads.size)
    }

    @Test fun editorDisconnectAndConsentLossDuringAnOutstandingGrabDiscardPixels() {
        primeCapture()
        automatic=false
        click(view,"Suggest")
        CloudConsent(ime).permit(false)
        deliver(lastGrab)
        assertTrue(has("Field or permission changed"))
        assertEquals(0,reads.last().single().toInt())
        CloudConsent(ime).permit(true)
        primeCapture()
        val stale=lastGrab
        ime.onFinishInputView(false)
        val late=byteArrayOf(8)
        ScreenCaptureResult.deliver(stale,late)
        assertEquals(0,late.single().toInt())
        bind()
        ReflectionHelpers.setField(ime,"mStartedInputConnection",null)
        ReflectionHelpers.setField(ime,"mInputBinding",null)
        ime.onStartInput(null,false)
        assertTrue(has("Suggestions unavailable for this editor"))
        assertTrue(sent.isEmpty())
    }

    @Test fun operatorCloudConsentOriginAndFocusGuardTheRealControls() {
        CloudConsent(ime).permit(false);bind()
        click(view,"Cloud settings")
        assertEquals(TestSetupActivity::class.java.name,shadowOf(ime).nextStartedActivity.component!!.className)
        primeCapture();click(view,"Cloud settings")
        assertEquals(TestSetupActivity::class.java.name,shadowOf(ime).nextStartedActivity.component!!.className)
        CloudConsent(ime).permit(true);bind();button(view,"Settings").performLongClick()
        val formIntent = shadowOf(ime).nextStartedActivity
        assertEquals(PromptSettingsActivity::class.java.name,formIntent.component!!.className)
        val form=Robolectric.buildActivity(PromptSettingsActivity::class.java,formIntent).setup()
        click(form.get().window.decorView,"Cancel"); form.pause().stop().destroy()
        ime.requestSuggestions={ _,_ -> SearchOutcome.Unavailable("Offline test failure") }
        generate();assertTrue(has("Offline test failure"))
        ime.requestSuggestions={ _,_ -> SearchOutcome.Ready(Origin.ON_DEVICE,cards) }
        generate();assertTrue(has("Unusable response"))
        listOf(0,2,0x81,0xe1).forEach { bind(type=it);assertTrue(has("Suggestions unavailable for this editor")) }
        for(flag in listOf("incognito","Sensitive","noPersonalizedLearning")) {
            bind(privateFlag=flag);assertTrue(has("Suggestions unavailable for this editor"))
        }
        for(pkg in listOf("",ime.packageName)) { bind(pkg);assertTrue(has("Suggestions unavailable for this editor")) }
        bind(flags=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);assertTrue(has("Suggestions unavailable for this editor"))
        shadowOf(ime.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        bind();assertTrue(has("Suggestions unavailable for this editor"))
        shadowOf(ime.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        shadowOf(ime.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        bind();assertTrue(has("Suggestions unavailable for this editor"))
        ime.onFinishInputView(false);ime.onFinishInput()
        assertTrue(sent.isEmpty());assertTrue(commits.isEmpty())
    }
}
