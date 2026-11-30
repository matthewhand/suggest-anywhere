package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.Service
import android.content.Intent
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import dev.suggestanywhere.competition.R
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.WindowInsets
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowResources
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class FloatingSwitchServiceTest {
    @After fun resetExplicitState() {
        FloatingSwitch.saveEnabled(false)
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test fun deniedPermissionOpensOnlySystemSettingsAndDoesNotStartOverlay() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val actions = shadowOf(activity)
        ShadowSettings.setCanDrawOverlays(false)
        assertFalse(FloatingSwitch.isEnabled(activity))
        assertTrue(FloatingSwitch.select(activity, true))
        val permission = actions.nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, permission.action)
        assertEquals("package", permission.data?.scheme)
        assertEquals(activity.packageName, permission.data?.schemeSpecificPart)
        assertNull(actions.nextStartedService)
        FloatingSwitch.resume(activity)
        assertFalse(FloatingSwitch.isEnabled(activity))
        assertNull(actions.nextStartedService)

        // Granting permission later does not start the old denied request.
        ShadowSettings.setCanDrawOverlays(true)
        FloatingSwitch.resume(activity)
        assertFalse(FloatingSwitch.isEnabled(activity))
        assertNull(actions.nextStartedService)
    }

    @Test fun grantingPermissionFromAnExplicitRequestStartsServiceAndOffStopsIt() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val actions = shadowOf(activity)
        ShadowSettings.setCanDrawOverlays(false)
        assertTrue(FloatingSwitch.select(activity, true))
        ShadowSettings.setCanDrawOverlays(true)
        FloatingSwitch.resume(activity)
        assertTrue(FloatingSwitch.isEnabled(activity))
        assertEquals(FloatingSwitchService::class.java.name, actions.nextStartedService?.component?.className)
        FloatingSwitch.resume(activity)
        assertNull(actions.nextStartedService)
        assertFalse(FloatingSwitch.select(activity, false))
        assertEquals(FloatingSwitchService::class.java.name, actions.nextStoppedService?.component?.className)
        assertFalse(FloatingSwitch.isEnabled(activity))
    }

    @Test fun serviceRejectsDirectStartWithoutPermissionOrOptIn() {
        val controller = Robolectric.buildService(FloatingSwitchService::class.java).create()
        val service = controller.get()
        ShadowSettings.setCanDrawOverlays(true)
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 1))
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertNull(shadowOf(service).lastForegroundNotification)
        } finally {
            controller.destroy()
        }
    }

    @Test fun tuckedOverlayHasAccessibleLabelAndNotificationStopRemovesTheWindow() {
        val controller = Robolectric.buildService(FloatingSwitchService::class.java).create()
        val service = controller.get()
        val lifecycle = shadowOf(service)
        val window = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java))
        val settings = FloatingSwitch.prefs(service)
        settings.edit().putBoolean("concealed", true).commit()
        ShadowSettings.setCanDrawOverlays(true)
        FloatingSwitch.saveEnabled(true)
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent(), 0, 1))
            val control = window.views.single() as TextView
            assertTrue(control.isClickable)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, control.importantForAccessibility)
            assertEquals("Show floating keyboard switcher. Swipe inward or tap.", control.contentDescription.toString())
            val params = control.layoutParams as WindowManager.LayoutParams
            assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)

            val action = lifecycle.lastForegroundNotification.actions.single()
            assertEquals("Turn off", action.title.toString())
            val stop = shadowOf(action.actionIntent).savedIntent
            assertEquals(FloatingSwitchService::class.java.name, stop.component?.className)
            service.onStartCommand(stop, 0, 2)
            assertTrue(lifecycle.isStoppedBySelf)
            assertFalse(FloatingSwitch.isEnabled(service))
        } finally {
            controller.destroy()
        }
        assertTrue(window.views.isEmpty())
    }

    @Test
    @Config(shadows = [OverlayResourceShadow::class])
    fun tappingTuckedTabExpandsAndDraggingDocksWithoutOpeningKeyboardPicker() {
        val controller = Robolectric.buildService(FloatingSwitchService::class.java).create()
        val service = controller.get()
        val window = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java))
        val prefs = FloatingSwitch.prefs(service)
        prefs.edit().putBoolean("concealed", true).putBoolean("right", true).commit()
        ShadowSettings.setCanDrawOverlays(true)
        FloatingSwitch.saveEnabled(true)
        try {
            service.onStartCommand(Intent(), 0, 1)
            val control = window.views.single() as TextView
            val tuckedWidth = control.layoutParams.width
            val startedAt = SystemClock.uptimeMillis()
            fun touch(action: Int, x: Float, y: Float) {
                val event = MotionEvent.obtain(startedAt, SystemClock.uptimeMillis(), action, x, y, 0)
                try { assertTrue(control.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 250f, 155f)
            touch(MotionEvent.ACTION_UP, 250f, 155f)
            assertFalse(prefs.getBoolean("concealed", true))
            assertTrue(control.layoutParams.width > tuckedWidth)
            assertTrue(control.contentDescription.startsWith("Choose keyboard"))
            touch(MotionEvent.ACTION_DOWN, 250f, 155f)
            touch(MotionEvent.ACTION_MOVE, 0f, 111f)
            touch(MotionEvent.ACTION_UP, 0f, 111f)
            assertFalse(prefs.getBoolean("right", true))
            assertNull(shadowOf(service).nextStartedActivity)
            if (prefs.getBoolean("concealed", false)) assertTrue(control.performClick())
            assertTrue(control.performLongClick())
            assertTrue(prefs.getBoolean("concealed", false))
            assertEquals(tuckedWidth, control.layoutParams.width)
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(shadows = [OverlayResourceShadow::class])
    fun edgeDragConcealsAndInwardSwipeRevealsEitherEdgeWithoutPicker() {
        val controller = Robolectric.buildService(FloatingSwitchService::class.java).create()
        val service = controller.get()
        val manager = service.getSystemService(WindowManager::class.java)
        val window = Shadow.extract<ShadowWindowManagerImpl>(manager)
        val prefs = FloatingSwitch.prefs(service)
        prefs.edit().putBoolean("concealed", false).putBoolean("right", true).putFloat("vertical", .5f).commit()
        ShadowSettings.setCanDrawOverlays(true)
        FloatingSwitch.saveEnabled(true)
        try {
            service.onStartCommand(Intent(), 0, 1)
            val control = window.views.single() as TextView
            val metrics = manager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val left = metrics.bounds.left + insets.left
            val right = metrics.bounds.right - insets.right
            val p = control.layoutParams as WindowManager.LayoutParams
            val fullWidth = p.width
            val fullHeight = p.height

            fun drag(toX: Float, toY: Float, cancel: Boolean = false) {
                val x = p.x + p.width / 2f
                val y = p.y + p.height / 2f
                val downTime = SystemClock.uptimeMillis()
                for ((action, atX, atY) in listOf(
                    Triple(MotionEvent.ACTION_DOWN, x, y),
                    Triple(MotionEvent.ACTION_MOVE, toX, toY),
                    Triple(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, toX, toY),
                )) {
                    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, atX, atY, 0)
                    try { assertTrue(control.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                assertNull("Gesture opened keyboard picker", shadowOf(service).nextStartedActivity)
            }

            val initialY = p.y
            drag(p.x + p.width / 2f, p.y + p.height / 2f + fullHeight)
            assertTrue("vertical drag must move the bubble", p.y > initialY)
            assertFalse("vertical drag must not conceal", prefs.getBoolean("concealed", false))
            assertTrue(prefs.getBoolean("right", false))
            var centerY = p.y + p.height / 2f
            drag(left.toFloat(), centerY)
            assertFalse(prefs.getBoolean("right", true))
            assertTrue("dropping at left edge must conceal", prefs.getBoolean("concealed", false))
            val tabWidth = p.width
            assertTrue(tabWidth in 1 until fullWidth)
            assertEquals(left, p.x)
            assertEquals(fullHeight, p.height)

            centerY = p.y + p.height / 2f
            drag(left.toFloat(), centerY + fullHeight)
            assertTrue(prefs.getBoolean("concealed", false))
            assertEquals(tabWidth, p.width)
            drag(left + fullWidth * 2f, centerY, cancel = true)
            assertTrue("cancelled reveal must stay tucked", prefs.getBoolean("concealed", false))
            drag(left + fullWidth * 2f, centerY)
            assertFalse(prefs.getBoolean("concealed", true))
            assertEquals(fullWidth, p.width)
            assertEquals(left, p.x)

            centerY = p.y + p.height / 2f
            drag(right - 1f, centerY)
            assertTrue(prefs.getBoolean("right", false))
            assertTrue("dropping at right edge must conceal", prefs.getBoolean("concealed", false))
            assertEquals(right - tabWidth, p.x)
            drag(right - fullWidth * 2f, p.y + p.height / 2f)
            assertFalse(prefs.getBoolean("concealed", true))
            assertEquals(fullWidth, p.width)
            assertEquals(right - fullWidth, p.x)
        } finally {
            controller.destroy()
        }
    }

    /** Host tests use Config.NONE, which cannot inflate this drawable from the linked APK. */
    @Implements(Resources::class)
    class OverlayResourceShadow : ShadowResources() {
        @RealObject private lateinit var resources: Resources

        @Implementation
        fun getDrawable(id: Int, theme: Resources.Theme?): Drawable =
            if (id == R.drawable.suggest_anywhere_mark) ColorDrawable(Color.CYAN)
            else Shadow.directlyOn(resources, Resources::class.java, "getDrawable",
                ClassParameter.from(Int::class.javaPrimitiveType, id),
                ClassParameter.from(Resources.Theme::class.java, theme))
    }
}