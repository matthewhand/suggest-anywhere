package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.Service
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.SyntheticImage
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Surface
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

/** Fakes the OS producer only. The real service must install/remove its reader and process each delivered plane. */
object ProjectedDisplay {
    var starts=0;var displays=0;var releases=0;var closed=0;var w=0;var h=0
    var reader:ImageReader?=null
    var listener:ImageReader.OnImageAvailableListener?=null
    var next:Image?=null
    var callback:MediaProjection.Callback?=null
    var deny=false
    fun reset(){starts=0;displays=0;releases=0;closed=0;reader=null;listener=null;next=null;callback=null;deny=false}
}
@Implements(MediaProjectionManager::class)
class ProjectionManagerForTest {
    @Implementation fun getMediaProjection(result:Int,intent:Intent):MediaProjection? {
        ProjectedDisplay.starts++
        return if (ProjectedDisplay.deny) null else Shadow.newInstanceOf(MediaProjection::class.java)
    }
    @Implementation fun createScreenCaptureIntent():Intent=Intent("synthetic.os.PICK")
}
@Implements(MediaProjection::class)
class ProjectionForTest {
    @Implementation fun registerCallback(callback:MediaProjection.Callback,handler:Handler){ProjectedDisplay.callback=callback}
    @Implementation fun unregisterCallback(callback:MediaProjection.Callback){assertSame(ProjectedDisplay.callback,callback);ProjectedDisplay.callback=null}
    @Implementation fun createVirtualDisplay(title:String,w:Int,h:Int,dpi:Int,flags:Int,surface:Surface?,callback:VirtualDisplay.Callback?,handler:Handler):VirtualDisplay {
        assertNull(surface);ProjectedDisplay.displays++
        return Shadow.newInstanceOf(VirtualDisplay::class.java)
    }
    @Implementation fun stop() {}
}
@Implements(VirtualDisplay::class)
class DisplayForTest{
    @Implementation fun resize(w:Int,h:Int,dpi:Int){assertTrue(w>0 && h>0 && dpi>0)}
    @Implementation fun setSurface(surface:Surface?) {}
    @Implementation fun release(){ProjectedDisplay.releases++}
}
@Implements(ImageReader::class)
class ReaderForTest{
    @org.robolectric.annotation.RealObject lateinit var real: ImageReader
    companion object {
        @JvmStatic @Implementation fun newInstance(w:Int,h:Int,format:Int,maxImages:Int):ImageReader {
            ProjectedDisplay.w=w;ProjectedDisplay.h=h
            return Shadow.newInstanceOf(ImageReader::class.java).also { ProjectedDisplay.reader=it }
        }
    }
    @Implementation fun setOnImageAvailableListener(listener:ImageReader.OnImageAvailableListener?,handler:Handler?){ProjectedDisplay.listener=listener}
    @Implementation fun getSurface():Surface=Shadow.newInstanceOf(Surface::class.java)
    @Implementation fun acquireLatestImage():Image?=ProjectedDisplay.next.also {ProjectedDisplay.next=null}
    @Implementation fun close(){if (ProjectedDisplay.reader === real) { ProjectedDisplay.closed++;ProjectedDisplay.reader=null }}
}
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31], manifest=Config.NONE, shadows=[ProjectionManagerForTest::class,ProjectionForTest::class,DisplayForTest::class,ReaderForTest::class])
class ProjectionTest{
    private val main get()=shadowOf(Looper.getMainLooper())
    private lateinit var service:ScreenSharingService
    private var eligible=true
    private val results=mutableListOf<ByteArray?>()
    private fun request()=ScreenCaptureResult.begin({eligible}){results.add(it)}
    private fun intent(id:Long)=Intent().putExtra(ScreenCaptureResult.EXTRA_REQUEST,id).putExtra(ScreenSharingService.EXTRA_GRANT,Intent("synthetic.grant"))
    private fun start():Long{
        val id=request()
        assertEquals(Service.START_NOT_STICKY,service.onStartCommand(intent(id),0,1))
        main.idle()
        return id
    }
    @Before fun setup(){
        ProjectedDisplay.reset()
        service=Robolectric.buildService(ScreenSharingService::class.java).create().get()
    }
    @After fun end(){service.onDestroy()}
    private fun poll(){ val reader=checkNotNull(ProjectedDisplay.reader) { "no active reader, closed="+ProjectedDisplay.closed+" results="+results.size }; val cb=checkNotNull(ProjectedDisplay.listener) { "no reader callback" }; cb.onImageAvailable(reader) }
    @Test fun tapCreatesOneReaderPaddedPlanesAreClosedAndStopReleasesSingleDisplay(){
        start()
        assertSame(service,ActiveProjection.driver)
        assertEquals(1,ProjectedDisplay.displays)
        poll();assertTrue(results.isEmpty())
        val picture=SyntheticImage(ProjectedDisplay.w,ProjectedDisplay.h,false)
        ProjectedDisplay.next=picture;poll()
        assertTrue(picture.released);assertEquals(1,ProjectedDisplay.closed)
        assertTrue(checkNotNull(results.single()).isNotEmpty())
        assertNull(ProjectedDisplay.listener)
        val next=request();service.grab(next);main.idle()
        ProjectedDisplay.next=SyntheticImage(ProjectedDisplay.w,ProjectedDisplay.h,true)
        poll();assertNull(results.last());assertEquals(2,ProjectedDisplay.closed)
        service.grab(request());main.idle()
        ProjectedDisplay.next=SyntheticImage(ProjectedDisplay.w,ProjectedDisplay.h,false,stride=2)
        poll();assertNull(results.last())
        assertEquals(1,ProjectedDisplay.starts);assertEquals(1,ProjectedDisplay.displays)
        ProjectedDisplay.callback!!.onStop()
        assertNull(ActiveProjection.driver);assertEquals(1,ProjectedDisplay.releases)
        service.stopSharing();assertEquals(1,ProjectedDisplay.releases)
    }
    @Test fun waitsForEditorTimesOutAndDetachedReaderCannotDeliverAfterStop(){
        eligible=false;val id=start()
        assertNull(ProjectedDisplay.reader)
        main.idleFor(Duration.ofSeconds(20))
        assertNull(results.single());assertFalse(ScreenCaptureResult.pending(id))
        assertSame(service,ActiveProjection.driver)
        eligible=true;service.grab(request());main.idle()
        val old=ProjectedDisplay.reader!!;val stale=ProjectedDisplay.listener!!
        eligible=false;poll();assertNull(results.last());assertNull(ProjectedDisplay.reader)
        eligible=true;service.grab(request());main.idle()
        val count=results.size
        stale.onImageAvailable(old);assertEquals(count,results.size)
        service.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF));main.idle()
        assertNull(ActiveProjection.driver);assertNull(results.last());assertEquals(1,ProjectedDisplay.releases)
    }
    @Test fun manualStopChecksGrantAndCanceledGrabLeavesNothingToRead(){
        val grant=start()
        val wrong=Intent("dev.suggestanywhere.competition.STOP_SCREEN_SHARING").putExtra(ScreenCaptureResult.EXTRA_REQUEST,grant+1)
        service.onStartCommand(wrong,0,2);assertSame(service,ActiveProjection.driver)
        ScreenCaptureResult.cancel(grant);assertNull(ProjectedDisplay.reader)
        val next=request()
        service.onStartCommand(intent(next),0,2);assertNull(results.last())
        val waiting=request();service.grab(waiting);main.idle()
        shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        poll();assertNull(ActiveProjection.driver);assertNull(results.last())
        service.onStartCommand(wrong.putExtra(ScreenCaptureResult.EXTRA_REQUEST,grant),0,3)
        assertNull(service.onBind(null))
    }
    @Test fun missingGrantAndDeniedProjectionLeaveNoDriver(){
        val first=request()
        service.onStartCommand(Intent().putExtra(ScreenCaptureResult.EXTRA_REQUEST,first),0,1)
        assertNull(results.single());assertNull(ActiveProjection.driver)
        service.onDestroy()
        service=Robolectric.buildService(ScreenSharingService::class.java).create().get()
        ProjectedDisplay.deny=true;start()
        assertNull(ActiveProjection.driver);assertNull(results.last())
    }
    @Test fun lockedBeforeSamplingStopsSessionAndCancelsImage(){
        eligible=false;start()
        shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        main.idleFor(Duration.ofMillis(101))
        assertNull(ActiveProjection.driver);assertNull(results.single())
    }
    @Test fun consentActivityReturnsDenialOrHandsAnExplicitGrantToForegroundService(){
        fun picker(id:Long,state:Bundle?=null)=Robolectric.buildActivity(ScreenConsentActivity::class.java,
            Intent().putExtra(ScreenCaptureResult.EXTRA_REQUEST,id)).create(state)
        val unknown=picker(-99);assertTrue(unknown.get().isFinishing);unknown.destroy()
        val canceled = picker(request())
        val intro = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertNull(shadowOf(canceled.get()).nextStartedActivityForResult)
        intro.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
        main.idle()
        assertTrue(canceled.get().isFinishing)
        canceled.destroy()
        assertNull(results.single())
        results.clear()
        val a=picker(request())
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            .getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        main.idle()
        assertEquals("synthetic.os.PICK",shadowOf(a.get()).nextStartedActivityForResult.intent.action)
        fun reply(activity:Activity,code:Int,result:Int,data:Intent?) {ReflectionHelpers.callInstanceMethod<Unit>(activity,"onActivityResult",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType,code),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType,result),
            ReflectionHelpers.ClassParameter.from(Intent::class.java,data))}
        reply(a.get(),45,Activity.RESULT_CANCELED,null);a.destroy();assertNull(results.single())
        val id=request();val grant=picker(id)
        assertEquals(45,shadowOf(grant.get()).nextStartedActivityForResult.requestCode)
        reply(grant.get(),45,Activity.RESULT_OK,Intent())
        val serviceIntent=shadowOf(grant.get()).nextStartedService
        assertEquals(ScreenSharingService::class.java.name,serviceIntent.component!!.className)
        assertEquals(id,serviceIntent.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST,-1))
        grant.destroy();assertTrue(ScreenCaptureResult.pending(id));ScreenCaptureResult.cancel(id)
        val stale=request();val recreated=picker(stale,Bundle().apply { putBoolean("picker_launched",true) })
        assertNull(shadowOf(recreated.get()).nextStartedActivityForResult)
        ScreenCaptureResult.cancel(stale);assertTrue(recreated.get().isFinishing);recreated.destroy()
    }
}
