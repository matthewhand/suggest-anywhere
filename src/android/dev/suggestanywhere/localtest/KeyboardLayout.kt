package dev.suggestanywhere.localtest

import android.content.Context
import android.graphics.Typeface
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import kotlin.math.ceil

/** Scrollable auxiliary tools followed by pinned keys, sharing the same column geometry. */
internal class ToolbarStrip(context: Context, private val tools: LinearLayout, private val pinned: LinearLayout,
                           private val minTarget: Int) : LinearLayout(context) {
    private val style = KeyboardStyle(context)
    private val groupStroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = this@ToolbarStrip.style.groupLine
        this.style = android.graphics.Paint.Style.STROKE
        strokeWidth = this@ToolbarStrip.style.dp(1).toFloat()
    }
    init { layoutDirection = View.LAYOUT_DIRECTION_LTR }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        val screen = pinned.getChildAt(1) ?: return
        val suggest = pinned.getChildAt(2) ?: return
        val inset = groupStroke.strokeWidth / 2f
        val radius = style.dp(11).toFloat()
        canvas.drawRoundRect(pinned.left + screen.left + inset, inset,
            pinned.left + suggest.right - inset, height - inset, radius, radius, groupStroke)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val fixed = pinned.childCount
        val count = tools.childCount + fixed
        if (tools.childCount == 0 || fixed == 0) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); return }
        val columns = (width / minTarget).coerceIn(fixed + 1, count)
        val scrolling = columns - fixed
        fun columnWidth(i: Int) = maxOf(minTarget, (i + 1) * width / columns - i * width / columns)
        fun resize(child: View, width: Int) {
            if (child.layoutParams.width != width) {
                child.layoutParams.width = width
                child.requestLayout()
            }
        }
        for (i in 0 until tools.childCount) resize(tools.getChildAt(i), columnWidth(i % scrolling))
        for (i in 0 until pinned.childCount) resize(pinned.getChildAt(i), columnWidth(scrolling + i))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Center the leading glyph and label as a pair, including in a wide equal-width cell. */
internal class PreviewButton(context: Context, private val style: KeyboardStyle,
                             title: String, icon: ToolIcon, primary: Boolean, enabled: Boolean) : Button(context) {
    init {
        text = title
        contentDescription = title
        isAllCaps = false
        letterSpacing = 0f
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        minWidth = style.dp(48)
        minimumWidth = minWidth
        minHeight = style.dp(52)
        minimumHeight = minHeight
        stateListAnimator = null
        backgroundTintList = null
        background = style.insetFace(primary = primary)
        isEnabled = enabled
        setTextColor(style.actionInk(primary, enabled))
        style.leading(this, icon, primary, enabled)
    }

    private fun groupWidth() = ceil(Layout.getDesiredWidth(text, paint).toDouble()).toInt() +
        compoundDrawablesRelative[0].intrinsicWidth + compoundDrawablePadding
    fun preferredWidth() = groupWidth() + 2 * style.dp(6)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val space = (MeasureSpec.getSize(widthMeasureSpec) - groupWidth()) / 2
        val pad = maxOf(style.dp(6), space)
        setPaddingRelative(pad, style.dp(5), pad, style.dp(5))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Use one full row whenever all labels fit, otherwise use equally sized cells in two columns. */
internal class PreviewActions(context: Context) : ViewGroup(context) {
    private var columns = 1
    private var rowHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val needed = (0 until childCount).maxOf { (getChildAt(it) as PreviewButton).preferredWidth() }
        columns = when {
            width >= needed * childCount -> childCount
            width >= needed * 2 -> 2
            else -> 1
        }
        rowHeight = 0
        for (i in 0 until childCount) {
            val cell = column(i)
            val w = (cell + 1) * width / columns - cell * width / columns
            val child = getChildAt(i)
            child.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.measure(MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(width, resolveSize((childCount + columns - 1) / columns * rowHeight, heightMeasureSpec))
    }

    // Keep Insert at the end of its row when a length option is unavailable.
    private fun column(index: Int) = if (index == childCount - 1) columns - 1 else index % columns

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val start = column(i) * width / columns
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - start - child.measuredWidth else start
            val y = i / columns * rowHeight
            child.layout(x, y, x + child.measuredWidth, y + rowHeight)
        }
    }
}
