package io.legado.app.watch

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.DisplayMetrics
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import io.legado.app.BuildConfig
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

    /** 用另外安装的网页内核在后台打开网页，等脚本给出结果。[timeout] 不含内核启动和排队的时间 */
    suspend fun renderWeb(page: WebPage, timeout: Long): WebResult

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

    fun hasWebView(context: Context): Boolean =
        !enabled || context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW)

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

    /** 手机版页面的显示密度；屏幕本来就够宽时返回 null */
    fun legacyDensityDpi(context: Context): Int? {
        if (!enabled) return null
        val metrics = context.resources.displayMetrics
        val shortSide = min(metrics.widthPixels, metrics.heightPixels)
        val dpi = shortSide * DisplayMetrics.DENSITY_DEFAULT / LEGACY_WIDTH_DP
        return dpi.takeIf { it < metrics.densityDpi }
    }
}
