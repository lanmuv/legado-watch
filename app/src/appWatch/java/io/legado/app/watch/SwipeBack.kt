package io.legado.app.watch

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.os.SystemClock
import android.util.Log
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.AbsSeekBar
import androidx.compose.ui.graphics.toArgb
import androidx.core.animation.doOnEnd
import io.legado.app.ui.book.audio.AudioPlayActivity
import io.legado.app.ui.book.manga.ReadMangaActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.video.VideoPlayerActivity
import kotlin.math.abs
import kotlin.math.max

/**
 * 松手时要不要返回：拖过三成宽度，或者快速甩出去。
 *
 * 反悔只看手指有没有明显往回收，不看松手瞬间的速度：抬手时的抖动会让速度估算偶尔变成很大的负值。
 */
internal fun swipeCloses(distance: Float, farthest: Float, width: Float, speed: Float, flick: Float): Boolean {
    if (farthest - distance > width * 0.12f) return false
    return distance > width * 0.3f || (distance > 0f && speed > flick)
}

/**
 * 手机版页面和弹窗的右滑返回，在窗口层识别。
 *
 * 手指下面有还能向左翻的内容（左右分页、横向列表、进度条）时让给它，
 * 但从屏幕左边缘开始的滑动总是返回，保证任何页面都退得出去。
 *
 * [dialog] 为 null 时是 [activity] 自己的页面。
 */
internal class SwipeBack(private val activity: Activity, private val dialog: Window?) {

    private enum class State { IDLE, WATCHING, DRAGGING }

    private val slop = ViewConfiguration.get(activity).scaledTouchSlop * 1.5f
    private var state = State.IDLE
    private var downX = 0f
    private var downY = 0f
    private var farthest = 0f
    private var velocity: VelocityTracker? = null
    private var settling: ValueAnimator? = null

    private val mover: Mover by lazy { if (dialog != null) WindowMover(dialog, screenWidth) else PageMover(activity) }
    private val screenWidth get() = activity.resources.displayMetrics.widthPixels

    fun onTouch(event: MotionEvent, base: (MotionEvent) -> Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                state = if (isEnabled() && settling == null) State.WATCHING else State.IDLE
                downX = event.rawX
                downY = event.rawY
                farthest = 0f
                velocity?.recycle()
                velocity = if (state == State.WATCHING) VelocityTracker.obtain() else null
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (state == State.WATCHING) state = State.IDLE
        }
        if (state == State.IDLE) return base(event)
        velocity?.let { tracker ->
            // 内容会跟着手指移动，速度要按屏幕坐标算
            val screen = MotionEvent.obtain(event)
            screen.setLocation(event.rawX, event.rawY)
            tracker.addMovement(screen)
            screen.recycle()
        }

        if (state == State.WATCHING) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                val dx = event.rawX - downX
                val dy = abs(event.rawY - downY)
                when {
                    // 长按已经生效：接着拖是在选文字或者挪动列表项
                    event.eventTime - event.downTime > ViewConfiguration.getLongPressTimeout() && dx < slop -> state = State.IDLE
                    dx < -slop || (dy > slop && dy > dx) -> state = State.IDLE
                    dx > slop && dx > dy * 1.5f -> if (canStart()) {
                        state = State.DRAGGING
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        base(cancel)
                        cancel.recycle()
                        mover.start()
                    } else {
                        Log.d(TAG, "让给页面内的横向滚动 downX=$downX")
                        state = State.IDLE
                    }
                }
            }
            if (state != State.DRAGGING) return base(event)
        }

        val dx = (event.rawX - downX).coerceAtLeast(0f)
        farthest = max(farthest, dx)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> mover.moveTo(dx)
            MotionEvent.ACTION_UP -> {
                val speed = velocity?.run {
                    computeCurrentVelocity(1000)
                    xVelocity
                } ?: 0f
                val back = swipeCloses(dx, farthest, screenWidth.toFloat(), speed, 400 * systemDensity())
                if (!back) Log.d(TAG, "右滑未返回 dx=$dx farthest=$farthest speed=$speed")
                settle(dx, back)
            }
            MotionEvent.ACTION_CANCEL -> settle(dx, false)
        }
        return true
    }

    private fun settle(from: Float, back: Boolean) {
        state = State.IDLE
        velocity?.recycle()
        velocity = null
        settling = ValueAnimator.ofFloat(from, if (back) screenWidth.toFloat() else 0f).apply {
            duration = 160
            addUpdateListener { mover.moveTo(it.animatedValue as Float) }
            doOnEnd {
                if (back) goBack() else finishSettling()
            }
            start()
        }
    }

    private fun goBack() {
        if (dialog != null) {
            pressBack(dialog)
        } else {
            @Suppress("DEPRECATION")
            activity.onBackPressed()
        }
        // 返回可能只是收起搜索框，或者弹窗不允许取消，页面还在就移回来。
        // Compose 弹窗要等下一次重组才真正关闭，马上判断会误以为还在、闪回来一下
        activity.window.decorView.postDelayed({ finishSettling() }, 120)
    }

    private fun finishSettling() {
        settling = null
        mover.reset()
    }

    private fun isEnabled(): Boolean = when {
        dialog != null -> true
        // 自己的页面由 SwipeToClose 处理
        activity is WatchActivity || activity is WatchBrowserActivity || activity is WatchCaptchaActivity || activity is AudioPlayActivity -> false
        activity is ReadBookActivity -> activity.isScroll && activity.bottomDialog == 0 // 左右滑是翻页
        else -> true
    }

    private fun canStart(): Boolean {
        if (dialog == null && downX < screenWidth * EDGE) return true
        // 漫画和视频里横滑有别的用途，只认左边缘
        if (dialog == null && (activity is ReadMangaActivity || activity is VideoPlayerActivity)) return false
        return !scrollsLeft((dialog ?: activity.window).decorView)
    }

    private fun scrollsLeft(view: View): Boolean {
        if (!view.isShown) return false
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        if (downX < at[0] || downX > at[0] + view.width || downY < at[1] || downY > at[1] + view.height) return false
        if (view is AbsSeekBar || view.canScrollHorizontally(-1)) return true
        return view is ViewGroup && (0 until view.childCount).any { scrollsLeft(view.getChildAt(it)) }
    }

    private companion object {
        const val TAG = "SwipeBack"
        const val EDGE = 0.16f
    }
}

/** 等同于按返回键：弹窗自己的按键监听、不可取消等规则都照常生效 */
private fun pressBack(window: Window) {
    val decor = window.decorView
    val now = SystemClock.uptimeMillis()
    for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
        if (!decor.isAttachedToWindow) return
        decor.dispatchKeyEvent(
            KeyEvent(now, now, action, KeyEvent.KEYCODE_BACK, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM),
        )
    }
}

private interface Mover {
    fun start()
    fun moveTo(x: Float)
    fun reset()
}

/** 页面：移动内容，露出来的地方由窗口底色填满 */
private class PageMover(private val activity: Activity) : Mover {
    private val content: View? get() = activity.findViewById(android.R.id.content)

    override fun start() {
        // 阅读页为了省一次绘制去掉了窗口底色。页面窗口不透明，系统不会替它清空，
        // 移开的地方没人画，每一帧就会留下一条旧画面
        val decor = activity.window.decorView
        if (decor.background == null) decor.setBackgroundColor(WColors.background.toArgb())
    }

    override fun moveTo(x: Float) {
        content?.translationX = x
    }

    override fun reset() {
        content?.translationX = 0f
    }
}

/**
 * 弹窗：移动整个窗口，和系统自带的右滑关闭是同一个办法。
 *
 * 不能移动窗口里的根视图：有的手表不清空它移开后的区域，旧画面会一条条留在屏幕上。
 */
private class WindowMover(private val window: Window, private val screenWidth: Int) : Mover {
    private var startX = 0
    private var startDim = 0f
    private var startFlags = 0
    private var moved = false

    override fun start() {
        val lp = window.attributes
        startX = lp.x
        startDim = lp.dimAmount
        startFlags = lp.flags
        moved = true
        skipMoveAnimation(lp)
        // 允许移到屏幕外面，否则到边上就被系统挡住
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        window.attributes = lp
    }

    override fun moveTo(x: Float) {
        if (!moved || !window.decorView.isAttachedToWindow) return
        val lp = window.attributes
        lp.x = startX + x.toInt()
        lp.dimAmount = startDim * (1f - x / screenWidth).coerceIn(0f, 1f)
        window.attributes = lp
    }

    override fun reset() {
        if (!moved) return
        moved = false
        if (!window.decorView.isAttachedToWindow) return
        val lp = window.attributes
        lp.x = startX
        lp.dimAmount = startDim
        lp.flags = startFlags
        window.attributes = lp
    }

    /** 系统默认会给窗口的每次移动补一段动画，跟手时就会拖在手指后面。取不到这个字段时只是没那么跟手 */
    @SuppressLint("DiscouragedPrivateApi", "SoonBlockedPrivateApi")
    private fun skipMoveAnimation(lp: WindowManager.LayoutParams) {
        runCatching {
            val field = WindowManager.LayoutParams::class.java.getField("privateFlags")
            field.setInt(lp, field.getInt(lp) or PRIVATE_FLAG_NO_MOVE_ANIMATION)
        }
    }

    private companion object {
        const val PRIVATE_FLAG_NO_MOVE_ANIMATION = 0x00000040
    }
}
