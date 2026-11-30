package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import dev.suggestanywhere.firebase.Instruction
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

internal fun descendants(view: View): List<View> = listOf(view) +
    if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
internal fun button(view: View, title: String) = descendants(view).filterIsInstance<Button>()
    .single { it.contentDescription == title || it.text == title }
internal fun click(view: View, title: String) { assertTrue(button(view,title).performClick()) }

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31], manifest=Config.NONE)
class SetupTest {
    @Test fun permissionRequiresAnExplicitChoiceAndCanBeRevoked() {
        val controller=Robolectric.buildActivity(TestSetupActivity::class.java).setup()
        val a=controller.get()
        val view=a.window.decorView
        val consent=CloudConsent(a)
        val toggle=descendants(view).filterIsInstance<CheckBox>().single { it.text == "Allow Firebase cloud suggestions" }
        assertFalse(toggle.isChecked)
        toggle.performClick()
        val dialog=ShadowAlertDialog.getLatestAlertDialog()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(consent.enabled())
        toggle.performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(consent.enabled())
        click(view,"Check local config")
        click(view,"Check App Check")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(descendants(view).filterIsInstance<TextView>().any { it.text == "Private project setup required" })
        toggle.performClick()
        assertFalse(consent.enabled())
        click(view,"Check App Check")
        assertTrue(descendants(view).filterIsInstance<TextView>().any { it.text == "Cloud suggestions are off" })
        click(view,"Suggestion prompts")
        assertEquals(PromptSettingsActivity::class.java.name,shadowOf(a).nextStartedActivity.component!!.className)
        click(view,"Keyboard settings")
        assertEquals(Settings.ACTION_INPUT_METHOD_SETTINGS,shadowOf(a).nextStartedActivity.action)
        click(view,"Switch keyboard")
        controller.pause().stop().destroy()
    }

    @Test fun promptSaveCancelResetAndRecreation() {
        fun open(state: Bundle? = null) = Robolectric.buildActivity(PromptSettingsActivity::class.java)
            .create(state).start().resume().visible()
        val first=open()
        val a=first.get()
        val storage=GlobalPrompt(a)
        val root=a.window.decorView
        val edit=descendants(root).filterIsInstance<EditText>().single()
        assertEquals(Instruction.Default.text,edit.text.toString())
        edit.setText(" ")
        click(root,"Save")
        assertNotNull(edit.error)
        assertFalse(a.isFinishing)
        edit.setText("Compare travel times.")
        click(root,"Save")
        assertEquals("Compare travel times.",storage.customInstruction())
        first.pause().stop().destroy()
        val second=open(Bundle())
        val root2=second.get().window.decorView
        click(root2,"Switch keyboard")
        click(root2,"Reset")
        assertEquals(Instruction.Default.text,descendants(root2).filterIsInstance<EditText>().single().text.toString())
        click(root2,"Cancel")
        assertEquals("Compare travel times.",storage.customInstruction())
        second.pause().stop().destroy()
        val third=open()
        click(third.get().window.decorView,"Reset")
        click(third.get().window.decorView,"Save")
        assertNull(storage.customInstruction())
        third.pause().stop().destroy()
    }

    @Test fun recentPromptsPersistSwitchWithoutGeneratingAndClearWithoutChangingTheActivePrompt() {
        fun open() = Robolectric.buildActivity(PromptSettingsActivity::class.java).setup()
        var activity = open()
        val store = GlobalPrompt(activity.get())
        val prefs = activity.get().getSharedPreferences("suggestion_prompt", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("instruction","Earlier saved prompt").apply()
        activity.pause().stop().destroy()
        for (i in 1..7) assertTrue(store.save("Draft style $i"))
        assertTrue(store.save("Draft style 4"))
        activity=open()
        val root=activity.get().window.decorView
        val draft=descendants(root).filterIsInstance<EditText>().single()
        fun picker(): AlertDialog {
            click(activity.get().window.decorView,"Recent prompts")
            return ShadowAlertDialog.getLatestAlertDialog()
        }
        val choices = picker()
        val list = choices.listView
        assertEquals(listOf(4,7,6,5,3,2).map { "Draft style $it" },(0 until list.count).map(list::getItemAtPosition))
        assertEquals(0,list.checkedItemPosition)
        draft.setText("unsaved text")
        list.performItemClick(null,2,list.getItemIdAtPosition(2))
        assertEquals("Draft style 6",store.customInstruction())
        assertEquals("Draft style 6",draft.text.toString())
        val again=picker()
        assertEquals(2,again.listView.checkedItemPosition)
        assertNull(shadowOf(activity.get()).nextStartedActivity)
        again.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(store.recents().isEmpty())
        assertEquals("Draft style 6",store.customInstruction())
        activity.pause().stop().destroy()
        activity = open()
        assertTrue(descendants(picker().window!!.decorView).filterIsInstance<TextView>().any { it.text.startsWith("No recent prompts yet") })
        assertEquals("Draft style 6",descendants(activity.get().window.decorView).filterIsInstance<EditText>().single().text.toString())
        activity.pause().stop().destroy()
    }

    @Test fun configureOneRewritePairThroughSettingsAndPersistBothDirections() {
        val settings=Robolectric.buildActivity(TestSetupActivity::class.java).setup()
        click(settings.get().window.decorView,"Rewrite buttons")
        val intent=shadowOf(settings.get()).nextStartedActivity
        var page=Robolectric.buildActivity(RewriteSettingsActivity::class.java,intent).setup()
        fun root()=page.get().window.decorView
        fun radio()=descendants(root()).filterIsInstance<android.widget.RadioButton>()
        val store=RewriteOptions(page.get())
        assertEquals(listOf("Shorter / Longer","Formal / Casual"),radio().map {it.text})
        assertEquals(listOf("Shorter / Longer"),radio().filter {it.isChecked}.map {it.text})
        click(root(),"Formal / Casual")
        assertEquals(listOf("Formal / Casual"),radio().filter {it.isChecked}.map {it.text})
        fun editor(label:String): Pair<AlertDialog,List<EditText>> {
            click(root(),label)
            val dialog=ShadowAlertDialog.getLatestAlertDialog()
            return dialog to descendants(dialog.window!!.decorView).filterIsInstance<EditText>()
        }

        val (add, fields)=editor("+ Add pair")
        add.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertNotNull(fields[1].error)
        fields[0].setText("Specific"); fields[1].setText("Emphasize concrete detail.")
        fields[2].setText("Brief"); fields[3].setText("Keep only the main point.")
        add.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        click(root(),"Specific / Brief")
        assertEquals("Emphasize concrete detail.",store.activePair().first.instruction)
        assertEquals("Keep only the main point.",store.activePair().second.instruction)
        page.pause().stop().destroy()
        page=Robolectric.buildActivity(RewriteSettingsActivity::class.java,intent).setup()
        assertEquals(listOf("Specific / Brief"),radio().filter {it.isChecked}.map {it.text})
        val (edit, directions)=editor("Edit Specific / Brief")
        directions[2].setText("specific")
        edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertNotNull(directions[2].error)
        directions[2].setText("Compact")
        edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertEquals("Compact",store.activePair().second.label)
        click(root(),"Remove Specific / Compact")
        val confirm = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(confirm.isShowing)
        assertEquals("Remove",confirm.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertTrue(confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
        // AlertDialog dispatches the positive callback through the UI looper.
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf("Shorter / Longer"),radio().filter {it.isChecked}.map {it.text})
        assertEquals(RewritePair.LENGTH,store.activePair())
        assertEquals(2,store.pairs().size)
        val prefs=page.get().getSharedPreferences("preview_rewrite_options",0)
        prefs.edit().putString("pairs","this is malformed").commit()
        assertEquals(listOf(RewritePair.LENGTH, RewritePair.TONE),store.pairs())
        page.pause().stop().destroy();settings.pause().stop().destroy()
    }

    @Test fun chooseOneOrFiveSuggestionsInSettingsAndRestoreAcrossRecreation() {
        val settings=Robolectric.buildActivity(TestSetupActivity::class.java).setup()
        val store=SuggestionCount(settings.get())
        assertEquals(3,store.read())
        for (n in listOf(1,5)) {
            click(settings.get().window.decorView,"Suggestion count · "+store.read())
            val dialog=ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(listOf("1","2","3","4","5"),(0 until dialog.listView.count).map(dialog.listView::getItemAtPosition))
            dialog.listView.performItemClick(null,n-1,dialog.listView.getItemIdAtPosition(n-1))
            assertEquals(n,SuggestionCount(settings.get()).read())
            settings.recreate()
            assertTrue(button(settings.get().window.decorView,"Suggestion count · $n").isEnabled)
        }
        settings.pause().stop().destroy()
    }

    @Test fun settingsInsetViewportRespectsBarsCutoutAndImeAtNarrowLargeType() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        val form = Robolectric.buildActivity(TestSetupActivity::class.java).setup()
        val root=descendants(form.get().window.decorView).filterIsInstance<android.widget.ScrollView>().single()
        val bars=androidx.core.view.WindowInsetsCompat.Type.systemBars()
        val cutout=androidx.core.view.WindowInsetsCompat.Type.displayCutout()
        val ime=androidx.core.view.WindowInsetsCompat.Type.ime()
        for (bottom in listOf(0,208,0)) {
            val insets=androidx.core.view.WindowInsetsCompat.Builder().setInsets(bars,androidx.core.graphics.Insets.of(0,32,0,24))
                .setInsets(cutout,androidx.core.graphics.Insets.of(10,52,6,0))
                .setInsets(ime,androidx.core.graphics.Insets.of(0,0,0,bottom)).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(root,insets)
            val w=(280*root.resources.displayMetrics.density).toInt()
            root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.EXACTLY))
            root.layout(0,0,w,600)
            assertEquals(listOf(10,52,6,maxOf(bottom,24)),listOf(root.paddingLeft,root.paddingTop,root.paddingRight,root.paddingBottom))
            val title=descendants(root).filterIsInstance<TextView>().single { it.text=="Suggest Anywhere settings" }
            val box=android.graphics.Rect(0,0,title.width,title.height)
            root.offsetDescendantRectToMyCoords(title,box)
            assertTrue(box.top>=52 && box.left>=10 && box.right<=w-6)
            for (name in listOf("Keyboard behavior","Cloud and privacy","App Check")) {
                assertTrue(descendants(root).filterIsInstance<TextView>().any {it.text==name && androidx.core.view.ViewCompat.isAccessibilityHeading(it)})
            }
        }
        form.pause().stop().destroy()
    }

    @Test fun privateConfigurationAndEarlyCloudGuardsAreOffline() = runBlocking {
        val a=Robolectric.buildActivity(Activity::class.java).setup().get()
        val pkg=a.packageName
        val key="AI"+"za"+"X".repeat(35)
        val fields=listOf("\"packageName\":\""+pkg+"\"","\"projectId\":\"synthetic-123\"",
            "\"appId\":\"1:123:android:abcd\"","\"androidApiKey\":\""+key+"\"","\"ownerConfirmedSpark\":false")
        val good="{"+fields.joinToString(",")+"}"
        fun parse(raw:String) = PrivateFirebaseOptions.parse(raw,pkg,false)
        val valid=checkNotNull(parse(good))
        assertEquals("synthetic-123",valid.projectId)
        assertEquals("1:123:android:abcd",valid.appId)
        assertEquals(key,valid.androidApiKey)
        assertFalse(valid.ownerConfirmedSpark)
        assertNull(PrivateFirebaseOptions.parse(good,pkg))
        assertTrue(checkNotNull(parse(good.replace("false","true"))).ownerConfirmedSpark)
        val invalid=listOf(" ".repeat(16385),"[1]",good+" null",good.replace(pkg,"bad.name"),
            good.replace("synthetic-123","bad"),good.replace("1:123:android:abcd","invalid"),good.replace(key,"wrong"),
            good.replace("false","1"),good.replace("\"synthetic-123\"","9"),good.replace("projectId","alien")) +
            fields.map { good.replace(it, it+","+it) } +
            fields.map { "{"+(fields-it).joinToString(",")+"}" }
        invalid.forEach { assertNull(parse(it)) }
        val firebase=FirebaseScreenSuggestions(a)
        val file=File(a.noBackupFilesDir,PrivateFirebaseOptions.FILE_NAME)
        assertFalse(file.exists())
        fun reason(o:SearchOutcome)=(o as SearchOutcome.Unavailable).reason
        assertEquals("Screen or permission expired",reason(firebase.request(SuggestionInput.Screen(byteArrayOf(1))){ true }))
        assertEquals("Cloud suggestions are off",firebase.prepareAppCheck())
        CloudConsent(a).permit(true)
        assertEquals("Screen or permission expired",reason(firebase.request(SuggestionInput.Screen(byteArrayOf())){ true }))
        assertEquals("Screen or permission expired",reason(firebase.request(SuggestionInput.Screen(byteArrayOf(2))){ false }))
        assertEquals("Private project setup required",reason(firebase.request(SuggestionInput.Screen(byteArrayOf(2))){ true }))
        file.writeText(" ".repeat(16385))
        assertEquals("Project config is invalid or belongs to a different app",firebase.localConfigStatus())
        file.writeText(good)
        assertEquals("Local config verified · Spark unconfirmed",firebase.localConfigStatus())
        assertEquals("Spark confirmation required",firebase.prepareAppCheck())
        assertEquals("Spark confirmation required",reason(firebase.request(SuggestionInput.Screen(byteArrayOf(1))){true}))
        file.writeText(good.replace("false","true"))
        assertEquals("Local config verified · owner confirmed Spark",firebase.localConfigStatus())
        assertTrue(file.delete())
    }
    @OptIn(com.google.firebase.ai.type.PublicPreviewAPI::class)
    @Test fun firebaseSchemaRequiresThreeCanonicalDraftsAndOnlyOffersVariants() {
        val schema = draftResponseSchema()
        assertEquals(setOf("version", "suggestions"), schema.required!!.toSet())
        val version = schema.properties!!.getValue("version")
        assertEquals(1.0, version.minimum!!, 0.0)
        assertEquals(1.0, version.maximum!!, 0.0)
        val suggestions = schema.properties!!.getValue("suggestions")
        assertEquals(3, suggestions.minItems)
        assertEquals(3, suggestions.maxItems)
        val item = suggestions.items!!
        assertEquals(listOf("query"), item.required)
        assertEquals(setOf("query","shortQuery","longerQueries"), item.properties!!.keys)
        assertEquals(5,item.properties!!.getValue("longerQueries").maxItems)
        assertEquals(2048,DRAFT_RESPONSE_TOKENS)
    }
}
