package dev.suggestanywhere.localtest

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.widget.Button
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

internal fun buttonFill(button: Button): Int =
    (((button.background as InsetDrawable).drawable!!.current) as GradientDrawable).color!!.defaultColor
internal fun glyphShape(drawable: Drawable) = ReflectionHelpers.getField<android.graphics.Path>(drawable, "shape")

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31], manifest=Config.NONE)
class KeyboardStyleTest {
    @Test fun normalPrimaryPressedAndSharingMeetContrastInBothThemes() {
        val app = RuntimeEnvironment.getApplication()
        val surfaces = mutableSetOf<Int>()
        for (night in listOf(Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO)) {
            val config = Configuration(app.resources.configuration)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            val context = app.createConfigurationContext(config)
            val style = KeyboardStyle(context)
            surfaces += style.surface
            val row = LinearLayout(context)
            style.tool(row, 0, ToolIcon.SUGGEST, "Suggest", true, primary=true) {}
            style.tool(row, 1, ToolIcon.STOP_SCREEN, "Stop screen sharing", true, active=true, screenToggle=true) {}
            style.tool(row, 2, ToolIcon.CANCEL, "Cancel", true) {}
            assertEquals(3, (0..2).map { buttonFill(row.getChildAt(it) as Button) }.toSet().size)
            for (index in 0..2) {
                val button = row.getChildAt(index) as Button
                val glyph = button.foreground
                val tint = ReflectionHelpers.getField<Paint>(glyph, "paint").color
                val normal = buttonFill(button)
                assertTrue(ColorUtils.calculateContrast(tint, normal) >= 4.5)
                button.isPressed = true
                assertNotEquals(normal, buttonFill(button))
                assertTrue(ColorUtils.calculateContrast(tint, buttonFill(button)) >= 4.5)
                val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
                try {
                    glyph.setBounds(3, 3, 33, 33)
                    glyph.alpha = 255
                    glyph.colorFilter = null
                    glyph.draw(Canvas(bitmap))
                } finally { bitmap.recycle() }
                assertTrue(glyph.intrinsicHeight > 0 && glyph.intrinsicWidth > 0)
            }
        }
        assertEquals(2, surfaces.size)
    }
}
