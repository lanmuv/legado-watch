package io.legado.app.watch

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.View
import android.view.Window
import android.view.WindowManager

/**
 * 发现应用里新弹出的窗口，不管它是怎么弹出来的。
 *
 * 手机版的弹窗有好几种写法：DialogFragment、提示框、直接 show 的 Dialog、Compose 的 Dialog 和底部面板。
 * 逐个去接总有漏的，漏掉的弹窗在手表上既不能右滑关闭，表冠也滚不动。
 * 系统没有公开的回调，只能替换 WindowManagerGlobal 里登记窗口的列表（LeakCanary 用的也是这个办法）。
 * 取不到时退回原来逐个接入的方式。
 */
internal object DialogWindows {

    /** 自己做的全屏弹窗标上这个，不再按手机弹窗处理 */
    const val OWN = "watchOwnDialog"

    private const val TAG = "DialogWindows"
    private val handler = Handler(Looper.getMainLooper())

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun watch(onDialog: (Window) -> Unit) {
        runCatching {
            val type = Class.forName("android.view.WindowManagerGlobal")
            val global = type.getMethod("getInstance").invoke(null)!!
            val lock = type.getDeclaredField("mLock").apply { isAccessible = true }.get(global)!!
            val field = type.getDeclaredField("mViews").apply { isAccessible = true }
            synchronized(lock) {
                @Suppress("UNCHECKED_CAST")
                val old = field.get(global) as ArrayList<View>
                field.set(global, WatchedList(old) { added(it, onDialog) })
            }
        }.onFailure { Log.w(TAG, "监听不到新窗口", it) }
    }

    private fun added(view: View, onDialog: (Window) -> Unit) {
        // 登记时窗口还没建好，等这一轮执行完；用异步消息是为了赶在第一次绘制之前，不让它先按原尺寸闪一下
        val message = Message.obtain(handler) {
            if (view.isAttachedToWindow || view.parent != null) dialogWindow(view)?.let(onDialog)
        }
        message.isAsynchronous = true
        handler.sendMessage(message)
    }

    /** 只要弹窗：页面、下拉菜单、悬浮窗、提示条都返回 null */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun dialogWindow(view: View): Window? {
        if (view.tag == OWN) return null
        val type = (view.layoutParams as? WindowManager.LayoutParams)?.type
        if (type != WindowManager.LayoutParams.TYPE_APPLICATION) return null
        return runCatching {
            view.javaClass.getDeclaredField("mWindow").apply { isAccessible = true }.get(view) as? Window
        }.getOrNull()
    }

    private class WatchedList(old: Collection<View>, private val onAdd: (View) -> Unit) : ArrayList<View>(old) {
        override fun add(element: View): Boolean = super.add(element).also { onAdd(element) }
    }
}
