package io.legado.app.watch

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.constant.AppLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun LogScreen() {
    val overlays = LocalOverlays.current
    var fromSource by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf(AppLog.logs) }
    val time = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    fun reload() {
        logs = if (fromSource) AppLog.sourceLogs else AppLog.logs
    }

    Page("运行日志") {
        item {
            ItemCard(if (fromSource) "书源日志" else "应用日志", "点这里切换", trailing = "${logs.size} 条") {
                fromSource = !fromSource
                reload()
            }
        }
        if (logs.isEmpty()) item { Hint("没有日志") }
        items(logs) { (at, message, error) ->
            ItemCard(message.take(80), time.format(Date(at)), titleColor = if (error != null) WColors.error else androidx.compose.ui.graphics.Color.White) {
                overlays.push { LogDetail(message, error) }
            }
        }
        if (logs.isNotEmpty()) {
            item {
                ItemCard("清空日志", titleColor = WColors.dim) {
                    AppLog.clear()
                    reload()
                }
            }
        }
    }
}

@Composable
private fun LogDetail(message: String, error: Throwable?) {
    // 按段拆开：一整块长文字会被当成一个条目，超出屏幕后没法正常滚动
    val parts = remember(message, error) {
        listOfNotNull(message, error?.stackTraceToString()).joinToString("\n\n").take(6000).chunked(300)
    }
    Page("日志内容") {
        items(parts) { part ->
            Text(part, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp))
        }
    }
}
