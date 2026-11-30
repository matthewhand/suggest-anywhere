package dev.suggestanywhere.localtest

import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.*
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import androidx.core.graphics.PathParser
import kotlin.math.roundToInt

internal enum class ToolIcon(private val pathData: String) {
    KEYBOARD("M3,5h18v14H3z M6,9h1 M10,9h1 M14,9h1 M18,9h0.1 M6,12h1 M10,12h1 M14,12h1 M18,12h0.1 M8,15h8"),
    SCREEN("M3,9V4h5 M16,4h5v5 M21,15v5h-5 M8,20H3v-5 M11,12a1,1 0,1 0,2,0a1,1 0,1 0,-2,0z"),
    STOP_SCREEN("M3,9V4h5 M16,4h5v5 M21,15v5h-5 M8,20H3v-5 M9,9h6v6H9z"),
    SUGGEST("M10,3l2.2,6.7L19,12l-6.8,2.3L10,21l-2.2,-6.7L1,12l6.8,-2.3z M19,2v5 M16.5,4.5h5"),
    BUBBLE("M5,4h12a3,3 0,0 1,3 3v9a3,3 0,0 1,-3 3H9l-5,2v-3a3,3 0,0 1,-2 -3V7a3,3 0,0 1,3 -3z M6,9h9 M6,14h6"),
    MODES("M3,6h18 M3,12h18 M3,18h18 M8,4v4 M16,10v4 M10,16v4"),
    CLIPBOARD("M8,4H5v17h14V4h-3 M8,3h8v4H8z M8,11h8 M8,15h6"),
    SELECTION("M4,7V3h4 M16,3h4v4 M20,17v4h-4 M8,21H4v-4 M8,9h8 M12,9v6"),
    CANCEL("M6,6l12,12 M18,6L6,18"),
    REFRESH("M20,10a8,8 0,1 0,-1,7 M20,4v6h-6"),
    MIC("M9,5a3,3 0,0 1,6,0v6a3,3 0,0 1,-6,0z M5,11a7,7 0,0 0,14,0 M12,18v4 M8,22h8"),
    BACK("M12,5l-7,7l7,7 M6,12h15"),
    SHORTER("M3,5h16 M3,10h12 M3,15h6 M13,17h8"),
    LONGER("M3,5h16 M3,10h12 M3,15h6 M13,17h8 M17,13v8"),
    RETURN("M20,5v9H4 M10,8l-6,6l6,6"),
    INSERT("M9,7V5h12v14H9v-2 M2,12h14 M12,8l4,4l-4,4"),
    PENCIL("M11,20H4V3h12v6 M7,7h6 M7,11h3 M12,15l6,-6l3,3l-6,6l-4,1z"),
    GEAR("M10,3h4l0.6,2.3 1.4,1 2.3,-0.5 2,3.4 -1.6,1.8v2l1.6,1.8 -2,3.4 -2.3,-0.5 -1.4,1 -0.6,2.3h-4l-0.6,-2.3 -1.4,-1 -2.3,0.5 -2,-3.4 1.6,-1.8v-2L3.7,9.2l2,-3.4 2.3,0.5 1.4,-1z M15,12a3,3 0,1 1,-6,0a3,3 0,1 1,6,0z"),
    CLOUD_SETTINGS("M7,17H6a4,4 0,0 1,0,-8a6,6 0,0 1,11,-1a4.5,4.5 0,0 1,1,9h-1 M12,12v6 M12,21h0.1");

    val shape: Path = PathParser.createPathFromPathData(pathData)
}

private class Glyph(icon: ToolIcon, val size: Int, color: Int, bold: Boolean = false) : Drawable() {
    private val shape = icon.shape
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = if (bold) 2.3f else 1.8f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width()/24f, bounds.height()/24f)
        canvas.drawPath(shape, paint)
        canvas.restoreToCount(save)
    }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Drawable opacity is unused") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal class KeyboardStyle(private val context: Context) {
    private val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun color(light: String, night: String) = Color.parseColor(if (dark) night else light)
    val surface = color("#F5F7FA", "#171B20")
    val ink = color("#18232D", "#EFF4F8")
    private val muted = color("#737D85", "#99A3AE")
    private val face = color("#FFFFFF", "#262D34")
    val groupLine get() = line
    private val line = color("#B9C4CC", "#53616D")
    private val activeFill = color("#C6EBDE", "#224D41")
    private val activeInk = color("#0B4C3A", "#BBF4DE")
    private val accent = color("#397560", "#85CAB0")
    private val primaryFill = color("#215C91", "#A2CEF5")
    private val primaryInk = color("#FFFFFF", "#122D44")
    private val primaryPressed = color("#194971", "#C3DFF8")
    private val press = color("#D5E5EB", "#3A505A")
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private fun face(fill: Int, stroke: Int) = GradientDrawable().apply {
        cornerRadius = dp(9).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }
    fun insetFace(active: Boolean = false, primary: Boolean = false): Drawable =
        InsetDrawable(buttonFace(active, primary), dp(3))
    fun glyph(icon: ToolIcon, size: Int): Drawable = Glyph(icon, dp(size), ink)
    fun actionInk(primary: Boolean, enabled: Boolean) = when { !enabled -> muted; primary -> primaryInk; else -> ink }
    fun leading(button: Button, icon: ToolIcon, primary: Boolean, enabled: Boolean) {
        button.compoundDrawablePadding = dp(8)
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(Glyph(icon, dp(16), actionInk(primary, enabled)), null, null, null)
    }
    fun buttonFace(active: Boolean = false, primary: Boolean = false): Drawable {
        val fill = when { primary -> primaryFill; active -> activeFill; else -> face }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), face(if (primary) primaryPressed else press, accent))
            addState(intArrayOf(android.R.attr.state_focused), face(fill, accent))
            addState(intArrayOf(), face(fill, if (active || primary) accent else line))
        }
    }

    private data class Slot(val icon: ToolIcon, val label: String, val enabled: Boolean, val active: Boolean,
                            val primary: Boolean, val owner: Any?)
    private fun brandGlyph(tint: Int): Drawable {
        val mark = try {
            context.getDrawable(dev.suggestanywhere.competition.R.drawable.suggest_anywhere_mark)?.mutate()
        } catch (_: android.content.res.Resources.NotFoundException) { null }
        return if (mark == null) Glyph(ToolIcon.BUBBLE, dp(22), tint) else
            android.graphics.drawable.LayerDrawable(arrayOf(mark)).apply {
                setLayerSize(0, dp(30), dp(30))
                setLayerGravity(0, Gravity.CENTER)
            }
    }

    fun tool(row: LinearLayout, index: Int, icon: ToolIcon, label: String, enabled: Boolean, active: Boolean = false,
             screenToggle: Boolean = false, owner: Any? = null, primary: Boolean = false, run: () -> Unit) {
        val slot = Slot(icon, label, enabled, active, primary, owner)
        val old = row.getChildAt(index) as? Button
        if (old?.tag == slot) {
            old.setOnClickListener { if (old.isEnabled && old.parent === row) run() }
            return
        }
        val keepFocus = old?.hasFocus() == true
        if (old != null) row.removeViewAt(index)
        val target = dp(48)
        val button = Button(context).apply {
            tag = slot
            layoutParams = LinearLayout.LayoutParams(target, dp(52))
            minWidth = target; minHeight = target
            setPadding(0, 0, 0, 0)
            stateListAnimator = null
            backgroundTintList = null
            background = insetFace(active, primary)
            val tint = when { !enabled -> muted; primary -> primaryInk; active -> activeInk; else -> ink }
            foreground = if (icon == ToolIcon.BUBBLE) brandGlyph(tint) else Glyph(icon, dp(22), tint, bold = primary)
            foregroundGravity = Gravity.CENTER
            contentDescription = label
            tooltipText = label
            isEnabled = enabled
            isSelected = active
            if (screenToggle) {
                if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = if (active) "Screen sharing on" else "Screen sharing off"
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.isCheckable = true
                        info.isChecked = active
                    }
                }
            }
            setOnClickListener { if (isEnabled && parent === row) run() }
        }
        row.addView(button, index)
        if (keepFocus) button.requestFocus()
    }
}
