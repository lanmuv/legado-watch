package io.legado.app.watch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeClosesTest {
    private fun closes(distance: Float, farthest: Float = distance, speed: Float = 0f) =
        swipeCloses(distance, farthest, width = 466f, speed = speed, flick = 800f)

    @Test
    fun `拖得够远就返回`() = assertTrue(closes(200f))

    @Test
    fun `拖得够远时不受松手瞬间的负速度影响`() = assertTrue(closes(300f, speed = -5000f))

    @Test
    fun `短促一甩也返回`() = assertTrue(closes(40f, speed = 1500f))

    @Test
    fun `慢慢拖一小段不返回`() = assertFalse(closes(100f, speed = 100f))

    @Test
    fun `拖出去又收回来算反悔`() = assertFalse(closes(200f, farthest = 300f))
}
