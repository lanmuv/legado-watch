package io.legado.app.watch

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WatchCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun countIncludesTheStartingChapter() {
        assertEquals(19, cacheEnd(0, 20, 500))
        assertEquals(129, cacheEnd(30, 100, 500))
        // 正好 20 章和不足 20 章
        assertEquals(19, cacheEnd(0, 20, 20))
        assertEquals(499, cacheEnd(495, 20, 500))
    }

    @Test
    fun unknownTotalKeepsTheLimit() {
        assertEquals(19, cacheEnd(0, 20, 0))
        assertEquals(109, cacheEnd(10, 100, 0))
    }

    @Test
    fun onlyAllMayBeUnlimited() {
        assertEquals(-1, cacheEnd(3, Int.MAX_VALUE, 0))
        assertEquals(499, cacheEnd(3, Int.MAX_VALUE, 500))
    }

    @Test
    fun countsTopLevelChaptersAndAllBytes() {
        val dir = folder.newFolder("book")
        File(dir, "1.nb").writeText("12345")
        File(dir, "2.nb").writeText("123")
        File(dir, "cover.jpg").writeText("1")
        File(dir, "images").mkdir()
        File(dir, "images/3.nb").writeText("12")
        assertEquals(2 to 11L, measureCache(dir))
        assertEquals(0 to 0L, measureCache(File(dir, "missing")))
    }
}
