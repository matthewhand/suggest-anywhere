package dev.suggestanywhere.localtest

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.media.projection.MediaProjection
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputBinding
import android.widget.Button
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidRegressionTest {
    private fun buttons(root: View): List<Button> = when (root) {
        is Button -> listOf(root)
        is ViewGroup -> (0 until root.childCount).flatMap { buttons(root.getChildAt(it)) }
        else -> emptyList()
    }
    private fun click(view: View, label: String) {
        val actions=buttons(view)
        val button=actions.singleOrNull { it.contentDescription == label || it.text == label }
        assertNotNull("missing "+label+" in "+actions.map { it.text },button)
        button!!.performClick()
    }
    @Test fun queuedProjectionRevocationSurvivesReaderCleanup() {
        val service=Robolectric.buildService(ScreenSharingService::class.java).create().get()
        ActiveProjection.attach(service)
        try {
            val handler=ReflectionHelpers.getField<Handler>(service,"handler")
            val callback=ReflectionHelpers.getField<MediaProjection.Callback>(service,"callback")
            handler.post { callback.onStop() }
            ReflectionHelpers.callInstanceMethod<Unit>(service,"detachReader")
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("queued OS stop must clear the current projection",ActiveProjection.driver)
        } finally { service.stopSharing() }
    }
    @Test fun suggestReadsVisibleBAfterAPreviousGrabInTheSameEditor() {
        val service=Robolectric.buildService(LocalTestKeyboard::class.java).create().get()
        CloudConsent(service).permit(true)
        val info=EditorInfo().apply {
            packageName="com.android.chrome";inputType=0x8c0a1;imeOptions=0x12000005
            fieldId=-1;initialSelStart=0;initialSelEnd=0
        }
        val ic=BaseInputConnection(View(service),false)
        ReflectionHelpers.setField(service,"mInputBinding",InputBinding(ic,Binder(),11001,100))
        ReflectionHelpers.setField(service,"mStartedInputConnection",ic)
        ReflectionHelpers.setField(service,"mInputEditorInfo",info)
        ReflectionHelpers.setField(service,"mIsInputViewShown",true)
        ReflectionHelpers.setField(service,"mDecorViewVisible",true)
        var visible=1
        val reads=mutableListOf<Int>()
        val driver=object:ProjectionDriver {
            override fun grab(id:Long) {
                assertTrue("live eligible editor",ScreenCaptureResult.maySample(id))
                reads+=visible;ScreenCaptureResult.deliver(id,byteArrayOf(visible.toByte()))
            }
            override fun stopSharing() { ActiveProjection.detach(this) }
        }
        ActiveProjection.attach(driver)
        try {
            service.onStartInput(info,false)
            val view=service.onCreateInputView()
            driver.stopSharing()
            click(view,"Use screen")
            val ask=shadowOf(service).nextStartedActivity
            ActiveProjection.attach(driver)
            driver.grab(ask.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST,-1))
            assertEquals(listOf(1),reads)
            visible=2
            click(view,"Suggest")
            assertEquals("one new read of B per explicit Suggest tap",listOf(1,2),reads)
        } finally { driver.stopSharing();service.onDestroy() }
    }
}
