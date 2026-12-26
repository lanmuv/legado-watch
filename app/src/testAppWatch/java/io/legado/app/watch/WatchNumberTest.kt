package io.legado.app.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchNumberTest {

    @Test
    fun onlyNumbersInRange() {
        assertEquals(1, numberIn("1", 340))
        assertEquals(340, numberIn("340", 340))
        assertNull(numberIn("341", 340))
        assertNull(numberIn("0", 340))
        assertNull(numberIn("", 340))
        assertNull(numberIn("99999999999", 340))
        // 没有章节时什么都跳不了
        assertNull(numberIn("1", 0))
    }
}
