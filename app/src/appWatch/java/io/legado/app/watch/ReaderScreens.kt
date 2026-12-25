package io.legado.app.watch

import android.os.Bundle
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.itemsIndexed
import io.legado.app.constant.AppLog
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.SearchBook
import io.legado.app.data.entities.TxtTocRule
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.SourceChangeCacheMigrator
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isWebFile
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.TextFile
import io.legado.app.ui.book.changesource.ChangeBookSourceViewModel
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.searchContent.SearchContentViewModel
import io.legado.app.ui.book.searchContent.SearchResult
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefString
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefString
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- 换源 ----------

/** 选好书源并取到目录后调用 [onChange]，随后关闭 */
@Composable
internal fun ChangeSourceScreen(
    oldBook: Book,
    close: () -> Unit,
    onChange: (BookSource, Book, List<BookChapter>) -> Unit,
) {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val vm = pageViewModel<ChangeBookSourceViewModel>()
    var found by remember { mutableStateOf<List<SearchBook>?>(null, neverEqualPolicy()) }
    val searching by vm.searchStateData.watchAsState(false)
    val progress by vm.changeSourceProgress.collectAsState()
    var checkAuthor by remember { mutableStateOf(AppConfig.changeSourceCheckAuthor) }
    /** 正在取目录的书源 */
    var loading by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(vm) {
        val args = Bundle().apply {
            putString("name", oldBook.name)
            putString("author", oldBook.author)
        }
        vm.initData(args, oldBook, true)
        vm.searchDataFlow.conflate().collect { list ->
            // 有的书源会给出重复的书，列表的键不能重复
            found = list.distinctBy { it.primaryStr() }
            delay(600)
        }
    }

    fun fail(e: Throwable?) {
        loading = ""
        error = "换源失败：${e?.localizedMessage ?: "书源不存在"}"
        AppLog.put("换源获取目录出错\n$e", e)
    }

    fun load(target: SearchBook) {
        loading = target.originName
        error = ""
        val book = vm.bookMap[target.primaryStr()] ?: target.toBook()
        if (book.isWebFile) { // 文件类书源不解析目录
            scope.launch {
                val source = withContext(IO) { appDb.bookSourceDao.getBookSource(book.origin) } ?: return@launch fail(null)
                close()
                onChange(source, book, emptyList())
            }
            return
        }
        vm.getToc(book, { toc, source ->
            close()
            onChange(source, book, toc)
        }, ::fail)
    }

    /** 有离线缓存时先问怎么处理，选项与手机版一致 */
    fun askCache(target: SearchBook) {
        scope.launch {
            val cached = withContext(IO) { SourceChangeCacheMigrator.cachedChapters(oldBook).size }
            if (cached == 0) return@launch load(target)
            overlays.pick("已缓存 $cached 章，怎么处理？", CACHE_MODES, AppConfig.changeSourceMigrateMode) {
                AppConfig.changeSourceMigrateMode = it
                load(target)
            }
        }
    }

    fun select(target: SearchBook) {
        when {
            loading.isNotEmpty() -> Unit
            target.bookUrl == oldBook.bookUrl -> context.toastOnUi("现在用的就是这个书源")
            target.sameBookTypeLocal(oldBook.type) -> askCache(target)
            else -> overlays.confirm("这个书源里的书类型不同（例如小说换成听书），仍然换过去？", "换源") { askCache(target) }
        }
    }

    fun menu(target: SearchBook) = overlays.menu(
        target.originName,
        listOf(
            MenuEntry("以后排在最前") { vm.topSource(target) },
            MenuEntry("以后排在最后") { vm.bottomSource(target) },
            MenuEntry("停用这个书源", danger = true) { vm.disableSource(target) },
        ),
    )

    Page("换源") {
        item { Hint("${oldBook.name}\n现在：${oldBook.originName}") }
        if (loading.isNotEmpty()) item { Hint("正在从「$loading」取目录…", WColors.accent) }
        if (error.isNotEmpty()) item { Hint(error, WColors.error) }
        val list = found
        if (searching) {
            val (done, _) = progress
            item { Hint("正在搜索 $done / ${vm.totalSourceCount} 个书源") }
            item { ItemCard("停止", titleColor = WColors.accent) { vm.stopSearch() } }
        }
        items(list.orEmpty(), key = { it.primaryStr() }) { book ->
            ItemCard(
                book.originName,
                listOfNotNull(book.author.takeIf { it.isNotBlank() && it != oldBook.author }, book.latestChapterTitle).joinToString(" · "),
                selected = book.bookUrl == oldBook.bookUrl,
                onLongClick = { menu(book) },
            ) { select(book) }
        }
        if (!searching && list != null) {
            item { Hint(if (list.isEmpty()) "没有找到别的来源" else "长按可调整顺序或停用") }
            item { ItemCard("重新搜索", titleColor = WColors.accent) { vm.startSearch() } }
        }
        item {
            ToggleCard("核对作者", checkAuthor, "同名书多时打开") {
                checkAuthor = it
                AppConfig.changeSourceCheckAuthor = it
                scope.launch(IO) { vm.refresh() }
            }
        }
    }
}

private val CACHE_MODES = listOf(
    SourceChangeCacheMigrator.MODE_NONE to "不要旧缓存",
    SourceChangeCacheMigrator.MODE_INDEX to "按第几章对应",
    SourceChangeCacheMigrator.MODE_TITLE to "按章节标题对应",
)

// ---------- 书内搜索 ----------

@Composable
internal fun ContentSearchScreen(activity: ReadBookActivity, word: String?, close: () -> Unit) {
    val book = ReadBook.book
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val vm = pageViewModel<SearchContentViewModel>()
    val ready = remember { CompletableDeferred<Unit>() }
    var query by remember { mutableStateOf(word ?: activity.searchQuery) }
    // 上次的结果还在就直接显示，不用重新搜
    var results by remember {
        mutableStateOf(activity.searchResults.takeIf { list -> list.firstOrNull()?.query == query }.orEmpty())
    }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }

    fun search(text: String) {
        book ?: return
        if (text.isBlank()) return
        query = text
        job?.cancel()
        results = emptyList()
        status = "正在搜索…"
        job = scope.launch {
            try {
                ready.await()
                val all = mutableListOf<SearchResult>()
                var last = 0L
                val chapters = withContext(IO) { appDb.bookChapterDao.getChapterList(book.bookUrl) }
                val cached = if (book.isLocal) null else withContext(IO) { BookHelp.getChapterFiles(book) }
                for ((i, chapter) in chapters.withIndex()) {
                    if (cached != null && chapter.getFileName() !in cached) continue
                    all += withContext(IO) { vm.searchChapter(text, chapter) }
                    val now = System.currentTimeMillis()
                    if (now - last > 300) {
                        last = now
                        results = all.take(MAX_RESULTS)
                        status = "找到 ${all.size} 处，已搜 ${i + 1} / ${chapters.size} 章"
                    }
                    if (all.size >= MAX_RESULTS) break
                }
                results = all.take(MAX_RESULTS)
                status = when {
                    all.isEmpty() && cached != null -> "没有找到。只能搜已缓存的 ${cached.size} 章"
                    all.isEmpty() -> "没有找到"
                    all.size >= MAX_RESULTS -> "结果太多，只列出前 $MAX_RESULTS 处"
                    cached != null -> "共 ${all.size} 处（已缓存的章节里）"
                    else -> "共 ${all.size} 处"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("全文搜索出错\n${e.localizedMessage}", e)
                status = "搜索出错：${e.localizedMessage}"
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
    }

    fun ask() = overlays.input(TextRequest("书内搜索", query, hint = "正文里的文字") { search(it.trim()) })

    LaunchedEffect(Unit) {
        book ?: return@LaunchedEffect
        // 要和正文显示的内容一致，跳转位置才对得上
        SearchContentViewModel.replaceEnabled = book.getUseReplaceRule()
        SearchContentViewModel.regexReplace = false
        vm.initBook(book.bookUrl) { ready.complete(Unit) }
        when {
            !word.isNullOrBlank() && results.isEmpty() -> search(word)
            query.isBlank() -> ask()
        }
    }

    Page("书内搜索") {
        item { ItemCard(query.ifEmpty { "输入要找的文字" }, titleColor = WColors.accent) { ask() } }
        if (status.isNotEmpty()) item { Hint(status) }
        if (job != null) item { ItemCard("停止搜索", titleColor = WColors.dim) { job?.cancel(); job = null; status = "已停止，找到 ${results.size} 处" } }
        itemsIndexed(results) { index, result ->
            Card(onClick = {
                job?.cancel()
                close()
                activity.showSearchResult(results, index)
            }) {
                Column {
                    Text(result.chapterTitle, color = WColors.dim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(highlight(result), fontSize = 13.sp, lineHeight = 18.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private const val MAX_RESULTS = 500

private fun highlight(result: SearchResult) = buildAnnotatedString {
    val text = result.resultText.replace('\n', ' ')
    val start = result.queryIndexInResult.coerceIn(0, text.length)
    val end = (start + result.query.length).coerceAtMost(text.length)
    append(text.substring(0, start))
    withStyle(SpanStyle(color = WColors.accent)) { append(text.substring(start, end)) }
    append(text.substring(end))
}

/** 看搜索结果时，阅读菜单最上面的一组：上一处、下一处、退出 */
internal fun ScalingLazyListScope.searchResultItems(activity: ReadBookActivity, overlays: Overlays, close: () -> Unit) {
    val results = activity.searchResults
    val index = activity.searchIndex
    fun go(target: Int) {
        close()
        activity.showSearchResult(results, target)
    }
    item { Hint("「${activity.searchQuery}」第 ${index + 1} / ${results.size} 处", WColors.accent) }
    item {
        ButtonRow {
            RoundButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "上一处", label = "上一处", size = 42.dp, enabled = index > 0) { go(index - 1) }
            RoundButton(Icons.AutoMirrored.Rounded.List, "搜索结果", label = "结果", size = 42.dp) {
                close()
                activity.openSearchActivity(null)
            }
            RoundButton(Icons.Rounded.Close, "退出搜索", label = "退出搜索", size = 42.dp) {
                overlays.menu(
                    "退出搜索",
                    listOf(
                        MenuEntry("留在这里") {
                            close()
                            activity.exitSearchMenu()
                            ReadBook.lastBookProgress = null
                        },
                        MenuEntry("回到搜索前的位置") {
                            close()
                            activity.exitSearchMenu()
                            ReadBook.restoreLastBookProgress()
                        },
                    ),
                )
            }
            RoundButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "下一处", label = "下一处", size = 42.dp, enabled = index < results.lastIndex) {
                go(index + 1)
            }
        }
    }
}

// ---------- 阅读设置 ----------

/** 手机版「更多设置」里在手表上用得到的选项；其余仍可从最后一项打开 */
@Composable
internal fun ReaderSettingsScreen(activity: ReadBookActivity, closeAll: () -> Unit) {
    val overlays = LocalOverlays.current
    var version by remember { mutableIntStateOf(0) }

    fun relayout(vararg what: Int) {
        ReadBookConfig.save()
        postEvent(EventBus.UP_CONFIG, arrayListOf(*what.toTypedArray()))
        version++
    }

    fun ScalingLazyListScope.toggle(key: String, title: String, default: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) = item {
        version
        ToggleCard(title, activity.getPrefBoolean(key, default), subtitle) {
            activity.putPrefBoolean(key, it)
            onChange(it)
            version++
        }
    }

    Page("更多设置") {
        item { SectionTitle("排版") }
        item {
            version
            StepperCard("段距", "${ReadBookConfig.paragraphSpacing}", onMinus = {
                if (ReadBookConfig.paragraphSpacing > 0) {
                    ReadBookConfig.paragraphSpacing--
                    relayout(8, 5)
                }
            }, onPlus = {
                if (ReadBookConfig.paragraphSpacing < 20) {
                    ReadBookConfig.paragraphSpacing++
                    relayout(8, 5)
                }
            })
        }
        item {
            version
            // 存的是 0.01 的倍数，按整数加减避免小数误差
            val spacing = Math.round(ReadBookConfig.letterSpacing * 100)
            fun set(value: Int) {
                ReadBookConfig.letterSpacing = value.coerceIn(-10, 50) / 100f
                relayout(8, 5)
            }
            StepperCard("字距", "$spacing", onMinus = { set(spacing - 2) }, onPlus = { set(spacing + 2) })
        }
        item {
            version
            val indent = ReadBookConfig.paragraphIndent.length
            ItemCard("首行缩进", trailing = INDENTS.firstOrNull { it.first == indent }?.second ?: "$indent 字") {
                overlays.pick("首行缩进", INDENTS, indent) {
                    ReadBookConfig.paragraphIndent = "　".repeat(it)
                    relayout(8, 5)
                }
            }
        }
        toggle(PreferKey.textFullJustify, "两端对齐", true) { relayout(5) }
        toggle(PreferKey.useZhLayout, "中文排版", false, "标点不放在行首") { relayout(5) }
        toggle(PreferKey.keepBlankLine, "保留空行", false) { relayout(5) }

        item { SectionTitle("操作") }
        item {
            version
            val keep = activity.getPrefString(PreferKey.keepLight, "60")
            ItemCard("阅读时亮屏", trailing = KEEP_LIGHT.firstOrNull { it.first == keep }?.second ?: "$keep 秒") {
                overlays.pick("阅读时亮屏", KEEP_LIGHT, keep) {
                    activity.putPrefString(PreferKey.keepLight, it)
                    postEvent(PreferKey.keepLight, true)
                    version++
                }
            }
        }
        toggle(PreferKey.textSelectAble, "长按选字", true, "复制、查字典、从这里朗读") { postEvent(PreferKey.textSelectAble, it) }
        toggle(PreferKey.volumeKeyPage, "按键翻页", true, "手表侧键当音量键时有用") {}
        item {
            version
            val speed = AppConfig.touchPageAnimSpeed
            ItemCard("翻页动画", trailing = ANIM_SPEEDS.firstOrNull { it.first == speed }?.second ?: "$speed 毫秒") {
                overlays.pick("翻页动画", ANIM_SPEEDS, speed) {
                    AppConfig.touchPageAnimSpeed = it
                    version++
                }
            }
        }
        item {
            version
            val way = activity.getPrefString(PreferKey.clickImgWay, "0")
            ItemCard("点图片时", trailing = IMAGE_WAYS.firstOrNull { it.first == way }?.second) {
                overlays.pick("点图片时", IMAGE_WAYS, way) {
                    activity.putPrefString(PreferKey.clickImgWay, it)
                    version++
                }
            }
        }

        item { SectionTitle("书源") }
        toggle(PreferKey.autoChangeSource, "自动换源", true, "书源失效时自动找别的") {}

        item {
            ItemCard("全部选项", "手机版页面，向右滑返回", titleColor = WColors.dim) {
                closeAll()
                activity.showMoreSetting()
            }
        }
    }
}

private val INDENTS = listOf(0 to "不缩进", 1 to "1 字", 2 to "2 字", 3 to "3 字", 4 to "4 字")
private val ANIM_SPEEDS = listOf(150 to "快", 300 to "标准", 500 to "慢")
private val IMAGE_WAYS = listOf("0" to "默认", "1" to "看大图", "2" to "旧版方式", "3" to "不响应", "4" to "双击看图")

// ---------- 目录规则 ----------

@Composable
internal fun TocRuleScreen(activity: ReadBookActivity, closeAll: () -> Unit) {
    val book = ReadBook.book ?: return
    val rules by produceState<List<TxtTocRule>?>(null) { value = withContext(IO) { appDb.txtTocRuleDao.all } }
    fun apply(regex: String) {
        closeAll()
        activity.onTocRegexDialogResult(regex)
    }
    Page("目录规则") {
        item { Hint("选一条规则重新分章，进度可能要重新找") }
        item { ItemCard("自动识别", titleColor = WColors.accent) { apply("") } }
        items(rules.orEmpty(), key = { it.id }) { rule ->
            // 存进书里的格式与手机版相同
            val regex = rule.rule + TextFile.spaceChars + rule.replacement
            ItemCard(rule.name, rule.example, selected = book.tocUrl == regex) { apply(regex) }
        }
    }
}
