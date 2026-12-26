package io.legado.app.watch

import io.legado.app.ui.book.storage.StorageManageActivity
import io.legado.app.ui.download.DownloadManageActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.File
import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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

/** 每本书都要翻一遍缓存目录，只在进入、刷新时做 */
private fun loadCachedBooks(): List<CachedBook> = appDb.bookDao.all
    .filter { !it.isLocal && !it.isNotShelf }
    .map(::cachedBook)
    .sortedWith(CACHE_ORDER)

/** 只重新统计有任务的书和刚结束的书 */
private fun updateCachedBooks(books: List<CachedBook>): List<CachedBook> = books
    .map { if (it.pending == 0 && pendingChapters(it.book) == 0) it else cachedBook(appDb.bookDao.getBook(it.book.bookUrl) ?: it.book) }
    .sortedWith(CACHE_ORDER)

private val CACHE_ORDER = compareByDescending<CachedBook> { it.pending > 0 }.thenByDescending { it.book.durChapterTime }

private fun pendingChapters(book: Book): Int = CacheBook.cacheBookMap[book.bookUrl]?.let { it.waitCount + it.onDownloadCount } ?: 0

private fun cachedBook(book: Book): CachedBook {
    // 先看任务再看文件：中间下完的章节下一轮还会再统计一次
    val pending = pendingChapters(book)
    val (chapters, bytes) = measureCache(BookHelp.getCacheDir(book))
    return CachedBook(book, chapters.coerceAtMost(book.totalChapterNum), bytes, pending)
}

/** 章节数（只算最外层的正文文件）和总大小（包括图片等子目录），一次遍历得到 */
internal fun measureCache(dir: File): Pair<Int, Long> {
    var chapters = 0
    var bytes = 0L
    dir.walkTopDown().forEach { file ->
        if (!file.isFile) return@forEach
        bytes += file.length()
        if (file.name.endsWith(".nb") && file.parentFile == dir) chapters++
    }
    return chapters to bytes
}

private fun sizeText(bytes: Long) = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024f / 1024f)
    bytes > 0 -> "${bytes / 1024 + 1} KB"
    else -> "0"
}

/** 选缓存多少章；[from] 是开始的章节序号 */
internal fun Overlays.pickCacheRange(activity: Activity, book: Book, from: Int = book.durChapterIndex) {
    pick(
        "缓存",
        listOf(20 to "后面 20 章", 100 to "后面 100 章", Int.MAX_VALUE to "后面全部"),
        null,
    ) { count ->
        val end = cacheEnd(from, count, book.totalChapterNum)
        CacheBook.start(activity, book, from, end)
        activity.toastOnUi(
            when {
                book.totalChapterNum > 0 -> "开始缓存 ${end - from + 1} 章"
                count == Int.MAX_VALUE -> "读到目录后开始缓存后面全部章节"
                else -> "读到目录后开始缓存，最多 $count 章"
            },
        )
    }
}

/**
 * 从 [from] 起（含这一章）缓存 [count] 章时最后一章的序号。[total] 是总章数，还没读到目录时是 0，
 * 这时上限照给，由缓存服务读到目录后截断。负数表示一直到最后一章，只有选「全部」时才能给。
 */
internal fun cacheEnd(from: Int, count: Int, total: Int): Int = when {
    count == Int.MAX_VALUE -> if (total > 0) total - 1 else -1
    total > 0 -> minOf(from + count - 1, total - 1)
    else -> from + count - 1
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

    // 离开过这个应用，回来时重新统计
    LifecycleResumeEffect(Unit) { onPauseOrDispose { refresh++ } }
    var scanned by remember { mutableIntStateOf(-1) }
    // 有任务时每两秒更新有任务的书；没有任务就停下，不空耗电。任务是后台服务创建的，所以多等几轮
    LaunchedEffect(refresh, active) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (scanned != refresh) {
                list = withContext(IO) { loadCachedBooks() }
                scanned = refresh
            }
            var idle = 0
            while (idle < 4) {
                delay(2000)
                val old = list.orEmpty()
                val latest = withContext(IO) { updateCachedBooks(old) }
                if (latest != old) list = latest
                idle = if (latest.any { it.pending > 0 }) 0 else idle + 1
            }
        }
    }

    val running = list?.any { it.pending > 0 } == true
    // 熄屏后手表会断 Wi-Fi，缓存就停了
    KeepScreenOn(running)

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
                        titleColor = WColors.text,
                    ) { menu(item) }
                }
                item { ItemCard("下载任务", "进行中和失败的任务，手机版页面", titleColor = WColors.dim) { activity.open<DownloadManageActivity>() } }
                item { ItemCard("存储空间", "看什么占地方，手机版页面", titleColor = WColors.dim) { activity.open<StorageManageActivity>() } }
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
