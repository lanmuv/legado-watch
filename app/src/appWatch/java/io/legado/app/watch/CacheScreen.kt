package io.legado.app.watch

import android.app.Activity
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isNotShelf
import io.legado.app.model.CacheBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class CachedBook(
    val book: Book,
    val cached: Int,
    val bytes: Long,
    /** 还在排队和下载的章数，0 表示没有任务 */
    val pending: Int,
) {
    val total get() = book.totalChapterNum
}

private fun loadCachedBooks(): List<CachedBook> = appDb.bookDao.all
    .filter { !it.isLocal && !it.isNotShelf }
    .map { book ->
        val files = BookHelp.getCacheDir(book).takeIf { it.isDirectory }
        val chapters = files?.listFiles { file -> file.isFile && file.name.endsWith(".nb") }?.size ?: 0
        val task = CacheBook.cacheBookMap[book.bookUrl]
        CachedBook(
            book,
            chapters.coerceAtMost(book.totalChapterNum),
            files?.walkTopDown()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L,
            if (task == null) 0 else task.waitCount + task.onDownloadCount,
        )
    }
    .sortedWith(compareByDescending<CachedBook> { it.pending > 0 }.thenByDescending { it.book.durChapterTime })

private fun sizeText(bytes: Long) = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024f / 1024f)
    bytes > 0 -> "${bytes / 1024 + 1} KB"
    else -> "0"
}

/** 选缓存多少章；[from] 是开始的章节序号 */
internal fun Overlays.pickCacheRange(activity: Activity, book: Book, from: Int = book.durChapterIndex) {
    val last = book.totalChapterNum - 1
    pick(
        "缓存",
        listOf(20 to "后面 20 章", 100 to "后面 100 章", Int.MAX_VALUE to "后面全部"),
        null,
    ) { count ->
        val end = if (count == Int.MAX_VALUE) last else minOf(from + count, last)
        CacheBook.start(activity, book, from, end)
        activity.toastOnUi("开始缓存 ${end - from + 1} 章")
    }
}

@Composable
internal fun CacheScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<CachedBook>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val active = LocalPageActive.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    // 有任务时每两秒刷新一次；没有任务就停下，不空耗电。任务是后台服务创建的，所以多等几轮
    LaunchedEffect(refresh, active) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var idle = 0
            while (idle < 4) {
                val latest = withContext(IO) { loadCachedBooks() }
                list = latest
                idle = if (latest.any { it.pending > 0 }) 0 else idle + 1
                delay(2000)
            }
        }
    }

    val running = list?.any { it.pending > 0 } == true
    // 熄屏后手表会断 Wi-Fi，缓存就停了
    DisposableEffect(running) {
        if (running) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    fun clear(books: List<CachedBook>) = scope.launch {
        withContext(IO) {
            books.forEach {
                if (it.pending > 0) CacheBook.remove(activity, it.book.bookUrl)
                BookHelp.clearCache(it.book)
            }
        }
        activity.toastOnUi("已清除")
        refresh++
    }

    fun menu(item: CachedBook) = overlays.menu(
        item.book.name,
        buildList {
            if (item.pending > 0) {
                add(
                    MenuEntry("停止缓存") {
                        CacheBook.remove(activity, item.book.bookUrl)
                        refresh++
                    },
                )
            } else {
                add(MenuEntry("从正在读的位置缓存") { overlays.pickCacheRange(activity, item.book) })
                add(MenuEntry("从头缓存整本") {
                    CacheBook.start(activity, item.book, 0, item.total - 1)
                    activity.toastOnUi("开始缓存")
                    refresh++
                })
            }
            if (item.cached > 0) {
                add(
                    MenuEntry("清除缓存", danger = true) {
                        overlays.confirm("清除《${item.book.name}》的缓存？没网时就看不了了。", "清除", danger = true) { clear(listOf(item)) }
                    },
                )
            }
        },
    )

    Page("离线缓存") {
        val books = list
        when {
            books == null -> item { Hint("读取中…") }
            books.isEmpty() -> item { Hint("书架上没有网络书籍，本地书不需要缓存") }
            else -> {
                item {
                    val bytes = books.sumOf { it.bytes }
                    Hint(if (running) "正在缓存，请保持这个页面亮屏" else "共占用 ${sizeText(bytes)}", if (running) WColors.accent else WColors.dim)
                }
                if (running) item { ItemCard("全部停止", titleColor = WColors.error) {
                    CacheBook.stop(activity)
                    refresh++
                } }
                items(books, key = { it.book.bookUrl }) { item ->
                    ItemCard(
                        item.book.name,
                        if (item.pending > 0) "剩 ${item.pending} 章，已存 ${item.cached}" else "已存 ${item.cached} / ${item.total} 章",
                        trailing = if (item.pending > 0) "缓存中" else sizeText(item.bytes).takeIf { item.cached > 0 },
                        titleColor = Color.White,
                    ) { menu(item) }
                }
                if (books.any { it.bytes > 0 }) {
                    item {
                        ItemCard("清除所有书的缓存", titleColor = WColors.error) {
                            overlays.confirm("清除所有书的缓存？没网时就看不了网络书了，需要重新下载。", "清除", danger = true) { clear(books) }
                        }
                    }
                }
            }
        }
    }
}
