package io.legado.app.watch

import kotlinx.coroutines.delay
import io.legado.app.service.WebService
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.State
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.foundation.layout.BoxWithConstraints
import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isLocal
import io.legado.app.model.localBook.LocalBook
import io.legado.app.ui.main.MainViewModel
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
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

    val view = remember { ShelfView(activity) }
    val groups by remember { appDb.bookGroupDao.show }.watchAsState(emptyList())
    // 选中的分组可能已经删掉或清空，那就显示全部
    val group = groups.firstOrNull { it.groupId == view.group }?.groupId ?: BookGroup.IdAll
    val groupBooks by remember(group) {
        if (group == BookGroup.IdAll) flowOf(null) else appDb.bookDao.flowShelfByGroup(group).flowOn(IO)
    }.collectAsStateWithLifecycle(null)
    val updating by main.onUpBooksLiveData.watchAsState(0)
    val aloud by rememberAloudState()
    val sharing by rememberSharing()
    val knowsLongPress = remember(overlays.isEmpty) { WatchPrefs.knowsLongPress(activity) }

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
        item.name.also { WatchPrefs.setKnowsLongPress(activity) },
        buildList {
            add(MenuEntry("书籍详情") { overlays.push { BookInfoScreen(item.name, item.author, item.bookUrl, it) } })
            if (!item.isLocal) {
                add(
                    MenuEntry("更新目录") {
                        withBook(item.bookUrl) { main.upToc(listOf(it), false) }
                        activity.toastOnUi("正在更新")
                    },
                )
                add(MenuEntry("缓存章节") { withBook(item.bookUrl) { overlays.pickCacheRange(activity, it) } })
            }
            add(MenuEntry("分组") { overlays.push { BookGroupScreen(item.bookUrl, item.name) } })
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
    val filtered = view.keyword.isNotEmpty() || group != BookGroup.IdAll
    // 最近读过的一本单独放在最上面；正在查找或只看某个分组时不放
    val recent = remember(list, filtered) {
        list?.takeUnless { filtered }?.filter { it.durChapterTime > 0 && it.durChapterTitle != null }?.maxByOrNull { it.durChapterTime }
    }
    val shown = remember(list, groupBooks, group, view.sort, view.keyword, recent) {
        val source = if (group == BookGroup.IdAll) list else groupBooks
        source?.matching(view.keyword)?.let(view.sort::apply)?.filter { it.bookUrl != recent?.bookUrl }
    }

    Page {
        item { PageTitle("书架") }
        if (aloud.running) {
            item(key = "aloud") {
                ItemCard(if (aloud.playing) "正在朗读" else "朗读已暂停", aloud.book, icon = Icons.Rounded.Headphones, titleColor = WColors.accent) {
                    overlays.push { AloudControlScreen(it) }
                }
            }
        }
        if (sharing) {
            item(key = "sharing") {
                ItemCard("网页传书开着", "点这里看地址或停止", icon = Icons.Rounded.Wifi, titleColor = WColors.accent) {
                    overlays.push { WebServiceScreen() }
                }
            }
        }
        if (recent != null) {
            item(key = "recent") {
                Card(
                    color = WColors.highlight,
                    onClick = { open(recent.bookUrl) },
                    onLongClick = { menu(recent) },
                ) { ShelfRow(recent, if (recent.durChapterIndex > 0 || recent.durChapterPos > 0) "继续阅读" else "开始阅读") }
            }
        }
        if (list?.isEmpty() == true) {
            item(key = "empty") { Hint("书架还是空的") }
            item(key = "import") {
                ItemCard("用手机或电脑传书、导入书源", "同一个 Wi-Fi 下扫码即可", icon = Icons.Rounded.Add, titleColor = WColors.accent) {
                    overlays.push { ImportScreen() }
                }
            }
        }
        item(key = "actions") {
            fun update() {
                main.upAllBookToc()
                activity.toastOnUi("正在更新目录")
            }
            BoxWithConstraints {
                val hasBooks = !list.isNullOrEmpty()
                // 小表盘放不下四个，少用的收进「更多」；没有书时不用更新
                val narrow = hasBooks && maxWidth < 198.dp
                ButtonRow {
                    RoundButton(Icons.Rounded.Search, "搜索", size = 42.dp, label = "搜索") { overlays.push { SearchScreen() } }
                    RoundButton(Icons.Rounded.Add, "导入", size = 42.dp, label = "导入") { overlays.push { ImportScreen() } }
                    if (hasBooks && !narrow) RoundButton(Icons.Rounded.Refresh, "更新", size = 42.dp, label = "更新", onClick = ::update)
                    if (narrow) {
                        RoundButton(Icons.Rounded.MoreHoriz, "更多", size = 42.dp, label = "更多") {
                            overlays.menu(null, listOf(MenuEntry("设置") { overlays.push { SettingsScreen() } }, MenuEntry("更新全部目录", action = ::update)))
                        }
                    } else {
                        RoundButton(Icons.Rounded.Settings, "设置", size = 42.dp, label = "设置") { overlays.push { SettingsScreen() } }
                    }
                }
            }
        }
        if (updating > 0) item(key = "updating") { Hint("正在更新目录，还剩 $updating 本", WColors.accent) }
        if (!list.isNullOrEmpty()) {
            item(key = "view") {
                val groupName = groups.firstOrNull { it.groupId == group }?.groupName ?: "全部"
                Card(
                    padding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                    onClick = { overlays.push { ShelfViewScreen(view, it) } },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (view.keyword.isEmpty()) "$groupName · ${view.sort.label}" else "查找：${view.keyword}",
                            color = WColors.dim,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.Rounded.Tune, "整理书架", Modifier.size(16.dp), tint = WColors.accent)
                    }
                }
            }
            if (view.keyword.isNotEmpty()) item(key = "clear") { ItemCard("清除查找", titleColor = WColors.accent) { view.keyword = "" } }
        }
        when {
            list == null || shown == null -> item { Hint("读取中…") }
            list.isEmpty() -> Unit
            shown.isEmpty() && filtered -> item { Hint(if (view.keyword.isEmpty()) "这个分组里没有书" else "书架里没有找到") }
            else -> shown.forEach { book ->
                item(key = book.bookUrl) {
                    Card(
                        padding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                        onClick = { open(book.bookUrl) },
                        onLongClick = { menu(book) },
                    ) { ShelfRow(book, null) }
                }
            }
        }
        if (!list.isNullOrEmpty() && !knowsLongPress) item(key = "tip") { Hint("长按一本书可以缓存、分组或移出") }
    }
}

/** 网页传书的服务是不是开着。离开那一页它还在运行，要能看见 */
@Composable
private fun rememberSharing(): State<Boolean> {
    val state = remember { mutableStateOf(WebService.isRun) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalPageActive.current
    LaunchedEffect(lifecycle, active) {
        if (active) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                state.value = WebService.isRun
                delay(1000)
            }
        }
    }
    return state
}

/** [tag] 不为空时是突出显示的那张卡片，底色不同，小字的颜色也要跟着换 */
@Composable
private fun ShelfRow(book: BookShelfDisplay, tag: String?) {
    val accent = if (tag != null) WColors.accentOnHighlight else WColors.accent
    val dim = if (tag != null) WColors.dimOnHighlight else WColors.dim
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Cover(book.getDisplayCover(), book.origin, 34.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (tag != null) Text(tag, color = accent, fontSize = 10.sp, lineHeight = 13.sp)
            Text(
                book.name,
                fontSize = 14.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = if (tag != null) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row {
                Text(
                    book.durChapterTitle ?: book.author,
                    color = dim,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val unread = book.getUnreadChapterNum()
                if (unread > 0) {
                    Text(
                        "未读 ${if (unread > 999) "999+" else "$unread"} 章",
                        color = if (book.lastCheckCount > 0) accent else dim,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}
