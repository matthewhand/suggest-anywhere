package dev.suggestanywhere.localtest

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class FloatingEdgeSliverTest {
    private data class PaintCall(val bounds: RectF, val color: Int, val style: Paint.Style?, val gradient: Boolean)

    private class RecordingCanvas : Canvas() {
        val calls = mutableListOf<PaintCall>()
        var origin = 0f to 0f
        var scale = 0f to 0f
        var restored = false

        override fun save() = 11
        override fun restoreToCount(saveCount: Int) { restored = saveCount == 11 }
        override fun translate(dx: Float, dy: Float) { origin = dx to dy }
        override fun scale(sx: Float, sy: Float) { scale = sx to sy }
        override fun drawPath(path: Path, paint: Paint) {
            val extent = RectF()
            @Suppress("DEPRECATION")
            path.computeBounds(extent, true)
            calls.add(PaintCall(extent, paint.color, paint.style, paint.shader is LinearGradient))
        }
    }

    @Test fun sliverPaintStaysWithinEightByThirtyFourWhileCaretMirrorsWithDockEdge() {
        for (right in listOf(false, true)) for (night in listOf(false, true)) {
            val canvas = RecordingCanvas()
            val drawable = FloatingEdgeSliverDrawable(right, night)
            assertTrue(canvas.calls.isEmpty())
            drawable.setBounds(10, 20, 62, 128) // 2 px per dp, nonzero origin.
            drawable.draw(canvas)
            assertEquals((if (right) 62f else 10f) to 40f, canvas.origin)
            assertEquals((if (right) -2f else 2f) to 2f, canvas.scale)
            assertTrue(canvas.restored)
            assertEquals(2, canvas.calls.size)
            assertEquals(RectF(0f, 0f, 8f, 34f), canvas.calls[0].bounds)
            // Robolectric Legacy reports null for Paint default style; gradient presence proves the wash.
            assertTrue(canvas.calls[0].gradient)
            assertEquals(RectF(2.5f, 14f, 5.5f, 20f), canvas.calls[1].bounds)
            assertEquals(Paint.Style.STROKE, canvas.calls[1].style)
            assertFalse(canvas.calls[1].gradient)
            assertEquals(if (night) Color.rgb(35, 43, 54) else Color.rgb(240, 244, 250),
                canvas.calls[1].color)
        }
    }
}
