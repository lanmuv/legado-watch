package io.legado.app.watch

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Paint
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
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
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
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.CacheBook
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.changesource.ChangeBookSourceDialog
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
        dialog.context.findActivity()?.let { LegacyScreenAdapter.fitDialog(it, dialog) }
    }

    override fun showReadMenu(activity: ReadBookActivity) {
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
                        ReaderMenu(activity, ::close)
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

/** 顶部时间、底部页码。画在正文圆形排版留出的上下空隙里，不接收触摸 */
@SuppressLint("ViewConstructor")
private class ReaderOverlay(activity: ReadBookActivity) : View(activity) {
    private val density = systemDensity()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 9.5f * density
    }
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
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
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = ReadBookConfig.textColor
        paint.alpha = 140
        val center = width / 2f
        canvas.drawText(timeFormat.format(Date()), center, 14f * density, paint)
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
        item {
            ButtonRow {
                RoundButton(Icons.Rounded.SkipPrevious, "上一章", label = "上一章") {
                    if (ReadBook.moveToPrevChapter(upContent = true, toLast = false)) close() else activity.toastOnUi("已经是第一章")
                }
                RoundButton(Icons.AutoMirrored.Rounded.List, "目录", filled = true, label = "目录", size = 52.dp) {
                    book ?: return@RoundButton
                    overlays.push { closeToc ->
                        TocScreen(book.bookUrl, ReadBook.durChapterIndex) { index ->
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
            ButtonRow {
                RoundButton(
                    if (aloudPlaying) Icons.Rounded.Pause else Icons.Rounded.Headphones,
                    "朗读",
                    size = 42.dp,
                    label = if (aloudPlaying) "暂停" else "朗读",
                ) {
                    postEvent(EventBus.MEDIA_BUTTON, true)
                    aloudPlaying = !aloudPlaying
                    close()
                }
                if (BaseReadAloudService.isRun) {
                    RoundButton(Icons.Rounded.Stop, "停止朗读", size = 42.dp, label = "停止") {
                        ReadAloud.stop(activity)
                        close()
                    }
                } else {
                    RoundButton(Icons.Rounded.Timer, "自动翻页", size = 42.dp, label = "自动翻页") {
                        close()
                        activity.autoPage()
                    }
                }
                RoundButton(Icons.Rounded.BookmarkAdd, "加书签", size = 42.dp, label = "书签") {
                    addBookmark(activity)
                    close()
                }
                RoundButton(Icons.AutoMirrored.Rounded.Logout, "退出阅读", size = 42.dp, label = "退出") {
                    close()
                    activity.finish()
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

        item { SectionTitle("本书") }
        if (book != null && !book.isLocal) {
            item {
                ItemCard("换源", ReadBook.bookSource?.bookSourceName ?: "没有书源") {
                    close()
                    activity.showDialogFragment(ChangeBookSourceDialog(book.name, book.author))
                }
            }
            item {
                ItemCard("缓存后面的章节", "离线时也能看") {
                    val cur = ReadBook.durChapterIndex
                    val last = ReadBook.simulatedChapterSize - 1
                    overlays.pick(
                        "缓存",
                        listOf(20 to "后面 20 章", 100 to "后面 100 章", Int.MAX_VALUE to "后面全部"),
                        null,
                    ) { count ->
                        val end = if (count == Int.MAX_VALUE) last else minOf(cur + count, last)
                        CacheBook.start(activity, book, cur, end)
                        activity.toastOnUi("开始缓存 ${end - cur + 1} 章")
                    }
                }
            }
            item {
                ItemCard("重新加载本章") {
                    close()
                    postEvent(EventBus.REFRESH_BOOK_CONTENT, true)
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
            ItemCard("替换净化规则") {
                close()
                activity.openReplaceRule()
            }
        }
        if (book != null && !book.isLocal) {
            item {
                ItemCard("书源登录") {
                    close()
                    activity.showLogin()
                }
            }
        }
        item {
            ItemCard("更多设置", "手机版的完整选项") {
                close()
                activity.showMoreSetting()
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
