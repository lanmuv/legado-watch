package io.legado.app.watch

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPaletteTest {

    /** 背景色、强调色：手表默认主题、内置主题，以及强调色和背景几乎一样的极端情况 */
    private val themes = listOf(
        0xFF000000 to 0xFFFFB27A, 0xFF000000 to 0xFFFFFFFF, 0xFF424242 to 0xFFE0E0E0, 0xFF3B3A38 to 0xFFC4C4C4,
        0xFF000000 to 0xFFCCA759, 0xFFFBFBFB to 0xFFF44336, 0xFFF5F5F5 to 0xFFD4D0DA, 0xFFF5F5F5 to 0xFFE53935,
        0xFFECEDEF to 0xFF768C9D, 0xFFFDFDFD to 0xFF8F8F8F, 0xFFFFFFFF to 0xFFF0E8AF,
        0xFF000000 to 0xFF000000, 0xFFFFFFFF to 0xFFFFFFFF, 0xFF102040 to 0xFF102040,
    )

    @Test
    fun textStaysReadable() = themes.forEach { (background, accent) ->
        val p = WatchPalette(Color(background), Color(accent))
        val name = "%X %X".format(background, accent)
        assertTrue(name, contrast(p.text, p.surface) >= 7f)
        assertTrue(name, contrast(p.accent, p.surface) >= 4f)
        assertTrue(name, contrast(p.dim, p.surface) >= 4.5f)
        assertTrue(name, contrast(p.onAccent, p.accent) >= 4.5f)
        assertTrue(name, contrast(p.error, p.surface) >= 4.5f)
    }

    @Test
    fun watchThemeKeepsItsAccent() {
        val p = WatchPalette(Color.Black, Color(WATCH_ACCENT))
        assertEquals(Color(WATCH_ACCENT), p.accent)
        assertEquals(Color.Black, p.onAccent)
        assertTrue(p.dark)
    }
}
