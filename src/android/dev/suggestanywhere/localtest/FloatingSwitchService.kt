package dev.suggestanywhere.localtest

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import dev.suggestanywhere.competition.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** A window on the default display only. It is never focusable and never observes editors. */
class FloatingSwitchService : Service() {
    private val wm get() = getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var position = FloatingSwitchPosition()
    private var dragging = false
    private var gestureAborted = false
    private var longPressHandled = false
    private var startingX = 0f
    private var startingY = 0f
    private var originalX = 0
    private var originalY = 0
    private val appOpsListener = AppOpsManager.OnOpChangedListener { _, _ ->
        handler.post {
            if (!Settings.canDrawOverlays(this)) stopShortcut()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !FloatingSwitch.isEnabled(this)) {
            stopShortcut()
            return START_NOT_STICKY
        }
        if (view != null) return START_NOT_STICKY
        try {
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Floating keyboard shortcut", NotificationManager.IMPORTANCE_LOW))
            val notice = notification()
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION_ID, notice)
            val prefs = FloatingSwitch.prefs(this)
            position = FloatingSwitchPosition(prefs.getBoolean("right", true), prefs.getFloat("vertical", .5f), prefs.getBoolean("concealed", false))
            showShortcut()
            getSystemService(AppOpsManager::class.java).startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, appOpsListener)
        } catch (_: RuntimeException) {
            stopShortcut()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(this, 1, Intent(this, FloatingSwitchService::class.java).setAction(ACTION_STOP), pendingFlags)
        val open = PendingIntent.getActivity(this, 2, Intent(this, TestSetupActivity::class.java), pendingFlags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Floating keyboard shortcut is on")
            .setContentText("Tap to open settings or stop the shortcut.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Turn off", stop).build())
            .build()
    }

    private fun showShortcut() {
        val control = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener {
                if (!FloatingSwitch.isEnabled(this@FloatingSwitchService)) stopShortcut()
                else if (position.concealed) { position = position.copy(concealed = false); applyPlacement(true) }
                else openPicker()
            }
            setOnLongClickListener {
                position = position.copy(concealed = !position.concealed); applyPlacement(true); true
            }
            setAccessibilityDelegate(object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(MOVE_EDGE, if (position.right) "Dock left" else "Dock right"))
                }
                override fun performAccessibilityAction(host: View, action: Int, arguments: android.os.Bundle?): Boolean {
                    if (action != MOVE_EDGE) return super.performAccessibilityAction(host, action, arguments)
                    position = position.copy(right = !position.right)
                    applyPlacement(true)
                    return true
                }
            })
        }
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = true
            override fun onLongPress(event: MotionEvent) {
                if (!dragging && !gestureAborted) {
                    longPressHandled = control.performLongClick()
                }
            }
            override fun onSingleTapUp(event: MotionEvent): Boolean {
                if (!dragging && !gestureAborted && !longPressHandled) control.performClick()
                return true
            }
        })
        control.setOnTouchListener { _, event ->
            val p = params ?: return@setOnTouchListener false
            fun move(dx: Float, dy: Float) {
                if (!dragging && abs(dx) <= dp(8) && abs(dy) <= dp(8)) return
                dragging = true
                // Keep the concealed tab window exactly where and as small as it was on DOWN.
                if (position.concealed) return
                val area = displayArea()
                val x = (originalX + dx.roundToInt()).coerceIn(area.left, area.left + (area.width() - p.width).coerceAtLeast(0))
                val y = (originalY + dy.roundToInt()).coerceIn(area.top, area.top + (area.height() - p.height).coerceAtLeast(0))
                if (p.x != x || p.y != y) {
                    p.x = x
                    p.y = y
                    updateWindow(control, p)
                }
            }
            val dx = event.rawX - startingX
            val dy = event.rawY - startingY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    gestureAborted = false
                    longPressHandled = false
                    startingX = event.rawX
                    startingY = event.rawY
                    originalX = p.x
                    originalY = p.y
                }
                MotionEvent.ACTION_MOVE -> if (!gestureAborted && !longPressHandled) move(dx, dy)
                MotionEvent.ACTION_UP -> if (!gestureAborted && !longPressHandled) {
                    move(dx, dy)
                    if (dragging) {
                        val area = displayArea()
                        val next = position.afterDrag(dx, dy, p.x - area.left, p.y - area.top,
                            area.width(), area.height(), p.width, p.height, dp(8), dp(16))
                        if (next != position || !position.concealed) {
                            position = next
                            applyPlacement(true)
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (!gestureAborted && dragging && !position.concealed) applyPlacement(false)
                    gestureAborted = true
                }
            }
            gesture.onTouchEvent(event)
            true
        }
        val windowParams = WindowManager.LayoutParams(dp(52), dp(54), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT)
        windowParams.gravity = Gravity.TOP or Gravity.LEFT
        if (Build.VERSION.SDK_INT >= 30) windowParams.setFitInsetsTypes(0)
        view = control
        params = windowParams
        place(control, windowParams)
        wm.addView(control, windowParams)
    }

    private fun displayArea(): Rect {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return Rect(metrics.bounds).apply { left += insets.left; top += insets.top; right -= insets.right; bottom -= insets.bottom }
        }
        val size = android.graphics.Point()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getSize(size)
        val upperMargin = dp(26)
        val lowerMargin = (size.y - dp(26)).coerceAtLeast(upperMargin)
        return Rect(0, upperMargin, size.x, lowerMargin)
    }

    private fun place(control: TextView, p: WindowManager.LayoutParams) {
        val area = displayArea()
        val hidden = position.concealed
        p.width = dp(if (hidden) 26 else 52)
        p.height = dp(54)
        p.x = if (position.right) area.right - p.width else area.left
        p.y = area.top + position.verticalOffset(area.height(), p.height)
        control.text = if (!hidden) null else if (position.right) "‹" else "›"
        control.contentDescription = if (hidden) "Show floating keyboard switcher. Swipe inward or tap." else "Choose keyboard. Drag to an edge or touch and hold to tuck away."
        if (hidden) {
            val isNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            control.background = FloatingEdgeSliverDrawable(position.right, isNight)
            return
        }
        val surface = GradientDrawable().apply {
            setColor(Color.rgb(41, 59, 106))
            cornerRadius = dp(15).toFloat()
            setStroke(dp(1), Color.rgb(154, 178, 244))
        }
        control.background = LayerDrawable(
            arrayOf(surface, requireNotNull(getDrawable(R.drawable.suggest_anywhere_mark)).mutate()),
        ).apply {
            setLayerSize(1, dp(34), dp(34))
            setLayerGravity(1, Gravity.CENTER)
        }
    }

    private fun applyPlacement(save: Boolean) {
        val control = view ?: return
        val p = params ?: return
        place(control, p)
        if (save) FloatingSwitch.prefs(this).edit().putBoolean("right", position.right)
            .putFloat("vertical", position.verticalFraction).putBoolean("concealed", position.concealed).apply()
        updateWindow(control, p)
    }

    private fun updateWindow(control: View, p: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(control, p)
        } catch (_: RuntimeException) {
            stopShortcut()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyPlacement(false)
    }

    private fun openPicker() {
        val keyboard = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.let(ComponentName::unflattenFromString)
        try {
            if (keyboard?.packageName == packageName && keyboard.className == LocalTestKeyboard::class.java.name) {
                getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            } else {
                startActivity(Intent(this, FloatingSwitchPickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Open a text field and use Android’s keyboard switcher", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopShortcut() {
        FloatingSwitch.saveEnabled(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        getSystemService(AppOpsManager::class.java)?.stopWatchingMode(appOpsListener)
        view?.let {
            try { wm.removeViewImmediate(it) } catch (_: RuntimeException) { /* Already removed by Android. */ }
        }
        view = null
        params = null
        FloatingSwitch.saveEnabled(false)
        super.onDestroy()
    }

    private fun dp(dp: Int): Int = (dp * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val CHANNEL = "floating-keyboard-shortcut"
        const val NOTIFICATION_ID = 5123
        const val ACTION_STOP = "dev.suggestanywhere.localtest.STOP_FLOATING_KEYBOARD_SHORTCUT"
        val MOVE_EDGE = View.generateViewId()
    }
}

/** Tucked paint only: it never changes the touch window or gesture coordinates. */
internal class FloatingEdgeSliverDrawable(private val dockedRight: Boolean, night: Boolean) : Drawable() {
    private val core = if (night) Color.rgb(170, 182, 200) else Color.rgb(72, 82, 96)
    private val ink = if (night) Color.rgb(35, 43, 54) else Color.rgb(240, 244, 250)
    private val sliver = Path().apply {
        moveTo(0f, 0f)
        cubicTo(0f, 7f, 8f, 8.5f, 8f, 17f)
        cubicTo(8f, 25.5f, 0f, 27f, 0f, 34f)
        close()
    }
    private val hint = Path().apply {
        moveTo(2.5f, 14f)
        lineTo(5.5f, 17f)
        lineTo(2.5f, 20f)
    }
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 0f, 34f,
            intArrayOf(core and 0x00FFFFFF, (core and 0x00FFFFFF) or 0x50000000,
                (core and 0x00FFFFFF) or 0xE0000000.toInt(),
                (core and 0x00FFFFFF) or 0xE0000000.toInt(),
                (core and 0x00FFFFFF) or 0x50000000, core and 0x00FFFFFF),
            floatArrayOf(0f, .18f, .38f, .62f, .82f, 1f), Shader.TileMode.CLAMP)
    }
    private val chevron = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = 1f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val checkpoint = canvas.save()
        canvas.translate((if (dockedRight) b.right else b.left).toFloat(), b.top + b.height() * (10f / 54f))
        canvas.scale(b.width() / 26f * (if (dockedRight) -1f else 1f), b.height() / 54f)
        canvas.drawPath(sliver, wash)
        canvas.drawPath(hint, chevron)
        canvas.restoreToCount(checkpoint)
    }

    override fun setAlpha(alpha: Int) {
        wash.alpha = alpha
        chevron.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        wash.colorFilter = colorFilter
        chevron.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("DEPRECATION")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
