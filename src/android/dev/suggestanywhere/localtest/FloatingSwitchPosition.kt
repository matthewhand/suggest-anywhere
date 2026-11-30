package dev.suggestanywhere.localtest

import kotlin.math.abs

/** Display-relative placement, independent of the overlay's current pixel bounds. */
internal data class FloatingSwitchPosition(
    val right: Boolean = true,
    val verticalFraction: Float = .5f,
    val concealed: Boolean = false,
) {
    fun verticalOffset(height: Int, controlHeight: Int): Int =
        ((height - controlHeight).coerceAtLeast(0) * fraction(verticalFraction)).toInt()

    fun dock(centerX: Float, centerY: Float, width: Int, height: Int, controlHeight: Int): FloatingSwitchPosition {
        val span = (height - controlHeight).coerceAtLeast(0)
        val y = if (span == 0) .5f else fraction((centerY - controlHeight / 2f) / span)
        return copy(right = if (width > 0 && centerX.isFinite()) centerX >= width / 2f else right, verticalFraction = y)
    }

    /**
     * Expanded: a predominantly horizontal outward drag ending in the usable edge band conceals.
     * Concealed: a deliberate inward swipe reveals at the same edge and vertical anchor.
     * Other drags on a concealed tab are consumed without moving it or changing its size.
     */
    fun afterDrag(
        dx: Float, dy: Float, left: Int, top: Int, width: Int, height: Int,
        controlWidth: Int, controlHeight: Int, edgeBand: Int, swipeDistance: Int,
    ): FloatingSwitchPosition {
        val horizontal = dx.isFinite() && dy.isFinite() &&
            abs(dx) >= swipeDistance && abs(dx) > abs(dy)
        if (concealed) {
            val inward = if (right) dx < 0 else dx > 0
            return if (horizontal && inward) copy(concealed = false) else this
        }
        val docked = dock(left + controlWidth / 2f, top + controlHeight / 2f, width, height, controlHeight)
        if (!horizontal || controlWidth >= width) return docked
        val edge = when {
            dx < 0 && left <= edgeBand -> false
            dx > 0 && width - controlWidth - left <= edgeBand -> true
            else -> return docked
        }
        return docked.copy(right = edge, concealed = true)
    }

    private fun fraction(value: Float) = if (value.isFinite()) value.coerceIn(0f, 1f) else .5f
}
