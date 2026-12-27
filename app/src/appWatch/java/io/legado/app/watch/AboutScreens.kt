package io.legado.app.watch

import android.app.Activity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.BuildConfig
import io.legado.app.ui.about.AboutActivity
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext

@Composable
internal fun AboutScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    Page("关于") {
        item { Hint("腕上阅读 ${BuildConfig.VERSION_NAME}", WColors.text) }
        item { Hint("圆屏手表上的 Legado Max\n应用本身不提供书籍内容，内容都来自你导入的书源和文件") }
        item { ItemCard("检查更新") { overlays.push { UpdateScreen() } } }
        item { ItemCard("项目主页", "说明、更新记录、反馈问题") { overlays.push { LinkScreen("项目主页", PROJECT_URL) } } }
        item { ItemCard("Legado Max", "基于这个项目，感谢原作者") { overlays.push { LinkScreen("Legado Max", UPSTREAM_URL) } } }
        item { ItemCard("Legado Max 更新日志") { overlays.push { AssetScreen("更新日志", "web/help/md/updateLog.md") } } }
        item { ItemCard("运行日志", "出问题时看这里") { overlays.push { LogScreen() } } }
        item { SectionTitle("条款") }
        item { ItemCard("开源许可", "GPL-3.0") { overlays.push { AssetScreen("开源许可", "LICENSE.md") } } }
        item { ItemCard("免责声明") { overlays.push { AssetScreen("免责声明", "disclaimer.md") } } }
        item { ItemCard("隐私政策") { overlays.push { AssetScreen("隐私政策", "privacyPolicy.md") } } }
        item { ItemCard("手机版关于页", "崩溃日志、保存日志", titleColor = WColors.dim) { activity.open<AboutActivity>() } }
    }
}

private const val PROJECT_URL = "https://github.com/lanmuv/legado-watch"
private const val UPSTREAM_URL = "https://github.com/Suml-1/Legado_Max"

@Composable
private fun LinkScreen(title: String, url: String) = Page(title) {
    item { QrCode(url) }
    item { Hint("用手机扫码打开") }
    item { Hint(url) }
}

/** 应用自带的说明文件 */
@Composable
private fun AssetScreen(title: String, path: String) {
    val context = LocalContext.current
    val parts by produceState<List<String>?>(null, path) {
        value = withContext(IO) {
            runCatching { textParts(context.assets.open(path).bufferedReader().use { it.readText() }) }.getOrDefault(emptyList())
        }
    }
    Page(title) {
        val shown = parts
        when {
            shown == null -> item { Hint("正在打开…") }
            shown.isEmpty() -> item { Hint("打不开这份说明") }
            else -> items(shown) { part ->
                Text(part, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp))
            }
        }
    }
}

/** 按段拆开并去掉标记。一整块长文字会被当成一个条目，超出屏幕后没法正常滚动；更新日志很长，只取开头 */
internal fun textParts(markdown: String, limit: Int = 300): List<String> = markdown.lineSequence()
    .map { line ->
        line.trim()
            .replace(Regex("^(#+|[-*+]|>)\\s+"), "")
            .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
            .replace("**", "")
            .replace("`", "")
    }
    .filter { line -> line.any(Char::isLetterOrDigit) }
    .flatMap { it.chunked(300) }
    .take(limit)
    .toList()
