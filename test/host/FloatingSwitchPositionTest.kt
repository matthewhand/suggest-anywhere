package dev.suggestanywhere.localtest

import org.junit.Assert.*
import org.junit.Test

class FloatingSwitchPositionTest {
    @Test fun docksToEitherPhysicalEdgeAndPreservesConcealment() {
        val base = FloatingSwitchPosition(concealed = true)
        val left = base.dock(12f, 200f, 300, 1000, 60)
        val right = left.dock(280f, 700f, 300, 1000, 60)
        assertFalse(left.right)
        assertTrue(right.right)
        assertTrue(right.concealed)
        assertEquals(170, left.verticalOffset(1000, 60))
        assertEquals(670, right.verticalOffset(1000, 60))
    }

    @Test fun clampsDragOffsetsAfterRotationOrBoundaryChange() {
        val base = FloatingSwitchPosition()
        assertEquals(0, base.dock(0f, -50f, 400, 500, 60).verticalOffset(500, 60))
        assertEquals(440, base.dock(400f, 900f, 400, 500, 60).verticalOffset(500, 60))
        val bottom = base.dock(400f, 900f, 400, 500, 60)
        assertEquals(140, bottom.verticalOffset(200, 60))
        assertEquals(0, bottom.verticalOffset(48, 60))
    }

    @Test fun onlyOutwardEdgeDropsTuckAnExpandedBubble() {
        fun end(dx: Float, dy: Float, left: Int) = FloatingSwitchPosition().afterDrag(
            dx, dy, left, 300, width = 360, height = 800, controlWidth = 52, controlHeight = 54,
            edgeBand = 8, swipeDistance = 16,
        )
        assertTrue(end(24f, 0f, 308).concealed)
        assertTrue(end(-200f, 12f, 4).concealed)
        assertFalse(end(-200f, 12f, 4).right)
        assertFalse(end(24f, 0f, 294).concealed)
        assertFalse(end(-24f, 0f, 308).concealed)
        assertFalse(end(15f, 0f, 308).concealed)
        assertFalse(end(20f, 60f, 308).concealed)
    }

    @Test fun tuckedTabRevealsOnlyInwardWithoutChangingSideOrHeight() {
        for (right in listOf(false, true)) {
            val base = FloatingSwitchPosition(right = right, verticalFraction = .7f, concealed = true)
            fun end(dx: Float, dy: Float) = base.afterDrag(dx, dy, if (right) 334 else 0, 0,
                360, 800, 26, 54, edgeBand = 8, swipeDistance = 16)
            val direction = if (right) -1 else 1
            assertEquals(base.copy(concealed = false), end(direction * 30f, 2f))
            assertEquals(base, end(direction * -30f, 2f))
            assertEquals(base, end(direction * 30f, 50f))
            assertEquals(base, end(direction * 15f, 2f))
        }
    }

    @Test fun invalidGeometryRetainsEdgeAndFallsBackToMidpoint() {
        val base = FloatingSwitchPosition(right = false)
        val resized = base.dock(Float.NaN, Float.NaN, 0, 400, 60)
        assertFalse(resized.right)
        assertEquals(170, resized.verticalOffset(400, 60))
    }
}
