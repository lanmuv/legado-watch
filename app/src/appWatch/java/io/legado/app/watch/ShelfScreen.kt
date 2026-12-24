package io.legado.app.watch

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.dao.BookShelfDisplay
import io.legado.app.data.entities.Book
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isLocal
import io.legado.app.model.CacheBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.ui.main.MainViewModel
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ShelfScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val main = pageViewModel<MainViewModel>()
    val books by remember {
        appDb.bookDao.flowShelfAll()
            .catch { AppLog.put("书架读取失败", it) }
            .flowOn(IO)
    }.collectAsStateWithLifecycle(null)

    LaunchedEffect(Unit) { main.postLoad() }

    fun open(bookUrl: String) {
        scope.launch {
            val book = withContext(IO) { appDb.bookDao.getBook(bookUrl) }
            if (book == null) activity.toastOnUi("找不到这本书") else activity.startActivityForBook(book)
        }
    }

    /** 把完整的书取出来再执行 */
    fun withBook(bookUrl: String, block: suspend (Book) -> Unit) {
        scope.launch {
            val book = withContext(IO) { appDb.bookDao.getBook(bookUrl) } ?: return@launch
            block(book)
        }
    }

    fun remove(bookUrl: String, deleteFile: Boolean) = withBook(bookUrl) { book ->
        withContext(IO) {
            book.delete()
            if (book.isLocal) LocalBook.deleteBook(book, deleteFile) else BookHelp.clearCache(book)
        }
        activity.toastOnUi("已移出书架")
    }

    fun menu(item: BookShelfDisplay) = overlays.menu(
        item.name,
        buildList {
            add(MenuEntry("书籍详情") { overlays.push { BookInfoScreen(item.name, item.author, item.bookUrl, it) } })
            if (!item.isLocal) {
                add(
                    MenuEntry("更新目录") {
                        withBook(item.bookUrl) { main.upToc(listOf(it), false) }
                        activity.toastOnUi("正在更新")
                    },
                )
                add(
                    MenuEntry("缓存后面 100 章") {
                        withBook(item.bookUrl) {
                            val last = it.totalChapterNum - 1
                            CacheBook.start(activity, it, it.durChapterIndex, minOf(it.durChapterIndex + 100, last))
                        }
                        activity.toastOnUi("开始缓存")
                    },
                )
            }
            add(
                MenuEntry("移出书架", danger = true) {
                    overlays.confirm("把《${item.name}》移出书架？阅读进度和缓存会一起删除。", "移出", danger = true) {
                        remove(item.bookUrl, false)
                    }
                },
            )
            if (item.isLocal) {
                add(
                    MenuEntry("移出并删除文件", danger = true) {
                        overlays.confirm("把《${item.name}》移出书架，并从手表上删除书籍文件？", "删除", danger = true) {
                            remove(item.bookUrl, true)
                        }
                    },
                )
            }
        },
    )

    val list = books
    // 列表按用户排序；最近读过的一本单独放在最上面
    val recent = remember(list) { list?.filter { it.durChapterTime > 0 && it.durChapterTitle != null }?.maxByOrNull { it.durChapterTime } }

    Page {
        item { PageTitle("书架") }
        if (recent != null) {
            item(key = "recent") {
                Card(
                    color = Color(0xFF3A2A1E),
                    onClick = { open(recent.bookUrl) },
                    onLongClick = { menu(recent) },
                ) { ShelfRow(recent, "继续阅读") }
            }
        }
        item(key = "actions") {
            ButtonRow {
                RoundButton(Icons.Rounded.Search, "搜索", size = 42.dp, label = "搜索") { overlays.push { SearchScreen() } }
                RoundButton(Icons.Rounded.Add, "导入", size = 42.dp, label = "导入") { overlays.push { ImportScreen() } }
                RoundButton(Icons.Rounded.Refresh, "更新", size = 42.dp, label = "更新") {
                    main.upAllBookToc()
                    activity.toastOnUi("正在更新目录")
                }
                RoundButton(Icons.Rounded.Settings, "设置", size = 42.dp, label = "设置") { overlays.push { SettingsScreen() } }
            }
        }
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> {
                item { Hint("书架还是空的") }
                item {
                    ItemCard("用手机或电脑传书、导入书源", "同一个 Wi-Fi 下扫码即可", icon = Icons.Rounded.Add) {
                        overlays.push { ImportScreen() }
                    }
                }
            }
            else -> list.filter { it.bookUrl != recent?.bookUrl }.forEach { book ->
                item(key = book.bookUrl) {
                    Card(
                        padding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                        onClick = { open(book.bookUrl) },
                        onLongClick = { menu(book) },
                    ) { ShelfRow(book, null) }
                }
            }
        }
    }
}

@Composable
private fun ShelfRow(book: BookShelfDisplay, tag: String?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Cover(book.getDisplayCover(), book.origin, 34.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (tag != null) Text(tag, color = WColors.accent, fontSize = 10.sp, lineHeight = 13.sp)
            Text(
                book.name,
                fontSize = 14.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = if (tag != null) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                book.durChapterTitle ?: book.author,
                color = WColors.dim,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val unread = book.getUnreadChapterNum()
        if (unread > 0) {
            Text(
                if (unread > 999) "999+" else "$unread",
                color = if (book.lastCheckCount > 0) WColors.accent else WColors.faint,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
