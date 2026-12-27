package io.legado.app.watch

import io.legado.app.ui.book.read.ReadBookViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.layout.BoxWithConstraints
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.os.BatteryManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.legado.app.constant.EventBus
import io.legado.app.constant.PageAnim
import io.legado.app.data.appDb
import io.legado.app.data.entities.BaseSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isLocalTxt
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.audio.AudioPlayActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.ChineseUtils
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.github.liuyueyi.quick.transfer.constants.TransType

/** 阅读页的圆屏浮层和菜单 */
object WatchReaderUi : WatchUi {

    override fun onReaderCreated(activity: ReadBookActivity) {
        activity.contentView.addView(ReaderOverlay(activity), MATCH)
        applyBrightness(activity)
    }

    override fun onReaderPageChanged(activity: ReadBookActivity) {
        activity.runOnUiThread {
            activity.contentView.findViewWithTag<View>(OVERLAY_TAG)?.invalidate()
        }
    }

    override fun onDialogShown(dialog: Dialog) {
        val window = dialog.window ?: return
        dialog.context.findActivity()?.let { LegacyScreenAdapter.fitDialog(it, window) }
    }

    override fun openContentSearch(activity: ReadBookActivity, word: String?) =
        showPanel(activity) { close -> ContentSearchScreen(activity, word, close) }

    override fun onAudioCreated(activity: AudioPlayActivity) {
        val view = ComposeView(activity).apply {
            setContent {
                WatchTheme {
                    val overlays = remember { Overlays() }
                    OverlayHost(overlays) {
                        SwipeToClose(enabled = overlays.isEmpty, onClose = activity::finish) { AudioScreen(activity) }
                    }
                }
            }
        }
        activity.findViewById<ViewGroup>(android.R.id.content).addView(view, MATCH)
    }

    override fun openWebPage(context: Context, url: String, config: Intent.() -> Unit): Boolean {
        // 有网页组件时普通网址照常打开；书源的设置页在圆屏上难点，先让用户选
        if (WatchMode.hasWebView(context) && !url.startsWith("data:", true) && !prefersBrowser(context)) return false
        return start(context, Intent(context, WatchBrowserActivity::class.java).apply(config))
    }

    private fun start(context: Context, intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent.stashLargeTexts()) }.onFailure {
            val reason = "网页打不开：${it.localizedMessage}"
            // 书源的脚本在等结果，要让它马上知道
            if (intent.getStringExtra(SourceVerificationHelp.EXTRA_REQUEST) != null) throw NoStackTraceException(reason)
            context.toastOnUi(reason)
        }
        return true
    }

    override fun openDialogPage(
        context: Context,
        sourceKey: String,
        bookType: Int,
        url: String,
        html: String?,
        preloadJs: String?,
        title: String?,
    ) {
        val intent = Intent(context, WatchDialogActivity::class.java).apply {
            putExtra("dialog", true)
            putExtra("nested", context is WatchBrowserActivity)
            putExtra("sourceOrigin", sourceKey)
            putExtra("bookType", bookType)
            putExtra("url", url)
            putExtra("html", html)
            putExtra("preloadJs", preloadJs)
            putExtra("title", title)
        }
        start(context, intent)
    }

    override fun prefersBrowser(context: Context) = WatchPrefs.webInBrowser(context) && WebEngine.isReady()

    override suspend fun renderWeb(page: WebPage, timeout: Long, source: BaseSource?): WebResult {
        if (source == null || page.html == null) return WebEngine.render(timeout) { page }
        // 轮到这个网页时才开，排队时不占着
        var bridge: WebBridge? = null
        try {
            return WebEngine.render(timeout) {
                page.copy(html = WebBridge(source, null).open().also { bridge = it }.rule(page.html))
            }
        } finally {
            bridge?.stop()
        }
    }

    override fun showNotice(title: String, text: String): Boolean {
        val clean = cleanNotice(text)
        if (!isLongNotice(clean)) return false
        val activity = LegacyScreenAdapter.foreground ?: return false
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) WatchNotice.show(activity, title, clean)
        }
        return true
    }

    override fun openCaptcha(context: Context, config: Intent.() -> Unit) =
        context.startActivity(Intent(context, WatchCaptchaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply(config).stashLargeTexts())

    override fun showReadMenu(activity: ReadBookActivity) = showPanel(activity) { close -> ReaderMenu(activity, close) }

    /** 盖在正文上的整页内容，右滑关闭 */
    private fun showPanel(activity: ReadBookActivity, content: @Composable (close: () -> Unit) -> Unit) {
        val root = activity.contentView
        if (root.findViewWithTag<View>(MENU_TAG) != null) return
        val view = ComposeView(activity).apply {
            tag = MENU_TAG
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        }
        // 计入 bottomDialog：菜单打开时自动翻页暂停、按键不翻页
        activity.bottomDialog++
        var closed = false
        fun close() {
            if (closed) return
            closed = true
            root.removeView(view)
            activity.bottomDialog--
        }
        view.setContent {
            WatchTheme {
                val overlays = remember { Overlays() }
                OverlayHost(overlays) {
                    BackHandler(enabled = overlays.isEmpty) { close() }
                    SwipeToClose(enabled = overlays.isEmpty, onClose = ::close) {
                        content(::close)
                    }
                }
            }
        }
        root.addView(view, MATCH)
    }

    internal fun applyBrightness(activity: ReadBookActivity) {
        val lp = activity.window.attributes
        lp.screenBrightness = if (activity.getPrefBoolean(BRIGHTNESS_AUTO, true)) {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        } else {
            AppConfig.readBrightness.coerceIn(1, 255) / 255f
        }
        activity.window.attributes = lp
    }

    internal const val BRIGHTNESS_AUTO = "brightnessAuto"
    internal const val OVERLAY_TAG = "watchReaderOverlay"
    private const val MENU_TAG = "watchReaderMenu"
    private val MATCH = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )
    private val ReadBookActivity.contentView get() = findViewById<ViewGroup>(android.R.id.content)
}

/** 顶部时间和电量、底部页码。画在正文圆形排版留出的上下空隙里，不接收触摸 */
@SuppressLint("ViewConstructor")
private class ReaderOverlay(activity: ReadBookActivity) : View(activity) {
    private val density = systemDensity()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 9.5f * density
    }
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private var battery = -1
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
            if (percent == battery) return
            battery = percent
            invalidate()
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000)
        }
    }

    init {
        tag = WatchReaderUi.OVERLAY_TAG
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        tick.run()
        context.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        context.unregisterReceiver(batteryReceiver)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = ReadBookConfig.textColor
        paint.alpha = 140
        val center = width / 2f
        val time = timeFormat.format(Date())
        canvas.drawText(if (battery >= 0) "$time  $battery%" else time, center, 14f * density, paint)
        canvas.drawText(progressText() ?: return, center, height - 7f * density, paint)
    }

    private fun progressText(): String? {
        val chapter = ReadBook.curTextChapter ?: return null
        val pages = chapter.pageSize
        val page = ReadBook.durPageIndex + 1
        if (pages <= 0 || page <= 0) return null
        return if (chapter.isCompleted) "$page/$pages" else "$page"
    }
}

@Composable
private fun ReaderMenu(activity: ReadBookActivity, close: () -> Unit) {
    val overlays = LocalOverlays.current
    // 配置对象不是 Compose 状态，改动后靠它触发重组
    var version by remember { mutableIntStateOf(0) }
    val book = ReadBook.book
    val chapterTitle = ReadBook.curTextChapter?.title ?: book?.durChapterTitle.orEmpty()
    var aloudPlaying by remember { mutableStateOf(BaseReadAloudService.isPlay()) }

    fun config(vararg what: Int) {
        ReadBookConfig.save()
        postEvent(EventBus.UP_CONFIG, arrayListOf(*what.toTypedArray()))
        version++
    }

    Page {
        item {
            PageTitle(book?.name ?: "阅读")
        }
        item {
            val total = ReadBook.simulatedChapterSize
            Hint(if (total > 0) "$chapterTitle\n${ReadBook.durChapterIndex + 1} / $total 章" else chapterTitle)
        }
        if (activity.isShowingSearchResult) searchResultItems(activity, overlays, close)
        item {
            ButtonRow {
                RoundButton(Icons.Rounded.SkipPrevious, "上一章", label = "上一章") {
                    if (ReadBook.moveToPrevChapter(upContent = true, toLast = false)) close() else activity.toastOnUi("已经是第一章")
                }
                RoundButton(Icons.AutoMirrored.Rounded.List, "目录，长按输入章节序号", filled = true, label = "目录", size = 52.dp, onLongClick = {
                    val total = ReadBook.simulatedChapterSize
                    if (total > 0) overlays.number("打开第几章", total, "章") { number ->
                        close()
                        ReadBook.openChapter(number - 1)
                    }
                }) {
                    book ?: return@RoundButton
                    overlays.push { closeToc ->
                        TocScreen(book.bookUrl, ReadBook.durChapterIndex, onReload = { activity.model.loadChapterList(book) }) { index ->
                            closeToc()
                            close()
                            // 不走 skipToChapter：它会让退出时多问一句“是否恢复跳转前的进度”
                            ReadBook.openChapter(index)
                        }
                    }
                }
                RoundButton(Icons.Rounded.SkipNext, "下一章", label = "下一章") {
                    if (ReadBook.moveToNextChapter(true)) close() else activity.toastOnUi("已经是最后一章")
                }
            }
        }
        item {
            BoxWithConstraints {
                // 放不下四个时去掉退出：右滑、返回键和菜单最下面都能退出
                val narrow = maxWidth < 198.dp
                ButtonRow {
                    RoundButton(Icons.Rounded.BookmarkAdd, "加书签", size = 42.dp, label = "书签") {
                        addBookmark(activity)
                        close()
                    }
                    RoundButton(
                        if (aloudPlaying) Icons.Rounded.Pause else Icons.Rounded.Headphones,
                        "朗读",
                        size = 42.dp,
                        label = if (aloudPlaying) "暂停" else "朗读",
                    ) {
                        // 一个语音引擎都没有时，点了也不会出声，直接带去选引擎
                        if (!BaseReadAloudService.isRun && aloudHasNoEngine(activity)) {
                            overlays.push { EngineScreen() }
                            return@RoundButton
                        }
                        postEvent(EventBus.MEDIA_BUTTON, true)
                        aloudPlaying = !aloudPlaying
                        close()
                    }
                    if (BaseReadAloudService.isRun) {
                        RoundButton(Icons.Rounded.Tune, "朗读控制", size = 42.dp, label = "控制") {
                            overlays.push { AloudControlScreen(it) }
                        }
                    } else {
                        RoundButton(Icons.Rounded.Timer, "自动翻页", size = 42.dp, label = "自动翻页") {
                            close()
                            activity.autoPage()
                        }
                    }
                    if (!narrow) {
                        RoundButton(Icons.AutoMirrored.Rounded.Logout, "退出阅读", size = 42.dp, label = "退出") {
                            close()
                            activity.finish()
                        }
                    }
                }
            }
        }

        item {
            val pages = ReadBook.curTextChapter?.pageSize ?: 0
            if (pages > 1) {
                ItemCard("本章跳转", trailing = "${ReadBook.durPageIndex + 1} / $pages 页") {
                    overlays.pickPage(pages) {
                        close()
                        ReadBook.skipToPage(it)
                    }
                }
            }
        }

        item { SectionTitle("显示") }
        item {
            version
            StepperCard("字号", "${ReadBookConfig.textSize}", onMinus = {
                if (ReadBookConfig.textSize > 10) {
                    ReadBookConfig.textSize--
                    config(8, 5)
                }
            }, onPlus = {
                if (ReadBookConfig.textSize < 40) {
                    ReadBookConfig.textSize++
                    config(8, 5)
                }
            })
        }
        item {
            version
            StepperCard("行距", "%.1f".format(ReadBookConfig.lineSpacingExtra / 10f), onMinus = {
                if (ReadBookConfig.lineSpacingExtra > 8) {
                    ReadBookConfig.lineSpacingExtra--
                    config(8, 5)
                }
            }, onPlus = {
                if (ReadBookConfig.lineSpacingExtra < 24) {
                    ReadBookConfig.lineSpacingExtra++
                    config(8, 5)
                }
            })
        }
        item {
            version
            val auto = activity.getPrefBoolean(WatchReaderUi.BRIGHTNESS_AUTO, true)
            val percent = AppConfig.readBrightness * 100 / 255
            fun change(delta: Int) {
                val base = if (auto) 50 else percent
                AppConfig.readBrightness = ((base + delta).coerceIn(5, 100) * 255 + 99) / 100
                activity.putPrefBoolean(WatchReaderUi.BRIGHTNESS_AUTO, false)
                WatchReaderUi.applyBrightness(activity)
                version++
            }
            StepperCard("亮度", if (auto) "跟随系统" else "$percent%", onMinus = { change(-10) }, onPlus = { change(10) })
        }
        if (!activity.getPrefBoolean(WatchReaderUi.BRIGHTNESS_AUTO, true).also { version }) {
            item {
                ItemCard("亮度改回跟随系统") {
                    activity.putPrefBoolean(WatchReaderUi.BRIGHTNESS_AUTO, true)
                    WatchReaderUi.applyBrightness(activity)
                    version++
                }
            }
        }
        item {
            version
            ItemCard("配色", trailing = ReadBookConfig.durConfig.name.ifBlank { "默认" }) {
                overlays.pick(
                    "配色",
                    ReadBookConfig.configList.mapIndexed { i, c -> i to c.name.ifBlank { "样式 ${i + 1}" } },
                    ReadBookConfig.styleSelect,
                ) {
                    ReadBookConfig.styleSelect = it
                    config(1, 2, 5)
                    WatchReaderUi.onReaderPageChanged(activity)
                }
            }
        }
        item {
            version
            ItemCard("翻页方式", trailing = PAGE_ANIMS.firstOrNull { it.first == ReadBook.pageAnim() }?.second) {
                overlays.pick("翻页方式", PAGE_ANIMS, ReadBook.pageAnim()) {
                    ReadBook.book?.setPageAnim(-1)
                    ReadBookConfig.pageAnim = it
                    config(13, 8, 5)
                }
            }
        }
        item {
            version
            ItemCard("粗细", trailing = TEXT_WEIGHTS.firstOrNull { it.first == ReadBookConfig.textBold }?.second) {
                overlays.pick("粗细", TEXT_WEIGHTS, ReadBookConfig.textBold) {
                    ReadBookConfig.textBold = it
                    config(8, 9, 6)
                }
            }
        }
        item {
            version
            ItemCard("繁简转换", trailing = CHINESE_MODES.firstOrNull { it.first == AppConfig.chineseConverterType }?.second) {
                overlays.pick("繁简转换", CHINESE_MODES, AppConfig.chineseConverterType) {
                    AppConfig.chineseConverterType = it
                    ChineseUtils.unLoad(*TransType.entries.toTypedArray())
                    config(5)
                }
            }
        }
        item {
            version
            // 十秒以内一秒一档，再往上五秒一档
            val speed = ReadBookConfig.autoReadSpeed
            StepperCard("自动翻页", "每页 $speed 秒", onMinus = {
                ReadBookConfig.autoReadSpeed = (if (speed > 10) speed - 5 else speed - 1).coerceAtLeast(3)
                version++
            }, onPlus = {
                ReadBookConfig.autoReadSpeed = (if (speed >= 10) speed + 5 else speed + 1).coerceAtMost(120)
                version++
            })
        }

        item { SectionTitle("本书") }
        if (book != null && !book.isLocal) {
            item {
                ItemCard("换源", ReadBook.bookSource?.bookSourceName ?: "没有书源") {
                    overlays.push { closeSources ->
                        ChangeSourceScreen(book, closeSources) { source, newBook, toc ->
                            close()
                            activity.changeTo(source, newBook, toc)
                        }
                    }
                }
            }
            item {
                ItemCard("缓存后面的章节", "离线时也能看") {
                    overlays.pickCacheRange(activity, book, ReadBook.durChapterIndex)
                }
            }
            item {
                ItemCard("重新加载本章") {
                    close()
                    postEvent(EventBus.REFRESH_BOOK_CONTENT, true)
                }
            }
        }
        if (book != null && book.isLocalTxt) {
            item {
                ItemCard("目录规则", "章节分得不对时换一条") {
                    overlays.push { TocRuleScreen(activity) { close() } }
                }
            }
        }
        item {
            ItemCard("书内搜索") {
                close()
                activity.openSearchActivity(null)
            }
        }
        item {
            ItemCard("书签") {
                book ?: return@ItemCard
                overlays.push { closeMarks ->
                    BookmarkScreen(book.name, book.author) { mark ->
                        closeMarks()
                        close()
                        ReadBook.openChapter(mark.chapterIndex, mark.chapterPos)
                    }
                }
            }
        }
        item {
            ItemCard("替换净化", "去掉正文里的广告和错字") {
                overlays.push {
                    ReplaceScreen()
                    DisposableEffect(Unit) { onDispose { activity.model.replaceRuleChanged() } }
                }
            }
        }
        if (book != null && !book.isLocal) {
            item {
                ItemCard("书源登录 / 设置") {
                    close()
                    activity.showLogin()
                }
            }
        }
        item {
            ItemCard("更多设置", "排版、选字、动画、按键") {
                overlays.push { ReaderSettingsScreen(activity) { close() } }
            }
        }
        item {
            ItemCard("退出阅读", titleColor = WColors.accent) {
                close()
                activity.finish()
            }
        }
    }

    DisposableEffect(Unit) {
        val old = activity.window.attributes.flags
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (old and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON == 0) {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}

/** 阅读页自己的那一个，不是新建的 */
private val ReadBookActivity.model get() = ViewModelProvider(this)[ReadBookViewModel::class.java]

private val TEXT_WEIGHTS = listOf(0 to "正常", 1 to "粗体", 2 to "细体")

private val CHINESE_MODES = listOf(0 to "关闭", 1 to "繁体转简体", 2 to "简体转繁体")

/** 按进度跳，或者直接输入页码；回调给的是从 0 开始的页序号 */
private fun Overlays.pickPage(pages: Int, onPick: (Int) -> Unit) = push { close ->
    val overlays = LocalOverlays.current
    fun go(page: Int) {
        close()
        onPick(page.coerceIn(0, pages - 1))
    }
    Page("本章共 $pages 页") {
        item {
            ItemCard("输入页码", titleColor = WColors.accent) {
                overlays.number("跳到第几页", pages, "页") { go(it - 1) }
            }
        }
        item { ItemCard("开头") { go(0) } }
        listOf(25, 50, 75).forEach { percent ->
            val page = pages * percent / 100
            if (page in 1 until pages - 1) item { ItemCard("$percent%", trailing = "第 ${page + 1} 页") { go(page) } }
        }
        item { ItemCard("末尾", trailing = "第 $pages 页") { go(pages - 1) } }
    }
}

private val PAGE_ANIMS = listOf(
    PageAnim.slidePageAnim to "左右滑动",
    PageAnim.coverPageAnim to "覆盖",
    PageAnim.simulationPageAnim to "仿真",
    PageAnim.scrollPageAnim to "上下滚动",
    PageAnim.noAnim to "无动画",
)

private fun addBookmark(activity: ReadBookActivity) {
    val book = ReadBook.book ?: return
    val page = ReadBook.curTextChapter?.getPage(ReadBook.durPageIndex) ?: return
    val mark = book.createBookMark().apply {
        chapterIndex = ReadBook.durChapterIndex
        chapterPos = ReadBook.durChapterPos
        chapterName = page.title
        bookText = page.text.trim()
    }
    activity.lifecycleScope.launch(IO) {
        appDb.bookmarkDao.insert(mark)
        activity.toastOnUi("已加书签")
    }
}
