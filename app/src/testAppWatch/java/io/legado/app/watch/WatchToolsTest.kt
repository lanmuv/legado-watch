package io.legado.app.watch

import io.legado.app.help.config.ThemeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class WatchToolsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun theme(name: String, accent: String, night: Boolean = true) =
        ThemeConfig.Config(name, night, "#ff000000", accent, "#ff000000", "#ff000000", false, null, 0)

    @Test
    fun watchThemeIsNamedAfterItsAccent() {
        assertEquals("腕上橙", themeLabel(theme(WATCH_THEME_NAME, "#ffffb27a"), emptyList()))
        assertEquals("腕上蓝", themeLabel(theme(WATCH_THEME_NAME, "#ff8ab8ff"), emptyList()))
        assertEquals("腕上自选色", themeLabel(theme(WATCH_THEME_NAME, "#ff123456"), emptyList()))
    }

    @Test
    fun otherThemesShowTheChangedAccent() {
        val black = theme("A屏黑", "#ffffffff")
        assertEquals("A屏黑", themeLabel(black, listOf(black)))
        assertEquals("A屏黑 · 蓝", themeLabel(theme("A屏黑", "#ff8ab8ff"), listOf(black)))
        assertEquals("深色", themeLabel(theme("", "#ff8ab8ff"), listOf(black)))
    }

    @Test
    fun checksForUpdatesOncePerDay() {
        val day = 86_400_000L
        assertTrue(WatchUpdater.dueForCheck(0, 100 * day))
        assertFalse(WatchUpdater.dueForCheck(100 * day, 100 * day + 1000))
        assertTrue(WatchUpdater.dueForCheck(99 * day, 100 * day))
        // 时间被往回调过
        assertTrue(WatchUpdater.dueForCheck(101 * day, 100 * day))
    }

    @Test
    fun foldersComeFirst() {
        temp.newFile("a.txt").writeText("abc")
        File(temp.newFolder("z"), "x").writeText("1")
        val rows = fileRows(temp.root)
        assertEquals(listOf("z", "a.txt"), rows.map { it.file.name })
        assertEquals(1, rows[0].count)
        assertEquals(3L, rows[1].size)
        assertTrue(fileRows(null).isEmpty())
    }

    @Test
    fun markdownBecomesPlainParagraphs() {
        assertEquals(listOf("标题", "看 说明 里的 代码"), textParts("# 标题\n\n---\n- 看 [说明](https://a.b) 里的 **`代码`**"))
        assertEquals(listOf(300, 100), textParts("字".repeat(400)).map { it.length })
        assertEquals(5, textParts("行\n".repeat(50), limit = 5).size)
    }
}
