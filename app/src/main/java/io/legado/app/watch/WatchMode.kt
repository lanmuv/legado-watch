package io.legado.app.watch

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.Menu
import android.view.MenuItem
import android.webkit.WebView
import androidx.appcompat.view.menu.MenuItemImpl
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import io.legado.app.BuildConfig
import io.legado.app.data.entities.BaseSource
import io.legado.app.ui.book.audio.AudioPlayActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.toastOnUi
import kotlin.math.abs
import kotlin.math.min

/**
 * 手表版界面的接入点。
 *
 * 界面实现在 appWatch 源集里，启动时由 WatchInitProvider 注册到 [WatchMode.ui]；
 * 主工程只在少数几个位置询问这里，其他渠道 [WatchMode.ui] 恒为 null，行为不变。
 */
interface WatchUi {

    /** 阅读页创建完成：叠加时间/进度等圆屏浮层 */
    fun onReaderCreated(activity: ReadBookActivity)

    /** 替代手机版阅读菜单 */
    fun showReadMenu(activity: ReadBookActivity)

    /** 阅读进度或章节变化 */
    fun onReaderPageChanged(activity: ReadBookActivity)

    /** 替代手机版的书内搜索页。[word] 为空时让用户输入 */
    fun openContentSearch(activity: ReadBookActivity, word: String?)

    /** 听书页创建完成：盖上圆屏播放界面 */
    fun onAudioCreated(activity: AudioPlayActivity)

    /** 提示框已显示：收进圆内 */
    fun onDialogShown(dialog: Dialog)

    /** 书源要求打开网页。返回 true 表示已处理，[config] 填写与 WebViewActivity 相同的参数 */
    fun openWebPage(context: Context, url: String, config: Intent.() -> Unit): Boolean

    /** 书源脚本的网页弹窗：[html] 代替 [url] 的内容，[preloadJs] 在网页自己的脚本之前执行 */
    fun openDialogPage(
        context: Context,
        sourceKey: String,
        bookType: Int,
        url: String,
        html: String?,
        preloadJs: String?,
        title: String?,
    )

    /** 用户要求网页默认用浏览器打开，而且浏览器已经装好 */
    fun prefersBrowser(context: Context): Boolean

    /**
     * 用另外安装的网页内核在后台打开网页，等脚本给出结果。[timeout] 不含内核启动和排队的时间。
     * [source] 不为空时，网页里能用它的 java、source、cache 对象
     */
    suspend fun renderWeb(page: WebPage, timeout: Long, source: BaseSource? = null): WebResult

    /** 网页服务收到的请求；不是手表页面的返回 null */
    fun serveWeb(session: IHTTPSession): Response?

    /** 书源脚本的提示。返回 true 表示内容太长、已改用页面显示 */
    fun showNotice(title: String, text: String): Boolean
}

object WatchMode {

    const val FLAVOR = "appWatch"

    /** 手机版页面在手表上按这个宽度（dp）排版，靠缩小密度放下原有布局 */
    private const val LEGACY_WIDTH_DP = 300

    val enabled: Boolean = BuildConfig.FLAVOR == FLAVOR

    @JvmStatic
    var ui: WatchUi? = null

    fun hasWebView(context: Context): Boolean = !enabled || systemWebView(context.applicationContext ?: context)

    private var systemWebView: Boolean? = null

    /** 有的手表声明了网页功能，系统里却没有能用的网页组件，所以两样都要查 */
    private fun systemWebView(context: Context): Boolean = systemWebView ?: run {
        val declared = context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW)
        val present = declared && runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false)
        present.also { systemWebView = it }
    }

    /**
     * 不少手表自带的网页组件停在好几年前，新一点的网页（很多书源的段评就是）在里面脚本报错、显示加载失败。
     * 这种手表默认改用腕上浏览器。
     */
    val systemWebViewOutdated: Boolean by lazy {
        val version = runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        enabled && isOutdated(version)
    }

    internal fun isOutdated(version: String?): Boolean =
        (version?.substringBefore('.')?.toIntOrNull() ?: return false) < MIN_WEBVIEW

    /** 2021 年初的版本，常用的新语法到这时基本齐了 */
    private const val MIN_WEBVIEW = 88

    /**
     * 手表系统可能没有网页组件，这时创建 WebView 会直接闪退。
     * 没有时返回 true，调用方不再创建 WebView。[url] 不为空就改由手表的网页页面打开，否则提示一声。
     */
    fun webViewMissing(context: Context, url: String? = null, config: Intent.() -> Unit = {}): Boolean {
        if (hasWebView(context)) return false
        if (url.isNullOrEmpty()) {
            context.toastOnUi("这块手表的系统没有网页组件，这里的网页显示不了")
        } else {
            ui?.openWebPage(context, url) {
                putExtra("url", url)
                config()
            }
        }
        return true
    }

    /**
     * 打开网址的页面先问这里。系统没有网页组件，或者用户选了默认用腕上浏览器时，改由手表的网页页面打开并返回 true。
     * [intent] 是那个页面收到的参数，带 [EXTRA_SYSTEM_WEB] 时说明用户就是要用系统的网页组件。
     */
    fun opensPage(context: Context, url: String?, intent: Intent? = null, config: Intent.() -> Unit): Boolean {
        if (!hasWebView(context)) return webViewMissing(context, url, config)
        if (url.isNullOrEmpty() || intent?.getBooleanExtra(EXTRA_SYSTEM_WEB, false) == true) return false
        val watch = ui?.takeIf { it.prefersBrowser(context) } ?: return false
        return watch.openWebPage(context, url) {
            putExtra("url", url)
            config()
        }
    }

    /** 网页弹窗（段评等）改由手表的网页页面显示时返回 true，[args] 是弹窗收到的参数 */
    fun opensDialogPage(context: Context, args: Bundle): Boolean {
        val watch = ui ?: return false
        if (hasWebView(context) && !watch.prefersBrowser(context)) return false
        watch.openDialogPage(
            context,
            sourceKey = args.getString("sourceKey").orEmpty(),
            bookType = args.getInt("bookType"),
            url = args.getString("url").orEmpty(),
            html = args.getString("html"),
            preloadJs = args.getString("preloadJs"),
            title = args.getString("title"),
        )
        return true
    }

    const val EXTRA_SYSTEM_WEB = "watchSystemWeb"

    /**
     * 占满一行的图片（如章末评论）在手表上几乎铺满屏幕，点它的左右两侧仍然翻页，只有中间算点图片
     */
    fun turnsPageOnImage(x: Float, imageWidth: Float, viewWidth: Int): Boolean = enabled &&
        imageWidth > viewWidth / 2f &&
        (x < viewWidth * 0.3f || x > viewWidth * 0.7f)

    /**
     * 按窗口形状判断圆屏：圆屏手表的窗口是正方形。
     * 不用 Configuration.isScreenRound，部分国产系统没有正确上报。
     */
    fun isRound(width: Int, height: Int): Boolean = enabled &&
        width > 0 &&
        height > 0 &&
        abs(width - height) <= min(width, height) / 20

    /** 圆屏顶栏放不下几个图标，标题和搜索框会被挤没：只留一个，其余收进「⋮」 */
    @SuppressLint("RestrictedApi")
    fun trimToolbar(menu: Menu) {
        if (!enabled) return
        val items = (0 until menu.size()).map(menu::getItem).filter { it.isVisible }
        val shown = items.filter { (it as? MenuItemImpl)?.requiresActionButton() == true }
        // 带搜索框的先留，其次是图标；写成文字的最占地方
        val keep = shown.firstOrNull { it.actionView != null } ?: shown.firstOrNull { it.icon != null }
        val moved = shown.count { it !== keep && it.actionView == null }
        // 没有「⋮」时，收一个进去省不出地方
        if (moved == 0 || (moved == 1 && items.size == shown.size)) return
        shown.forEach { if (it !== keep && it.actionView == null) it.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER) }
    }

    /** 手机版页面的显示密度；屏幕本来就够宽时返回 null */
    fun legacyDensityDpi(context: Context): Int? {
        if (!enabled) return null
        val metrics = context.resources.displayMetrics
        val shortSide = min(metrics.widthPixels, metrics.heightPixels)
        val dpi = shortSide * DisplayMetrics.DENSITY_DEFAULT / LEGACY_WIDTH_DP
        return dpi.takeIf { it < metrics.densityDpi }
    }
}
