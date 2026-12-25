package io.legado.app.watch

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.Bookmark
import io.legado.app.data.entities.SearchBook
import io.legado.app.help.book.addType
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isNotShelf
import io.legado.app.ui.book.info.BookInfoViewModel
import io.legado.app.ui.book.search.SearchViewModel
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- 搜索 ----------

@Composable
fun SearchScreen() {
    val overlays = LocalOverlays.current
    val vm = pageViewModel<SearchViewModel>()
    val results by vm.searchBookLiveData.watchAsState(emptyList())
    val searching by vm.isSearchLiveData.watchAsState(false)
    val records by vm.sourceRecordsLiveData.watchAsState(emptyList())
    val history by remember { appDb.searchKeywordDao.flowByTime() }.collectAsStateWithLifecycle(emptyList())
    val sourceCount by remember { appDb.bookSourceDao.flowEnabled() }.collectAsStateWithLifecycle(null)
    var key by remember { mutableStateOf("") }

    fun search(text: String) {
        val word = text.trim()
        if (word.isEmpty()) return
        key = word
        vm.saveSearchKey(word)
        vm.search(word)
    }

    Page("搜索") {
        item {
            ItemCard(key.ifEmpty { "书名或作者" }, icon = Icons.Rounded.Search, titleColor = if (key.isEmpty()) WColors.dim else Color.White) {
                overlays.input(TextRequest("搜索", key, hint = "书名或作者", onDone = ::search))
            }
        }
        if (sourceCount?.isEmpty() == true) {
            item { Hint("还没有可用的书源，搜不到书", WColors.error) }
            item { ItemCard("去导入书源") { overlays.push { ImportScreen() } } }
        }
        if (key.isEmpty()) {
            if (history.isNotEmpty()) {
                item { SectionTitle("最近搜索") }
                items(history.take(15), key = { it.word }) { word ->
                    ItemCard(word.word, onLongClick = { vm.deleteHistory(word) }) { search(word.word) }
                }
                item { ItemCard("清空搜索记录", titleColor = WColors.dim) { vm.clearHistory() } }
            }
        } else {
            item {
                val done = records.size
                Hint(
                    when {
                        searching -> "已找到 ${results.size} 本" + if (done > 0) "（$done 个书源）" else ""
                        results.isEmpty() -> "没有找到"
                        else -> "共 ${results.size} 本"
                    },
                )
            }
            if (searching) item { ItemCard("停止搜索", titleColor = WColors.accent) { vm.stop() } }
            items(results, key = { it.bookUrl }) { book ->
                SearchRow(book, vm.isInBookShelf(book)) {
                    overlays.push { BookInfoScreen(book.name, book.author, book.bookUrl, it) }
                }
            }
            if (!searching && results.isNotEmpty() && vm.hasMore) {
                item { ItemCard("加载更多", titleColor = WColors.accent) { vm.search("") } }
            }
        }
    }
}

/** 搜索结果和发现列表共用的一行 */
@Composable
internal fun SearchRow(book: SearchBook, inShelf: Boolean, onClick: () -> Unit) {
    Card(padding = PaddingValues(horizontal = 12.dp, vertical = 9.dp), onClick = onClick) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Cover(book.coverUrl, book.origin, 34.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(book.name, fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull("已在书架".takeIf { inShelf }, book.author.takeIf { it.isNotBlank() }, book.originName).joinToString(" · "),
                    color = WColors.dim,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ---------- 详情 ----------

@Composable
fun BookInfoScreen(name: String, author: String, bookUrl: String, close: () -> Unit) {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val vm = pageViewModel<BookInfoViewModel>()
    val book by vm.bookData.watchAsState(null)
    val chapters by vm.chapterListData.watchAsState(null)
    var inShelf by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.initData(
            Intent().putExtra("name", name).putExtra("author", author).putExtra("bookUrl", bookUrl),
        )
    }
    LaunchedEffect(book) { inShelf = vm.inBookshelf }
    val source by produceState<BookSource?>(null, book?.origin) {
        val origin = book?.origin
        value = if (origin == null) null else withContext(IO) { appDb.bookSourceDao.getBookSource(origin) }
    }
    // 从阅读页返回：可能已在那里加入书架，进度也变了
    LifecycleResumeEffect(Unit) {
        scope.launch {
            val stored = withContext(IO) { appDb.bookDao.getBook(name, author) }
            if (stored != null && book != null) {
                vm.inBookshelf = !stored.isNotShelf
                inShelf = vm.inBookshelf
            }
        }
        onPauseOrDispose { }
    }

    fun open(book: Book, chapterChanged: Boolean) = activity.startActivityForBook(book) {
        // 详情页要留在返回栈里
        flags = flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
        putExtra("inBookshelf", vm.inBookshelf)
        putExtra("chapterChanged", chapterChanged)
    }

    /** 与手机版一致：不在书架的书先以「未上架」身份入库，阅读页退出时再问要不要加入 */
    fun prepare(block: (Book) -> Unit) {
        val current = vm.getBook() ?: return
        if (vm.inBookshelf) {
            vm.saveBook(current) { block(current) }
        } else {
            current.addType(BookType.notShelf)
            vm.saveBook(current) { vm.saveChapterList { block(current) } }
        }
    }

    fun read(index: Int?) = prepare { current ->
        if (index == null) {
            open(current, false)
        } else {
            scope.launch {
                withContext(IO) {
                    current.durChapterIndex = index
                    current.durChapterPos = 0
                    current.durChapterTitle = chapters?.getOrNull(index)?.title
                    appDb.bookDao.update(current)
                }
                open(current, true)
            }
        }
    }

    Page {
        val current = book
        if (current == null) {
            item { PageTitle(name) }
            item { Hint("加载中…") }
            return@Page
        }
        item { Cover(current.getDisplayCover(), current.origin, 66.dp) }
        item { PageTitle(current.name) }
        item { Hint(listOf(current.author, current.originName).filter { it.isNotBlank() }.joinToString(" · ")) }
        item {
            val loaded = chapters != null
            ActionButton(
                when {
                    !loaded -> "正在加载目录…"
                    chapters.isNullOrEmpty() -> "没有目录"
                    current.durChapterIndex > 0 || current.durChapterPos > 0 -> "继续阅读"
                    else -> "开始阅读"
                },
                enabled = !chapters.isNullOrEmpty(),
            ) { read(null) }
        }
        if (!inShelf) {
            item {
                ItemCard("加入书架") {
                    vm.addToBookshelf({
                        inShelf = true
                        activity.toastOnUi("已加入书架")
                    })
                }
            }
        }
        item {
            ItemCard("目录", chapters?.lastOrNull()?.title, icon = Icons.AutoMirrored.Rounded.List, trailing = chapters?.size?.toString()) {
                val list = chapters ?: return@ItemCard
                overlays.push { closeToc ->
                    ChapterList(list, current.durChapterIndex) {
                        closeToc()
                        read(it)
                    }
                }
            }
        }
        val intro = current.getDisplayIntro()?.let { htmlToText(it) }
        if (!intro.isNullOrBlank()) {
            item {
                Card(onClick = { expanded = !expanded }) {
                    Text(intro, color = WColors.dim, fontSize = 12.sp, lineHeight = 17.sp, maxLines = if (expanded) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (!current.isLocal) {
            item { ItemCard("刷新") { vm.refreshBook(current) } }
            item {
                ItemCard("换源", current.originName) {
                    overlays.push { closeSources ->
                        ChangeSourceScreen(current, closeSources) { newSource, newBook, toc -> vm.changeTo(newSource, newBook, toc) }
                    }
                }
            }
            if (source?.loginUrl?.isNotBlank() == true) {
                item { ItemCard("书源登录 / 设置") { openLogin(activity, "bookSource", current.origin) } }
            }
            if (source?.usesBookVariable() == true) {
                item {
                    ItemCard("书籍变量", "听书音色等，按书源的说明填") {
                        overlays.input(
                            TextRequest("书籍变量", current.getCustomVariable(), hint = "留空恢复默认") {
                                current.putCustomVariable(it.trim().ifEmpty { null })
                                if (vm.inBookshelf) vm.saveBook(current)
                            },
                        )
                    }
                }
            }
        }
        if (inShelf) {
            item {
                ItemCard("移出书架", titleColor = WColors.error) {
                    overlays.confirm("把《${current.name}》移出书架？阅读进度和缓存会一起删除。", "移出", danger = true) {
                        vm.delBook {
                            activity.toastOnUi("已移出书架")
                            close()
                        }
                    }
                }
            }
        }
    }
}

/** 正文规则读「书籍变量」的书源才显示这一项 */
private fun BookSource.usesBookVariable(): Boolean =
    listOfNotNull(ruleContent?.content, ruleContent?.subContent).any { BOOK_VARIABLE in it }

private val BOOK_VARIABLE = Regex("getVariable\\(\\s*['\"]custom")

/** 简介里的按钮要靠网页打开，这里只留文字 */
private val HTML_BUTTON = Regex("<button.*?</button>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

private fun htmlToText(html: String): String = if ('<' in html) {
    androidx.core.text.HtmlCompat.fromHtml(html.replace(HTML_BUTTON, ""), androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
} else {
    html.trim()
}

// ---------- 目录 ----------

@Composable
fun TocScreen(bookUrl: String, current: Int, onPick: (Int) -> Unit) {
    val chapters by produceState<List<BookChapter>?>(null) {
        value = withContext(IO) { appDb.bookChapterDao.getChapterList(bookUrl) }
    }
    val list = chapters
    if (list == null) {
        Page("目录") { item { Hint("读取中…") } }
    } else {
        ChapterList(list, current, onPick)
    }
}

@Composable
fun ChapterList(chapters: List<BookChapter>, current: Int, onPick: (Int) -> Unit) {
    val overlays = LocalOverlays.current
    var reversed by remember { mutableStateOf(false) }
    val shown = remember(chapters, reversed) { if (reversed) chapters.asReversed() else chapters }
    val curPosition = chapters.indexOfFirst { it.index == current }.coerceAtLeast(0)
    // 列表前面有标题和工具行两项；打开时当前章节在屏幕中间
    val state = rememberScalingLazyListState(initialCenterItemIndex = curPosition + HEADER_ITEMS)
    val scope = rememberCoroutineScope()

    Page("目录 · ${chapters.size} 章", state) {
        item {
            ItemCard("跳转 / 排序", trailing = if (reversed) "倒序" else "正序") {
                overlays.menu(
                    "目录",
                    listOf(
                        MenuEntry("输入章节序号") {
                            overlays.input(
                                TextRequest("第几章", ascii = true, hint = "1 - ${chapters.size}") { text ->
                                    val number = text.trim().toIntOrNull()?.coerceIn(1, chapters.size) ?: return@TextRequest
                                    val position = if (reversed) chapters.size - number else number - 1
                                    scope.launch { state.scrollToItem(position + HEADER_ITEMS) }
                                },
                            )
                        },
                        MenuEntry("回到顶部") { scope.launch { state.scrollToItem(0) } },
                        MenuEntry("跳到底部") { scope.launch { state.scrollToItem(chapters.size - 1 + HEADER_ITEMS) } },
                        MenuEntry(if (reversed) "改为正序" else "改为倒序") {
                            reversed = !reversed
                            scope.launch { state.scrollToItem(0) }
                        },
                    ),
                )
            }
        }
        items(shown, key = { it.index }) { chapter ->
            if (chapter.isVolume) {
                SectionTitle(chapter.title)
            } else {
                ItemCard(chapter.title, selected = chapter.index == current, titleColor = if (chapter.index == current) WColors.accent else Color.White) {
                    onPick(chapter.index)
                }
            }
        }
    }
}

private const val HEADER_ITEMS = 2

// ---------- 书签 ----------

@Composable
fun BookmarkScreen(name: String, author: String, onPick: (Bookmark) -> Unit) {
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val marks by remember { appDb.bookmarkDao.flowByBook(name, author) }.collectAsStateWithLifecycle(null)
    Page("书签") {
        val list = marks
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> item { Hint("还没有书签") }
            else -> {
                items(list, key = { it.time }) { mark ->
                    ItemCard(mark.chapterName, mark.bookText.take(60), onLongClick = {
                        overlays.confirm("删除这个书签？", "删除", danger = true) {
                            scope.launch(IO) { appDb.bookmarkDao.delete(mark) }
                        }
                    }) { onPick(mark) }
                }
                item { Hint("长按可删除") }
            }
        }
    }
}
