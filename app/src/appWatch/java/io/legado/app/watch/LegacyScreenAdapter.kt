package io.legado.app.watch

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.appcompat.widget.Toolbar
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.ScrollingView
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.base.BaseActivity
import io.legado.app.ui.book.audio.AudioPlayActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.manga.ReadMangaActivity
import io.legado.app.ui.book.read.page.entities.PageDirection
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.ui.login.SourceLoginDialog
import io.legado.app.ui.video.VideoPlayerActivity
import kotlin.math.abs
import kotlin.math.min

/**
 * 让没有重做的手机版页面在圆屏上可用：
 * - 内容整体缩进到圆内，顶栏的返回键和菜单不会落在圆外；
 * - 弹窗限制大小并居中；
 * - 表冠滚动当前可见的列表，阅读页里翻页；
 * - 向右滑返回上一页：手表没有返回键，系统的侧滑返回又和左右翻页冲突，已经关掉。
 */
object LegacyScreenAdapter : Application.ActivityLifecycleCallbacks {

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        activity.window.callback = CrownCallback(activity, activity.window.callback)
        (activity as? FragmentActivity)?.supportFragmentManager
            ?.registerFragmentLifecycleCallbacks(DialogAdapter, true)
    }

    override fun onActivityStarted(activity: Activity) {
        // 全屏内容自己处理圆屏，不缩进
        if (activity is WatchActivity || activity is WatchBrowserActivity || activity is WatchCaptchaActivity || activity is ReadBookActivity ||
            activity is ReadMangaActivity || activity is VideoPlayerActivity || activity is AudioPlayActivity
        ) {
            return
        }
        val content = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val metrics = activity.resources.displayMetrics
        if (!isRoundWindow(activity) || isTranslucent(activity)) return
        val size = min(metrics.widthPixels, metrics.heightPixels)
        val side = (size * SIDE_RATIO).toInt()
        // 宽度取两侧缩进后的弦所在高度，顶栏正好放进圆里
        content.setPadding(side, (size * TOP_RATIO).toInt(), side, (size * BOTTOM_RATIO).toInt())
        content.clipToPadding = true
        // 有些页面不继承 BaseActivity，窗口底色是灰的，缩进后四周会露出一圈灰边
        if (activity !is BaseActivity<*>) content.setBackgroundColor(WColors.background.toArgb())
    }

    /** 只用来弹窗的透明页面：内容是一层半透明的底色，缩进后会在弹窗下面露出一截灰条 */
    private fun isTranslucent(activity: Activity): Boolean {
        // 这两个也用透明主题，但有自己的内容
        if (activity is WebViewActivity || activity is SourceLoginActivity) return false
        val attrs = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
        return attrs.getBoolean(0, false).also { attrs.recycle() }
    }

    private fun isRoundWindow(activity: Activity): Boolean {
        val bounds = android.graphics.Rect()
        activity.windowManager.defaultDisplay.getRectSize(bounds)
        return WatchMode.isRound(bounds.width(), bounds.height())
    }

    /** 正在前台的页面，后台时为 null */
    var foreground: Activity? = null
        private set

    override fun onActivityResumed(activity: Activity) {
        foreground = activity
    }

    override fun onActivityPaused(activity: Activity) {
        if (foreground === activity) foreground = null
    }

    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private const val SIDE_RATIO = 0.10f
    private const val TOP_RATIO = 0.19f
    private const val BOTTOM_RATIO = 0.08f

    private object DialogAdapter : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
            val dialog = (f as? DialogFragment)?.dialog ?: return
            val activity = f.requireActivity()
            if (f is SourceLoginDialog && isRoundWindow(activity)) {
                WatchLogin.adapt(activity, f)
                dialog.window?.let { attachCallback(activity, it) }
            } else {
                dialog.window?.let { fitDialog(activity, it) }
            }
        }
    }

    /** 接管之后弹出的所有弹窗 */
    fun watchDialogs() = DialogWindows.watch { window ->
        // 已经接过的（登录页、长提示等自己调过尺寸的）不再动
        if (window.callback is CrownCallback) return@watch
        val activity = window.context.findActivity() ?: foreground ?: return@watch
        if (!activity.isFinishing && !activity.isDestroyed) fitDialog(activity, window)
    }

    /** 把弹窗限制在圆内、压暗背景，并接上表冠 */
    fun fitDialog(activity: Activity, window: Window) {
        if (!isRoundWindow(activity)) return
        val metrics = activity.resources.displayMetrics
        val maxWidth = (metrics.widthPixels * 0.82f).toInt()
        val maxHeight = (metrics.heightPixels * 0.70f).toInt()
        val lp = window.attributes
        lp.width = if (lp.width in 1..maxWidth) lp.width else maxWidth
        if (lp.height != WindowManager.LayoutParams.WRAP_CONTENT && lp.height !in 1..maxHeight) {
            lp.height = maxHeight
        }
        lp.gravity = Gravity.CENTER
        // 弹窗和正文都是黑底，不压暗就分不清边界
        lp.dimAmount = 0.85f
        window.attributes = lp
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val decor = window.decorView
        // 自适应高度的弹窗要等量出实际高度才知道是否超出
        decor.post {
            trimToolbars(decor)
            if (decor.height > maxHeight) window.setLayout(window.attributes.width, maxHeight)
        }
        attachCallback(activity, window)
    }

    private fun trimToolbars(view: View) {
        if (view is Toolbar) return WatchMode.trimToolbar(view.menu)
        if (view is ViewGroup) for (i in 0 until view.childCount) trimToolbars(view.getChildAt(i))
    }

    fun attachCallback(activity: Activity, window: Window) {
        val base = window.callback ?: return
        if (base !is CrownCallback) window.callback = CrownCallback(activity, base, window)
    }

    /** 在窗口层截获表冠和右滑返回 */
    private class CrownCallback(
        private val activity: Activity,
        private val base: Window.Callback,
        dialog: Window? = null,
    ) : Window.Callback by base {

        private val root: View? = dialog?.decorView
        private val swipe = SwipeBack(activity, dialog)

        private var pageAccumulated = 0f
        private var lastEventTime = 0L
        private var lastPageTime = 0L

        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            val px = Crown.pixels(activity, event) ?: return base.dispatchGenericMotionEvent(event)
            return scroll(px) || base.dispatchGenericMotionEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            // 正在输入时方向键要留给光标
            if (activity.currentFocus is EditText) return base.dispatchKeyEvent(event)
            val px = Crown.pixels(activity, event) ?: return base.dispatchKeyEvent(event)
            return px == 0f || scroll(px) || base.dispatchKeyEvent(event)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean =
            swipe.onTouch(event, base::dispatchTouchEvent)

        private fun scroll(px: Float): Boolean {
            // 手表界面（含阅读页菜单）里的列表优先
            if (root == null && Crown.dispatch(activity, px)) return true
            if (root == null && activity is ReadBookActivity) return turnPage(activity, px)
            val target = findScrollable(root ?: activity.window.decorView) ?: return false
            target.scrollBy(0, px.toInt())
            return true
        }

        /** 表冠转过一格翻一页；连续滚动时限速，避免一下翻过很多页 */
        private fun turnPage(reader: ReadBookActivity, px: Float): Boolean {
            if (reader.isScroll) {
                reader.scrollReader(-px.toInt())
                return true
            }
            val now = SystemClock.uptimeMillis()
            // 停顿后重新累计，上次剩下的零头不算数
            if (now - lastEventTime > 400) pageAccumulated = 0f
            lastEventTime = now
            pageAccumulated += px
            if (abs(pageAccumulated) >= 24 * systemDensity() && now - lastPageTime > 180) {
                reader.turnPage(if (pageAccumulated > 0) PageDirection.NEXT else PageDirection.PREV)
                pageAccumulated = 0f
                lastPageTime = now
            }
            return true
        }

        private fun findScrollable(view: View): View? {
            if (!view.isShown) return null
            val scrollable = view is RecyclerView || view is NestedScrollView || view is ScrollView ||
                view is ScrollingView || view is android.widget.AbsListView || view is android.webkit.WebView
            if (scrollable && (view.canScrollVertically(1) || view.canScrollVertically(-1))) return view
            if (view is ViewGroup) {
                for (i in view.childCount - 1 downTo 0) findScrollable(view.getChildAt(i))?.let { return it }
            }
            return null
        }
    }
}
