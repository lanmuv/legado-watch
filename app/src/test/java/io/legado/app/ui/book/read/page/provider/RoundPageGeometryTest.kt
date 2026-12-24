package io.legado.app.ui.book.read.page.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class RoundPageGeometryTest {

    private val size = 466
    private val edge = 10
    private val vertical = RoundPageGeometry.verticalPadding(size, edge)
    private val geometry = RoundPageGeometry(
        viewSize = size,
        edge = edge,
        paddingLeft = edge,
        paddingTop = vertical,
        visibleWidth = size - 2 * edge,
        visibleHeight = size - 2 * vertical,
    )

    /** 行的四个角都在圆内 */
    private fun assertInside(top: Float, height: Float, inset: Int) {
        val radius = size / 2f
        val left = edge + inset
        listOf(vertical + top, vertical + top + height).forEach { y ->
            val distance = hypot(left - radius, y - radius)
            assertTrue("y=$y 距圆心 $distance", distance <= radius - edge + 1f)
        }
    }

    @Test
    fun everyLineStaysInsideCircle() {
        listOf(24f, 36f, 52f, 70f).forEach { textHeight ->
            val lines = geometry.LineInsets(0f, textHeight, 1.2f)
            var y = 0f
            repeat(40) { line ->
                if (y + textHeight > size - 2 * vertical) y = 0f
                assertInside(y, textHeight, lines[line])
                y += textHeight * 1.2f
            }
        }
    }

    @Test
    fun middleLineIsWidestAndLayoutIsSymmetric() {
        val height = 36f
        val visible = size - 2 * vertical
        val middle = geometry.insetAt(visible / 2f - height / 2, height)
        assertTrue(middle < 5)
        assertTrue(geometry.insetAt(0f, height) > middle)
        assertEquals(geometry.insetAt(0f, height), geometry.insetAt(visible - height, height))
    }

    @Test
    fun lineAfterPageBreakStartsAtTopAgain() {
        val height = 36f
        val visible = size - 2 * vertical
        val lines = geometry.LineInsets(visible - height, height, 1.2f)
        assertEquals(geometry.insetAt(visible - height, height), lines[0])
        assertEquals(geometry.insetAt(0f, height), lines[1])
    }

    @Test
    fun imageCornersFitInCircle() {
        val (w, h) = geometry.fitImage(800, 600)
        assertTrue(hypot(w.toFloat(), h.toFloat()) <= size - 2 * edge + 1)
        assertEquals(800f / 600, w.toFloat() / h, 0.02f)
        assertEquals(100 to 100, geometry.fitImage(100, 100))
    }
}
