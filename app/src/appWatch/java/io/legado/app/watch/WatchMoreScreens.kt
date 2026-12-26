package io.legado.app.watch

import io.legado.app.utils.showDialogFragment
import io.legado.app.ui.widget.dialog.PhotoDialog
import io.legado.app.ui.main.explore.compose.exploreUseWebPage
import io.legado.app.ui.main.explore.compose.HTML_KIND_USE_WEB
import io.legado.app.ui.main.explore.compose.ExploreHtmlContent
import androidx.compose.runtime.produceState
import java.io.File
import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.data.entities.RssSource
import io.legado.app.data.entities.SearchBook
import io.legado.app.data.entities.rule.ExploreKind
import io.legado.app.help.AppWebDav
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.Backup
import io.legado.app.help.storage.Restore
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.storage.RestorePolicy
import io.legado.app.help.storage.BackupResult
import io.legado.app.model.ReadAloud
import io.legado.app.ui.about.AboutActivity
import io.legado.app.ui.autoTask.AutoTaskActivity
import io.legado.app.ui.book.cache.CacheActivity
import io.legado.app.ui.book.explore.ExploreShowViewModel
import io.legado.app.ui.book.import.remote.RemoteBookActivity
import io.legado.app.ui.book.manage.BookshelfManageActivity
import io.legado.app.ui.book.source.manage.BookSourceActivity
import io.legado.app.ui.book.storage.StorageManageActivity
import io.legado.app.ui.book.toc.rule.TxtTocRuleActivity
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.ConfigViewModel
import io.legado.app.ui.dict.rule.DictRuleActivity
import io.legado.app.ui.download.DownloadManageActivity
import io.legado.app.ui.file.FileManageActivity
import io.legado.app.ui.main.MainActivity
import io.legado.app.ui.main.explore.compose.ExploreKindsController
import io.legado.app.ui.main.explore.compose.ExploreKindsState
import io.legado.app.ui.main.explore.compose.charsOrDefault
import io.legado.app.ui.main.explore.compose.rememberKindName
import io.legado.app.ui.main.explore.compose.staticTitle
import io.legado.app.ui.main.rss.RssViewModel
import io.legado.app.ui.replace.ReplaceRuleActivity
import io.legado.app.ui.replace.edit.ReplaceEditActivity
import io.legado.app.ui.rss.read.ReadRssActivity
import io.legado.app.ui.rss.source.manage.RssSourceActivity
import io.legado.app.ui.source.recycle.SourceRecycleBinActivity
import io.legado.app.utils.getPrefString
import io.legado.app.utils.openUrl
import io.legado.app.utils.putPrefString
import io.legado.app.utils.startActivityForBook
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- 发现 ----------

private data class NamedSource(val url: String, val name: String, val group: String?)

@Composable
internal fun ExploreScreen() {
    val overlays = LocalOverlays.current
    val sources by remember {
        appDb.bookSourceDao.flowExplore()
            .map { list -> list.map { NamedSource(it.bookSourceUrl, it.bookSourceName, it.bookSourceGroup) } }
            .flowOn(IO)
    }.collectAsStateWithLifecycle(null)
    Page("发现") {
        val list = sources
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> {
                item { Hint("没有带发现功能的书源") }
                item { ItemCard("书源管理") { overlays.push { SourcesScreen() } } }
            }
            else -> items(list, key = { it.url }) { source ->
                ItemCard(source.name, source.group) { overlays.push { ExploreKindsScreen(source.url, source.name) } }
            }
        }
    }
}

/** 某个书源的分类。分类由书源脚本生成，求值和筛选状态沿用手机版的控制器 */
@Composable
internal fun ExploreKindsScreen(sourceUrl: String, sourceName: String) {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val controller = remember { ExploreKindsController(activity, scope) }
    val state = remember { ExploreKindsState() }
    val tick = controller.refreshTick(sourceUrl)
    val memory = remember { ExploreMemory(activity, sourceUrl) }
    LaunchedEffect(tick) {
        // 在登录页或设置页改过书源设置时，缓存的分类已经过时，要重新生成
        state.load(controller, sourceUrl, if (memory.outdated()) -1 else tick)
        memory.changedDefaults(state.kinds).forEach { (title, value) -> controller.setInfoMapValue(sourceUrl, title, value) }
        memory.remember()
    }
    LifecycleResumeEffect(Unit) {
        val check = scope.launch { if (!state.loading && state.kinds.isNotEmpty() && memory.outdated()) controller.requestRefresh(sourceUrl) }
        onPauseOrDispose { check.cancel() }
    }
    DisposableEffect(Unit) { onDispose { controller.saveInfoMaps() } }

    fun open(title: String, url: String) = overlays.push { ExploreBooksScreen(sourceUrl, title, url) }

    /** 当前选中项：没选过时写入默认值，书源脚本会读它 */
    fun selected(kind: ExploreKind): String {
        controller.infoMapVersion(sourceUrl)
        val map = controller.infoMap(sourceUrl)
        val saved = map[kind.title]
        if (!saved.isNullOrEmpty()) return saved
        return (kind.default ?: kind.charsOrDefault().first()).also { map[kind.title] = it }
    }

    fun change(kind: ExploreKind, value: String) {
        controller.setInfoMapValue(sourceUrl, kind.title, value)
        kind.action?.takeIf { it.isNotBlank() }?.let { controller.evalAction(sourceUrl, it, kind.title) }
    }

    Page(sourceName) {
        val rows = groupKinds(state.kinds)
        when {
            state.kinds.isEmpty() && state.loading -> item { Hint("正在加载分类…") }
            state.kinds.isEmpty() -> item { Hint("没有取到分类") }
            else -> rows.forEach { row ->
                item {
                    if (row.size == 2) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { kind ->
                                val title = kind.staticTitle().text
                                Box(Modifier.weight(1f)) { ItemCard(title) { open(title, kind.url.orEmpty()) } }
                            }
                        }
                        return@item
                    }
                    val kind = row[0]
                    val name by rememberKindName(sourceUrl, kind, controller)
                    when (kind.type) {
                        ExploreKind.Type.url -> when {
                            kind.title.startsWith("ERROR:") -> Hint(name, WColors.error)
                            kind.url.isNullOrBlank() -> SectionTitle(name)
                            else -> ItemCard(name) { open(name, kind.url) }
                        }
                        ExploreKind.Type.button -> ItemCard(name, titleColor = WColors.accent) {
                            kind.action?.takeIf { it.isNotBlank() }?.let { controller.evalAction(sourceUrl, it, kind.title) }
                        }
                        ExploreKind.Type.toggle -> ItemCard(name, trailing = selected(kind)) {
                            val chars = kind.charsOrDefault()
                            change(kind, chars[(chars.indexOf(selected(kind)) + 1) % chars.size])
                        }
                        ExploreKind.Type.select -> {
                            // 线路是网址，放在右侧会被截断
                            val value = selected(kind)
                            val short = value.length <= 8
                            ItemCard(name, value.takeUnless { short }, trailing = value.takeIf { short }) {
                                overlays.pick(name, kind.charsOrDefault().map { it to it }, value) { change(kind, it) }
                            }
                        }
                        ExploreKind.Type.text -> {
                            controller.infoMapVersion(sourceUrl)
                            val text = controller.infoMap(sourceUrl)[kind.title].orEmpty()
                            ItemCard(name, text.ifEmpty { "点此输入" }) {
                                overlays.input(TextRequest(name, text) { change(kind, it.trim()) })
                            }
                        }
                        else -> HtmlKind(kind, sourceUrl, sourceName, controller)
                    }
                }
            }
        }
        if (!state.loading) item { ItemCard("刷新分类", titleColor = WColors.dim) { controller.requestRefresh(sourceUrl) } }
    }
}

/** 书源自己排版的内容。没有系统的网页组件时，网页交给腕上浏览器，书源的对象照样能用 */
@Composable
private fun HtmlKind(kind: ExploreKind, sourceUrl: String, sourceName: String, controller: ExploreKindsController) {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val scope = rememberCoroutineScope()
    val content by produceState<String?>(null, sourceUrl, kind) { value = controller.resolveHtmlContent(kind, sourceUrl).orEmpty().trim() }
    val payload = content ?: return Hint("加载中…")
    if (payload.startsWith(HTML_KIND_USE_WEB) && !WatchMode.hasWebView(activity)) {
        ItemCard("打开网页内容", "这一块是书源做的网页，用腕上浏览器看", titleColor = WColors.accent) {
            scope.launch {
                val source = controller.source(sourceUrl) ?: return@launch
                val html = withContext(IO) { exploreUseWebPage(payload, source, controller.infoMap(sourceUrl)) }
                WatchReaderUi.openDialogPage(activity, sourceUrl, 0, sourceUrl, html, null, sourceName)
            }
        }
    } else {
        ExploreHtmlContent(kind = kind, sourceUrl = sourceUrl, controller = controller) { url, from ->
            activity.showDialogFragment(PhotoDialog(url, from))
        }
    }
}

/** 记住上次生成分类时书源的设置和各选项的默认值，用来发现设置在别处被改过 */
private class ExploreMemory(context: Context, private val sourceUrl: String) {
    private val prefs = context.getSharedPreferences("watch_explore", Context.MODE_PRIVATE)

    private suspend fun stamp(): Int = withContext(IO) {
        appDb.bookSourceDao.getBookSource(sourceUrl)?.getVariable().orEmpty().hashCode()
    }

    suspend fun outdated(): Boolean = prefs.contains("v|$sourceUrl") && prefs.getInt("v|$sourceUrl", 0) != stamp()

    suspend fun remember() {
        val stamp = stamp()
        prefs.edit { putInt("v|$sourceUrl", stamp) }
    }

    /** 有的书源把当前设置写在选项默认值里：默认值变了，之前保存的选择就作废 */
    fun changedDefaults(kinds: List<ExploreKind>): Map<String, String> {
        val changed = mutableMapOf<String, String>()
        prefs.edit {
            kinds.filter { it.type == ExploreKind.Type.select || it.type == ExploreKind.Type.toggle }.forEach { kind ->
                val value = kind.default ?: return@forEach
                val key = "d|$sourceUrl|${kind.title}"
                val last = prefs.getString(key, null)
                if (last != null && last != value) changed[kind.title] = value
                putString(key, value)
            }
        }
        return changed
    }
}

/** 名字短的普通分类两个一行，其余单独一行 */
private fun groupKinds(kinds: List<ExploreKind>): List<List<ExploreKind>> {
    fun short(kind: ExploreKind): Boolean {
        val title = kind.staticTitle()
        return kind.type == ExploreKind.Type.url && !kind.url.isNullOrBlank() && !title.needsJs && title.text.length <= 5
    }
    val rows = mutableListOf<List<ExploreKind>>()
    var i = 0
    while (i < kinds.size) {
        val next = kinds.getOrNull(i + 1)
        if (next != null && short(kinds[i]) && short(next)) {
            rows += listOf(kinds[i], next)
            i += 2
        } else {
            rows += listOf(kinds[i])
            i++
        }
    }
    return rows
}

@Composable
private fun ExploreBooksScreen(sourceUrl: String, title: String, exploreUrl: String) {
    val overlays = LocalOverlays.current
    val vm = pageViewModel<ExploreShowViewModel>()
    var books by remember { mutableStateOf<List<SearchBook>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var ended by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val shelfChange by vm.upAdapterLiveData.watchAsState("")

    DisposableEffect(vm) {
        val onBooks = Observer<List<SearchBook>> { list ->
            // 这一页没带来新书就是到底了
            ended = list.size == books.size
            books = list.distinctBy { it.bookUrl }
            loading = false
        }
        val onError = Observer<String> {
            error = it.lineSequence().first().take(200)
            loading = false
        }
        vm.booksData.observeForever(onBooks)
        vm.errorLiveData.observeForever(onError)
        vm.initData(sourceUrl, exploreUrl)
        onDispose {
            vm.booksData.removeObserver(onBooks)
            vm.errorLiveData.removeObserver(onError)
        }
    }

    fun more() {
        error = ""
        loading = true
        vm.explore()
    }

    Page(title) {
        shelfChange
        items(books, key = { it.bookUrl }) { book ->
            SearchRow(book, vm.isInBookShelf(book)) {
                overlays.push { BookInfoScreen(book.name, book.author, book.bookUrl, it) }
            }
        }
        when {
            loading -> item { Hint("加载中…") }
            error.isNotEmpty() -> {
                item { Hint(error, WColors.error) }
                item { ItemCard("重试", titleColor = WColors.accent) { more() } }
            }
            books.isEmpty() -> item { Hint("这个分类里没有书") }
            ended -> item { Hint("没有更多了") }
            else -> item { ItemCard("加载更多", titleColor = WColors.accent) { more() } }
        }
    }
}

// ---------- 订阅 ----------

private data class RssItem(val url: String, val name: String, val group: String?, val source: RssSource)

@Composable
internal fun RssScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val vm = pageViewModel<RssViewModel>()
    val sources by remember {
        appDb.rssSourceDao.flowEnabled()
            .map { list -> list.map { RssItem(it.sourceUrl, it.sourceName, it.sourceGroup, it) } }
            .flowOn(IO)
    }.collectAsStateWithLifecycle(null)

    /** 打开方式与手机版一致：单网址直接开网页，有首页的开首页，其余进文章列表 */
    fun open(source: RssSource) {
        if (source.singleUrl) {
            vm.getSingleUrl(source) { url ->
                if (url.startsWith("http", true)) {
                    ReadRssActivity.start(activity, true, source.sourceUrl, source.sourceName, url)
                } else {
                    activity.openUrl(url)
                }
            }
        } else {
            vm.launchRssWithHtml(source, {
                overlays.push { RssSortScreen(source.sourceUrl, source.sourceName) }
            }) { html ->
                ReadRssActivity.start(activity, true, source.sourceUrl, source.sourceName, startHtml = html)
            }
        }
    }

    Page("订阅") {
        val list = sources
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> item { Hint("还没有启用的订阅源") }
            else -> items(list, key = { it.url }) { item ->
                ItemCard(item.name, item.group, onLongClick = {
                    overlays.menu(
                        item.name,
                        buildList {
                            if (!item.source.loginUrl.isNullOrBlank()) add(MenuEntry("登录") { openLogin(activity, "rssSource", item.url) })
                            add(MenuEntry("停用") { vm.disable(item.source) })
                            add(
                                MenuEntry("删除", danger = true) {
                                    overlays.confirm("删除订阅源「${item.name}」？", "删除", danger = true) { vm.del(item.source) }
                                },
                            )
                        },
                    )
                }) { open(item.source) }
            }
        }
        item { ItemCard("我的收藏", titleColor = WColors.dim) { overlays.push { RssStarsScreen() } } }
        item { ItemCard("管理订阅源", titleColor = WColors.dim) { activity.open<RssSourceActivity>() } }
    }
}

// ---------- 书签、阅读记录 ----------

@Composable
internal fun AllBookmarksScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val marks by remember { appDb.bookmarkDao.flowAll().flowOn(IO) }.collectAsStateWithLifecycle(null)
    Page("全部书签") {
        val list = marks
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> item { Hint("还没有书签。阅读时点屏幕中间，在菜单里可以加") }
            else -> {
                item { Hint("长按可删除") }
                list.groupBy { it.bookName to it.bookAuthor }.forEach { (book, bookMarks) ->
                    item(key = "book:${book.first}\n${book.second}") { SectionTitle(book.first) }
                    items(bookMarks, key = { it.time }) { mark ->
                        ItemCard(mark.chapterName, mark.bookText.take(60), onLongClick = {
                            overlays.confirm("删除这个书签？", "删除", danger = true) {
                                scope.launch(IO) { appDb.bookmarkDao.delete(mark) }
                            }
                        }) {
                            openBook(activity, scope, mark.bookName, mark.bookAuthor) {
                                putExtra("index", mark.chapterIndex)
                                putExtra("chapterPos", mark.chapterPos)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReadRecordScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val total by remember { appDb.readRecordDao.getCalculatedTotalReadTime().flowOn(IO) }.collectAsStateWithLifecycle(0L)
    val records by remember { appDb.readRecordDao.getRecordsWithDetailTime("").flowOn(IO) }.collectAsStateWithLifecycle(null)
    Page("阅读记录") {
        val list = records
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> item { Hint("还没有阅读记录") }
            else -> {
                item { Hint("共读了 ${duration(total)}\n长按可删除") }
                items(list, key = { "${it.deviceId}\n${it.bookName}\n${it.bookAuthor}" }) { record ->
                    ItemCard(record.bookName, record.durChapterTitle, trailing = duration(record.readTime), onLongClick = {
                        overlays.confirm("删除《${record.bookName}》的阅读记录？", "删除", danger = true) {
                            scope.launch(IO) {
                                val dao = appDb.readRecordDao
                                dao.deleteSessionsByBook(record.deviceId, record.bookName, record.bookAuthor)
                                dao.deleteDetailsByBook(record.deviceId, record.bookName, record.bookAuthor)
                                dao.deleteReadRecord(record)
                            }
                        }
                    }) { openBook(activity, scope, record.bookName, record.bookAuthor) }
                }
            }
        }
    }
}

private fun duration(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> "不到 1 分"
        minutes < 60 -> "$minutes 分"
        else -> "${minutes / 60} 时 ${minutes % 60} 分"
    }
}

private fun openBook(
    activity: Activity,
    scope: kotlinx.coroutines.CoroutineScope,
    name: String,
    author: String,
    extras: Intent.() -> Unit = {},
) {
    scope.launch {
        val book = withContext(IO) { appDb.bookDao.getBook(name, author) }
        if (book == null) activity.toastOnUi("这本书不在书架上") else activity.startActivityForBook(book, extras)
    }
}

// ---------- 替换净化 ----------

/** ReplaceRule 的 equals 只比较 id，直接用会看不到启停变化 */
private data class RuleItem(val id: Long, val name: String, val pattern: String, val enabled: Boolean)

@Composable
internal fun ReplaceScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val rules by remember {
        appDb.replaceRuleDao.flowAll()
            .map { list -> list.map { RuleItem(it.id, it.name, it.pattern, it.isEnabled) } }
            .flowOn(IO)
    }.collectAsStateWithLifecycle(null)

    fun edit(block: () -> Unit) {
        scope.launch(IO) {
            block()
            ContentProcessor.upReplaceRules()
        }
    }

    Page("替换净化") {
        item {
            ItemCard("去掉一段文字", "输入正文里不想看到的内容", titleColor = WColors.accent) {
                overlays.input(
                    TextRequest("要去掉的文字") { text ->
                        if (text.isBlank()) return@TextRequest
                        edit {
                            appDb.replaceRuleDao.insert(
                                ReplaceRule(name = text.take(20), pattern = text, isRegex = false, order = appDb.replaceRuleDao.maxOrder + 1),
                            )
                        }
                    },
                )
            }
        }
        val list = rules
        when {
            list == null -> item { Hint("读取中…") }
            list.isEmpty() -> item { Hint("还没有规则") }
            else -> items(list, key = { it.id }) { rule ->
                SplitToggleCard(
                    title = rule.name.ifBlank { rule.pattern },
                    checked = rule.enabled,
                    onLongClick = {
                        overlays.confirm("删除规则「${rule.name}」？", "删除", danger = true) {
                            edit { appDb.replaceRuleDao.findById(rule.id)?.let { appDb.replaceRuleDao.delete(it) } }
                        }
                    },
                    onClick = { activity.startActivity(ReplaceEditActivity.startIntent(activity, rule.id)) },
                ) { enabled ->
                    edit { appDb.replaceRuleDao.findById(rule.id)?.let { appDb.replaceRuleDao.update(it.copy(isEnabled = enabled)) } }
                }
            }
        }
        if (!list.isNullOrEmpty()) item { Hint("点名称编辑，长按删除") }
        item { ItemCard("批量管理", "导入、分组、排序", titleColor = WColors.dim) { activity.open<ReplaceRuleActivity>() } }
    }
}

// ---------- 备份 ----------

/** 从手机备份里只恢复这些数据；手机的主题、字号和界面设置不适合手表，不恢复 */
private val RESTORE_FILES = listOf(
    "bookshelf.json", "bookChapter.json", "bookmark.json", "bookGroup.json", "bookSource.json",
    "rssSources.json", "rssStar.json", "sourceSub.json", "replaceRule.json",
    "readRecord.json", "readRecordDetail.json", "readRecordSession.json",
    "searchHistory.json", "txtTocRule.json", "httpTTS.json", "dictRule.json", "servers.json",
    "runtimeSourceCache.json",
)

@Composable
internal fun BackupScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }

    fun run(label: String, block: suspend () -> String) {
        if (busy.isNotEmpty()) return
        busy = label
        message = ""
        scope.launch {
            try {
                message = withContext(IO) { block() }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("$label 出错\n${e.localizedMessage}", e)
                message = e.localizedMessage ?: "出错了"
                failed = true
            } finally {
                busy = ""
                version++
            }
        }
    }

    suspend fun connect() {
        AppWebDav.upConfig()
        check(AppWebDav.isOk) { "连不上 WebDAV，请检查地址、账号和密码" }
    }

    fun ScalingLazyListScope.field(key: String, title: String, empty: String, password: Boolean = false) = item {
        version
        val value = activity.getPrefString(key).orEmpty()
        ItemCard(title, if (password && value.isNotEmpty()) "已填写" else value.ifEmpty { empty }) {
            overlays.input(
                TextRequest(title, value, ascii = true, password = password) {
                    // 密码的首尾可以是空格，去掉就登不上了
                    activity.putPrefString(key, if (password) it.trimNewlines() else it.trim())
                    version++
                },
            )
        }
    }

    Page("备份与同步") {
        if (busy.isNotEmpty()) item { Hint("$busy…", WColors.accent) }
        if (message.isNotEmpty()) item { Hint(message, if (failed) WColors.error else WColors.text) }
        item {
            ItemCard("立即备份", titleColor = WColors.accent) {
                run("正在备份") {
                    connect()
                    val result = Backup.backupLocked(activity, AppConfig.backupPath)
                    backupProblem(result)?.let { throw NoStackTraceException(it) }
                    backupSummary(result)
                }
            }
        }
        item {
            ItemCard("从云端恢复", "书架、进度、书源、书签和规则", titleColor = WColors.accent) {
                run("正在读取备份") {
                    connect()
                    val names = AppWebDav.getBackupNames().take(20)
                    check(names.isNotEmpty()) { "云端还没有备份" }
                    withContext(kotlinx.coroutines.Dispatchers.Main) {
                        overlays.pick("选择备份", names.map { it to it.removePrefix("backup").removeSuffix(".zip").trim('-') }, null) { name ->
                            overlays.confirm("恢复这份备份？手表上已有的数据会保留，只做合并。", "恢复") {
                                run("正在恢复") {
                                    // 单独用一个文件夹：自动备份随时可能开始，它会清掉公用的那个
                                    val dir = File(activity.cacheDir, "watch_restore_${System.nanoTime()}").apply { mkdirs() }
                                    try {
                                        val files = File(dir, "files").path
                                        AppWebDav.downloadAndUnzipBackup(name, File(dir, "backup.zip").path, files)
                                        Restore.restoreSelected(activity, files, RESTORE_FILES, RestorePolicy.Merge, rethrow = true)
                                    } finally {
                                        dir.deleteRecursively()
                                    }
                                    "恢复完成"
                                }
                            }
                        }
                    }
                    ""
                }
            }
        }
        item { SectionTitle("WebDAV 账号") }
        field(PreferKey.webDavUrl, "地址", "默认：坚果云")
        field(PreferKey.webDavAccount, "账号", "未填写")
        field(PreferKey.webDavPassword, "密码", "未填写（坚果云要用应用密码）", password = true)
        item {
            ItemCard("测试连接") {
                run("正在连接") {
                    connect()
                    "连接成功"
                }
            }
        }
        item {
            version
            ToggleCard("自动备份", AppConfig.autoBackup) {
                AppConfig.autoBackup = it
                version++
            }
        }
        item {
            ItemCard("更多备份选项", "备份内容、目录、加密", titleColor = WColors.dim) { activity.openConfig(ConfigTag.BACKUP_CONFIG) }
        }
    }
}

/** 云端已经有了，或者这次不用上传时的说明 */
internal fun backupSummary(result: BackupResult) = when {
    result.uploaded != true -> "备份完成，存在手表上"
    result.savedLocally -> "备份完成，云端已经有这份备份"
    else -> "已备份到云端，手表上没有存"
}

/** 需要再备份一次时的说明，不需要返回 null。本地和云端可能是分开打包的，只要云端有了就不用重来 */
internal fun backupProblem(result: BackupResult): String? = when {
    result.uploaded == true -> null
    !result.packed && result.savedLocally -> "云端备份打包失败，没有上传。手表上存了一份，云端还是旧的。请检查剩余空间后再点一次「立即备份」"
    !result.packed -> "打包失败，这次没有备份成功。请检查手表的剩余空间后再点一次「立即备份」"
    result.uploaded != false -> null
    else -> {
        val local = if (result.savedLocally) "手表上存了一份，云端还是旧的" else "手表上也没有存"
        "没有传到云端：${result.uploadError.orEmpty().lineSequence().first().take(120)}\n$local。可以再点一次「立即备份」"
    }
}

// ---------- 更多功能 ----------

/** 还没重做的手机版页面都从这里直接打开；页面里向右滑返回 */
@Composable
internal fun MoreScreen() {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val config = pageViewModel<ConfigViewModel>()
    Page("更多功能") {
        item { Hint("这些是手机版页面，向右滑返回") }
        item { SectionTitle("书籍") }
        item { ItemCard("书架整理", "批量移出、分组") { activity.open<BookshelfManageActivity>() } }
        item { ItemCard("缓存导出") { activity.open<CacheActivity>() } }
        item { ItemCard("下载任务") { activity.open<DownloadManageActivity>() } }
        item { ItemCard("WebDAV 书籍") { activity.open<RemoteBookActivity>() } }
        item { ItemCard("存储空间") { activity.open<StorageManageActivity>() } }
        item {
            ItemCard("清除全部缓存", "已下载的章节、图片和临时文件", titleColor = WColors.error) {
                overlays.confirm("清除全部缓存？没网时就看不了网络书了，需要重新下载。", "清除", danger = true) { config.clearCache() }
            }
        }

        item { SectionTitle("书源与规则") }
        item { ItemCard("书源批量管理", "分组、排序、校验、导出") { activity.open<BookSourceActivity>() } }
        item { ItemCard("书源回收站") { activity.open<SourceRecycleBinActivity>() } }
        item { ItemCard("TXT 目录规则") { activity.open<TxtTocRuleActivity>() } }
        item { ItemCard("字典规则") { activity.open<DictRuleActivity>() } }
        item { ItemCard("定时任务") { activity.open<AutoTaskActivity>() } }

        item { SectionTitle("应用") }
        item { ItemCard("其他设置") { activity.openConfig(ConfigTag.OTHER_CONFIG) } }
        item { ItemCard("封面") { activity.openConfig(ConfigTag.COVER_CONFIG) } }
        item { ItemCard("精准管理") { activity.openConfig(ConfigTag.PRECISE_MANAGE) } }
        item { ItemCard("文件管理") { activity.open<FileManageActivity>() } }
        item { ItemCard("运行日志") { overlays.push { LogScreen() } } }
        item { ItemCard("关于 Legado Max") { activity.open<AboutActivity>() } }
        item { ItemCard("手机版主界面") { activity.open<MainActivity>() } }
    }
}

internal inline fun <reified T : Activity> Activity.open() = startActivity(Intent(this, T::class.java))

private fun Activity.openConfig(tag: String) =
    startActivity(Intent(this, ConfigActivity::class.java).putExtra("configTag", tag))
