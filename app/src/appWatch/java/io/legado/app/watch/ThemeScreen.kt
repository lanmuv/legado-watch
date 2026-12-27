package io.legado.app.watch

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.lib.theme.ThemeStateStore
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.utils.putPrefInt
import kotlin.math.max
import kotlin.math.min

/** 手表界面用到的全部颜色，由主题的背景色和强调色推算 */
internal class WatchPalette(val background: Color, themeAccent: Color) {
    /** 黑字和白字里选看得更清楚的那个 */
    val dark = contrast(background, Color.White) > contrast(background, Color.Black)
    val text = when {
        dark -> Color.White
        contrast(Color(0xFF1B1A19), background) >= TEXT_CONTRAST + 1 -> Color(0xFF1B1A19)
        else -> Color.Black
    }

    /** 卡片、按钮：背景向文字色靠一点，再带一点强调色。中灰背景上这样会看不清字，改为往反方向靠 */
    val surface = awayFromText(mix(mix(background, text, if (dark) 0.10f else 0.06f), themeAccent, 0.03f), TEXT_CONTRAST)

    /** 正在读的书这类要突出的卡片 */
    val highlight = awayFromText(mix(surface, themeAccent, if (dark) 0.16f else 0.20f), 4.5f)

    /** 进度条底、加减按钮、封面底、功能键 */
    val track = mix(background, text, if (dark) 0.21f else 0.15f)

    /** 有的主题强调色和背景太接近，直接拿来写字看不清，向文字色靠到够清楚为止 */
    val accent = readable(themeAccent.compositeOver(background), 4f)

    /** 放在强调色上面的文字和图标 */
    val onAccent = if (contrast(accent, Color.Black) >= contrast(accent, Color.White)) Color.Black else Color.White
    val dim = readable(mix(background, text, 0.62f), 4.5f)
    /** 写在 [highlight] 上的小字。它的底色更深，[accent] 和 [dim] 放上去不够清楚 */
    val accentOnHighlight = readable(accent, 4.5f, listOf(highlight))
    val dimOnHighlight = readable(dim, 4.5f, listOf(highlight))
    val faint = mix(background, text, 0.45f)
    val error = readable(if (dark) Color(0xFFF28B82) else Color(0xFFB3261E), 4.5f)
    val dangerSurface = mix(background, error, if (dark) 0.32f else 0.16f)

    private fun awayFromText(color: Color, ratio: Float): Color {
        val far = if (dark) Color.Black else Color.White
        return steps { mix(color, far, it) }.firstOrNull { contrast(text, it) >= ratio } ?: far
    }

    /** 向文字色靠，直到在这几种底色上都够清楚 */
    private fun readable(color: Color, ratio: Float, on: List<Color> = listOf(surface, background)): Color =
        steps { mix(color, text, it) }.firstOrNull { mixed -> on.all { contrast(mixed, it) >= ratio } } ?: text
}

private const val TEXT_CONTRAST = 7f

private fun steps(color: (Float) -> Color) = (0..10).asSequence().map { color(it / 10f) }

private fun mix(from: Color, to: Color, part: Float) = Color(
    red = from.red + (to.red - from.red) * part,
    green = from.green + (to.green - from.green) * part,
    blue = from.blue + (to.blue - from.blue) * part,
)

internal fun contrast(a: Color, b: Color): Float {
    val first = a.luminance() + 0.05f
    val second = b.luminance() + 0.05f
    return max(first, second) / min(first, second)
}

/** 手表自带的主题：黑底省电，橙色强调 */
internal const val WATCH_THEME_NAME = "腕上橙"
internal const val WATCH_ACCENT = 0xFFFFB27A.toInt()

private val WATCH_THEME = ThemeConfig.Config(
    themeName = WATCH_THEME_NAME,
    isNightTheme = true,
    primaryColor = "#ff000000",
    accentColor = "#ffffb27a",
    backgroundColor = "#ff000000",
    bottomBackground = "#ff000000",
    transparentNavBar = false,
    backgroundImgPath = null,
    backgroundImgBlur = 0,
)

private val ACCENTS = listOf(
    "橙" to WATCH_ACCENT,
    "黄" to 0xFFF2CC60.toInt(),
    "绿" to 0xFF7FD99A.toInt(),
    "青" to 0xFF6FD6D2.toInt(),
    "蓝" to 0xFF8AB8FF.toInt(),
    "紫" to 0xFFC3A6FF.toInt(),
    "粉" to 0xFFFF9EC0.toInt(),
    "白" to 0xFFE6E1DC.toInt(),
)

internal fun themeName(context: Context): String = themeLabel(ThemeConfig.getDurConfig(context), allThemes())

/**
 * 正在用的主题怎么称呼。自带的主题跟着强调色叫「腕上橙」「腕上蓝」；
 * 其他主题单独换过强调色时把颜色写在后面，否则名字和界面对不上。
 */
internal fun themeLabel(current: ThemeConfig.Config, themes: List<ThemeConfig.Config>): String {
    val accent = ACCENTS.find { Color(it.second) == opaque(current.accentColor) }?.first
    if (isWatchTheme(current)) return accent?.let { "腕上$it" } ?: "腕上自选色"
    val name = current.themeName.ifBlank { if (current.isNightTheme) "深色" else "浅色" }
    if (themes.none { sameTheme(it, current) && recolored(it, current) }) return name
    return "$name · ${accent ?: "已改色"}"
}

private fun isWatchTheme(theme: ThemeConfig.Config) = sameTheme(theme, WATCH_THEME)

private fun allThemes() = listOf(WATCH_THEME) + ThemeConfig.configList.filter { it.themeName != WATCH_THEME_NAME }

private fun sameTheme(a: ThemeConfig.Config, b: ThemeConfig.Config) = a.themeName == b.themeName && a.isNightTheme == b.isNightTheme

/** 用着 [theme]，但强调色已经单独换过 */
internal fun recolored(theme: ThemeConfig.Config, current: ThemeConfig.Config): Boolean =
    runCatching { opaque(theme.accentColor) != opaque(current.accentColor) }.getOrDefault(false)

/** 选主题。手表界面和手机版页面用的是同一套主题，在这里换，两边一起变 */
@Composable
internal fun ThemeScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    // 换完主题后重新读一次，更新选中的那一项
    val version = ThemeStateStore.version
    val current = remember(version) { ThemeConfig.getDurConfig(activity) }
    val accent = remember(version) { ThemeStore.accentColor(activity) }
    val themes = remember(version) {
        allThemes().partition { it.isNightTheme }
    }
    Page("主题") {
        item { SectionTitle("强调色") }
        item {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                ACCENTS.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (name, color) ->
                            AccentDot(name, Color(color), selected = color == accent) {
                                activity.putPrefInt(if (AppConfig.isNightTheme) PreferKey.cNAccent else PreferKey.cAccent, color)
                                ThemeConfig.applyDayNight(activity)
                            }
                        }
                    }
                }
            }
        }
        listOf("深色，省电" to themes.first, "浅色，阳光下更清楚" to themes.second).forEach { (title, list) ->
            item { SectionTitle(title) }
            list.forEach { theme ->
                item {
                    val used = current.takeIf { sameTheme(it, theme) }
                    ThemeCard(theme, used) {
                        // 自带主题的强调色就是在上面选的，再点一下不改回橙色
                        ThemeConfig.applyConfig(activity, if (used != null && isWatchTheme(used)) theme.copy(accentColor = used.accentColor) else theme)
                    }
                }
            }
        }
        item {
            ItemCard("更多主题设置", "手机版页面，可以跟随系统、导入主题", titleColor = WColors.dim) {
                activity.startActivity(Intent(activity, ConfigActivity::class.java).putExtra("configTag", ConfigTag.THEME_CONFIG))
            }
        }
    }
}

@Composable
private fun AccentDot(name: String, color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .then(if (selected) Modifier.border(2.dp, WColors.text, CircleShape) else Modifier)
            .padding(4.dp)
            .clip(CircleShape)
            .background(color)
            .clickable(onClick = onClick)
            .semantics { contentDescription = if (selected) "强调色$name，已选" else "强调色$name" },
    )
}

@Composable
private fun ThemeCard(theme: ThemeConfig.Config, current: ThemeConfig.Config?, onClick: () -> Unit) {
    val selected = current != null
    // 卡片直接用这个主题的颜色画，选之前就能看到效果；正在用的按现在的颜色画，强调色可能单独换过
    val shown = current ?: theme
    val palette = remember(shown) {
        runCatching { WatchPalette(opaque(shown.backgroundColor), opaque(shown.accentColor)) }.getOrNull()
    } ?: return
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) WColors.accent else WColors.track,
                RoundedCornerShape(20.dp),
            )
            .clip(RoundedCornerShape(20.dp))
            .background(palette.background)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (current != null && isWatchTheme(current)) themeLabel(current, emptyList()) else theme.themeName,
                color = palette.text,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (current != null && !isWatchTheme(current) && recolored(theme, current)) {
                Text("换过颜色，点一下还原", color = palette.dim, fontSize = 11.sp, lineHeight = 14.sp)
            }
        }
        if (selected) Text("使用中", Modifier.padding(horizontal = 6.dp), color = palette.accent, fontSize = 11.sp, maxLines = 1)
        Box(Modifier.size(16.dp).clip(CircleShape).background(palette.accent))
    }
}

/** 主题里的颜色都是 #RRGGBB 或 #AARRGGBB */
private fun opaque(color: String) = Color(color.removePrefix("#").takeLast(6).toLong(16) or 0xFF000000)
