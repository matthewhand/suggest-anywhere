package dev.suggestanywhere.localtest

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.PowerManager
import android.hardware.display.DisplayManager
import android.app.AlertDialog
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.projection.MediaProjectionConfig
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import java.io.ByteArrayOutputStream

// Activity, service and IME use the main thread. The permission result never leaves this process.
internal object ScreenCaptureResult {
    const val EXTRA_REQUEST = "screen_request"
    private var sequence = 0L
    private var complete: ((ByteArray?) -> Unit)? = null
    private var stopCapture: (() -> Unit)? = null
    private var canSample: (() -> Boolean)? = null
    /** Replace the pending request and cancel any in-flight grab it still owns. */
    fun begin(maySample: () -> Boolean, receiver: (ByteArray?) -> Unit): Long {
        cancel(sequence)
        canSample = maySample
        complete = receiver
        stopCapture = null
        return ++sequence
    }
    fun pending(id: Long) = id == sequence && complete != null

    fun maySample(id: Long) = pending(id) && canSample?.invoke() == true

    /** Release the lease before handing bytes to the consumer; late frames are wiped. */
    fun deliver(id: Long, bitmap: ByteArray?) {
        if (!pending(id)) {
            bitmap?.fill(0)
            return
        }
        val receiver = complete
        canSample = null
        complete = null
        stopCapture = null
        receiver?.invoke(bitmap)
    }

    fun onCancellation(id: Long, action: () -> Unit) {
        if (pending(id)) stopCapture = action
    }

    fun cancel(id: Long) {
        if (!pending(id)) return
        complete = null
        canSample = null
        val stop = stopCapture
        stopCapture = null
        stop?.invoke()
    }
}

/** Hosts Android's projection permission picker; hands an accepted grant to the service by request ID. */
class ScreenConsentActivity : Activity() {
    private val request: Long get() = intent.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST, -1)
    private var handedOff = false
    private var pickerLaunched = false
    private var explanation: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // The wrapper only requests the OS dialog and should never become an input target.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        if (!ScreenCaptureResult.pending(request)) {
            finish()
            return
        }
        ScreenCaptureResult.onCancellation(request) { finishActivity(CONSENT); finish() }
        pickerLaunched = state?.getBoolean(PICKER_LAUNCHED) == true
        if (pickerLaunched) return
        val preferences = getPreferences(MODE_PRIVATE)
        if (preferences.getBoolean(EXPLAINED, false)) {
            launchPicker()
        } else {
            explanation = AlertDialog.Builder(this)
                .setTitle("Use screen?")
                .setMessage("Android will ask to share your display. Only tapping Suggest sends visible screen content to Google through Firebase AI. Cancel to keep using Suggest without the screen.")
                .setNegativeButton("Cancel") { _, _ -> finish() }
                .setPositiveButton("Continue") { _, _ ->
                    if (ScreenCaptureResult.pending(request)) {
                        preferences.edit().putBoolean(EXPLAINED, true).apply()
                        launchPicker()
                    } else finish()
                }
                .setOnCancelListener { finish() }
                .show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(PICKER_LAUNCHED, pickerLaunched)
        super.onSaveInstanceState(outState)
    }

    private fun launchPicker() {
        val manager = getSystemService(MediaProjectionManager::class.java)

        try {
            val picker = if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
            startActivityForResult(picker, CONSENT)
            pickerLaunched = true
        } catch (_: RuntimeException) {
            finish()
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == CONSENT && result == RESULT_OK && data != null && ScreenCaptureResult.pending(request)) {
            try {
                startForegroundService(Intent(this, ScreenSharingService::class.java)
                    .putExtra(ScreenCaptureResult.EXTRA_REQUEST, request)
                    .putExtra(ScreenSharingService.EXTRA_GRANT, data))
                handedOff = true
            } catch (_: RuntimeException) {
                // onDestroy reports cancellation to the IME.
            }
        }
        finish()
    }

    override fun onDestroy() {
        explanation?.dismiss()
        if (!handedOff && !isChangingConfigurations) ScreenCaptureResult.deliver(request, null)
        super.onDestroy()
    }

    private companion object {
        const val CONSENT = 45
        const val EXPLAINED = "explained_screen_sharing"
        const val PICKER_LAUNCHED = "picker_launched"
    }
}

internal interface ProjectionDriver {
    fun grab(id: Long)
    fun stopSharing()
}

// Both services and the consent Activity interact on the main thread within this process.
internal object ActiveProjection {
    var driver: ProjectionDriver? = null
        private set
    var onEnded: (() -> Unit)? = null
    fun attach(value: ProjectionDriver) {
        check(driver == null)
        driver = value
    }
    fun detach(value: ProjectionDriver) {
        if (driver !== value) return
        driver = null
        onEnded?.invoke()
    }
}

/** Owns the foreground projection; individual taps attach a temporary reader for only one frame. */
class ScreenSharingService : Service(), ProjectionDriver {
    private val handler = Handler(Looper.getMainLooper())
    private val grabTimers = Any()
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var grabId: Long? = null
    private var ending = false
    private var grantId = -1L
    private var registeredForLock = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) stopSharing()
        }
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { stopSharing() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(ScreenCaptureResult.EXTRA_REQUEST, -1) ?: -1
        if (intent?.action == STOP) {
            if (id == grantId || projection == null) stopSharing()
            return START_NOT_STICKY
        }
        if (ending || projection != null) {
            ScreenCaptureResult.deliver(id, null)
            return START_NOT_STICKY
        }
        try {
            val grant = intent?.getParcelableExtra<Intent>(EXTRA_GRANT)
            val notices = getSystemService(NotificationManager::class.java)
            notices.createNotificationChannel(NotificationChannel(CHANNEL, "Screen sharing", NotificationManager.IMPORTANCE_LOW))
            val stop = Intent(this, ScreenSharingService::class.java).setAction(STOP)
                .putExtra(ScreenCaptureResult.EXTRA_REQUEST, id)
            val button = PendingIntent.getService(this, id.toInt(), stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startForeground(17, Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Suggest Anywhere · Screen sharing")
                .setContentText("Use screen, Refresh and Suggest each read a fresh frame.")
                .setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Stop sharing", button).build())
                .build())
            check(grant != null && ScreenCaptureResult.pending(id) && unlocked())
            grantId = id
            val media = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, grant)
            projection = checkNotNull(media)
            media.registerCallback(callback, handler)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
            else registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
            registeredForLock = true
            val size = dimensions()
            display = checkNotNull(media.createVirtualDisplay("Suggest Anywhere screen sharing", size.width, size.height,
                size.density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, handler))
            ActiveProjection.attach(this)
            grab(id)
        } catch (_: RuntimeException) {
            stopSharing()
            ScreenCaptureResult.deliver(id, null)
        }
        return START_NOT_STICKY
    }

    private fun unlocked() = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun grab(id: Long) {
        if (ending || display == null || grabId != null || !ScreenCaptureResult.pending(id)) {
            ScreenCaptureResult.deliver(id, null)
            return
        }
        grabId = id
        ScreenCaptureResult.onCancellation(id) { if (grabId == id) finishGrab(id, null) }
        scheduleGrab(20_000) { if (grabId == id) finishGrab(id, null) }
        scheduleGrab(0) { waitForEditor(id) }
    }

    private data class Dimensions(val width: Int, val height: Int, val density: Int)
    @Suppress("DEPRECATION")
    private fun dimensions(): Dimensions {
        val metrics = android.util.DisplayMetrics()
        getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(metrics)
        val scale = minOf(1f, 1280f / maxOf(metrics.widthPixels, metrics.heightPixels))
        return Dimensions((metrics.widthPixels * scale).toInt().coerceAtLeast(1),
            (metrics.heightPixels * scale).toInt().coerceAtLeast(1), (metrics.densityDpi * scale).toInt().coerceAtLeast(1))
    }

    /** Waits within the grab timeout for the IME to verify the editor before exposing a surface. */
    private fun waitForEditor(id: Long) {
        if (grabId != id || ending) return
        if (!unlocked()) { stopSharing(); return }
        if (!ScreenCaptureResult.maySample(id)) {
            scheduleGrab(100) { waitForEditor(id) }
            return
        }
        try {
            val size = dimensions()
            val vd = checkNotNull(display)
            vd.resize(size.width, size.height, size.density)
            // The reader is new for this tap; it cannot contain a frame buffered during an earlier grab.
            val input = ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 2)
            reader = input
            input.setOnImageAvailableListener({ source ->
                if (grabId != id || reader !== source || ending) return@setOnImageAvailableListener
                if (!unlocked()) { stopSharing(); return@setOnImageAvailableListener }
                if (!ScreenCaptureResult.maySample(id)) { finishGrab(id, null); return@setOnImageAvailableListener }
                try {
                    val bitmap = source.acquireLatestImage()?.use { image ->
                        val plane = image.planes.first()
                        check(plane.pixelStride == 4)
                        val pixels = IntArray(size.width * size.height)
                        val row = ByteArray(size.width * 4)
                        try {
                            for (y in 0 until size.height) {
                                plane.buffer.position(y * plane.rowStride)
                                plane.buffer.get(row)
                                for (x in 0 until size.width) {
                                    val i = x * 4
                                    pixels[y * size.width + x] = Color.argb(row[i + 3].toInt() and 255,
                                        row[i].toInt() and 255, row[i + 1].toInt() and 255, row[i + 2].toInt() and 255)
                                }
                            }
                            Bitmap.createBitmap(pixels, size.width, size.height, Bitmap.Config.ARGB_8888)
                        } finally { pixels.fill(0); row.fill(0) }
                    } ?: return@setOnImageAvailableListener
                    val jpeg = try {
                        if (bitmap.hasDetail()) ByteArrayOutputStream().use { stream ->
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, stream))
                            stream.toByteArray()
                        } else null
                    } finally { bitmap.recycle() }
                    finishGrab(id, jpeg)
                } catch (_: RuntimeException) { finishGrab(id, null) }
            }, handler)
            vd.surface = input.surface
        } catch (_: RuntimeException) { finishGrab(id, null) }
    }

    private fun scheduleGrab(delay: Long, task: Runnable) {
        handler.postAtTime(task, grabTimers, android.os.SystemClock.uptimeMillis() + delay)
    }

    private fun detachReader() {
        handler.removeCallbacksAndMessages(grabTimers)
        try { display?.surface = null } finally {
            val old = reader
            reader = null
            old?.setOnImageAvailableListener(null, null)
            old?.close()
        }
    }

    /** Detaches the per-tap reader before dispatch; the projection can stay active for a later tap. */
    private fun finishGrab(id: Long, jpeg: ByteArray?) {
        if (grabId != id) { jpeg?.fill(0); return }
        grabId = null
        try {
            detachReader()
        } catch (_: RuntimeException) {
            jpeg?.fill(0)
            stopSharing()
            ScreenCaptureResult.deliver(id, null)
            return
        }
        ScreenCaptureResult.deliver(id, jpeg)
    }

    override fun stopSharing() {
        if (ending) return
        ending = true
        val pending = grabId
        grabId = null
        try { detachReader() } catch (_: RuntimeException) {}
        try { display?.release() } catch (_: RuntimeException) {}
        display = null
        val old = projection
        projection = null
        try { old?.unregisterCallback(callback) } catch (_: RuntimeException) {}
        try { old?.stop() } catch (_: RuntimeException) {}
        if (registeredForLock) { unregisterReceiver(screenOff); registeredForLock = false }
        ActiveProjection.detach(this)
        if (pending != null) ScreenCaptureResult.deliver(pending, null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { stopSharing(); super.onDestroy() }

    internal companion object {
        const val EXTRA_GRANT = "projection_grant"
        private const val STOP = "dev.suggestanywhere.competition.STOP_SCREEN_SHARING"
        private const val CHANNEL = "screen_sharing"
    }
}

// Android redacts FLAG_SECURE/content-sensitive windows. Uniform or predominantly black output is unusable.
private fun Bitmap.hasDetail(): Boolean {
    var lit = 0
    var first = -1
    var differing = 0
    for (y in 1..48) for (x in 1..32) {
        val p = getPixel((width - 1) * x / 33, (height - 1) * y / 49)
        if (Color.alpha(p) == 0) continue
        val level = (Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p)) / 10
        if (level > 24) lit++
        if (first < 0) first = level
        if (kotlin.math.abs(first - level) > 20) differing++
    }
    return lit >= 130 && differing >= 12
}
