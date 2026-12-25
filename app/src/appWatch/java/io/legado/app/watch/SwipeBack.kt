package io.legado.app.watch

import android.app.Activity
import android.app.Dialog
import android.util.Log
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.AbsSeekBar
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
 */
internal class SwipeBack(private val activity: Activity, private val dialog: Dialog?) {

    private enum class State { IDLE, WATCHING, DRAGGING }

    private val slop = ViewConfiguration.get(activity).scaledTouchSlop * 1.5f
    private var state = State.IDLE
    private var downX = 0f
    private var downY = 0f
    private var farthest = 0f
    private var velocity: VelocityTracker? = null

    private val moving: View? get() = dialog?.window?.decorView ?: activity.findViewById(android.R.id.content)
    private val screenWidth get() = activity.resources.displayMetrics.widthPixels

    fun onTouch(event: MotionEvent, base: (MotionEvent) -> Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                state = if (isEnabled()) State.WATCHING else State.IDLE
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
                    dx < -slop || (dy > slop && dy > dx) -> state = State.IDLE
                    dx > slop && dx > dy * 1.5f -> if (canStart()) {
                        state = State.DRAGGING
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        base(cancel)
                        cancel.recycle()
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
            MotionEvent.ACTION_MOVE -> moving?.translationX = dx
            MotionEvent.ACTION_UP -> {
                val speed = velocity?.run {
                    computeCurrentVelocity(1000)
                    xVelocity
                } ?: 0f
                val back = swipeCloses(dx, farthest, screenWidth.toFloat(), speed, 400 * systemDensity())
                if (!back) Log.d(TAG, "右滑未返回 dx=$dx farthest=$farthest speed=$speed")
                settle(back)
            }
            MotionEvent.ACTION_CANCEL -> settle(false)
        }
        return true
    }

    private fun settle(back: Boolean) {
        state = State.IDLE
        velocity?.recycle()
        velocity = null
        val view = moving ?: return
        if (!back) {
            view.animate().translationX(0f).setDuration(160).start()
            return
        }
        view.animate().translationX(screenWidth.toFloat()).setDuration(160).withEndAction {
            @Suppress("DEPRECATION")
            if (dialog != null) dialog.onBackPressed() else activity.onBackPressed()
            // 返回可能只是收起搜索框，或者弹窗不允许取消，页面还在就移回来
            val stillHere = if (dialog != null) dialog.isShowing else !activity.isFinishing
            if (stillHere) view.translationX = 0f
        }.start()
    }

    private fun isEnabled(): Boolean = when {
        dialog != null -> true
        activity is WatchActivity || activity is WatchBrowserActivity -> false // 自己的页面由 SwipeToClose 处理
        activity is ReadBookActivity -> activity.isScroll && activity.bottomDialog == 0 // 左右滑是翻页
        else -> true
    }

    private fun canStart(): Boolean {
        if (dialog == null && downX < screenWidth * EDGE) return true
        // 漫画和视频里横滑有别的用途，只认左边缘
        if (dialog == null && (activity is ReadMangaActivity || activity is VideoPlayerActivity)) return false
        val root = dialog?.window?.decorView ?: activity.window.decorView
        return !scrollsLeft(root)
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
