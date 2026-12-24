package io.legado.app.watch

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * 表冠事件统一换算成「向内容末尾方向」的像素数。
 *
 * 在窗口层截获，不经过 View / Compose 焦点：国产手表系统的焦点分配不可靠，
 * onRotaryScrollEvent 经常收不到事件（腕上 AI 上已验证过）。
 */
object Crown {
    private class Target(val owner: Any, val activity: Activity?, val handler: (Float) -> Unit)

    private val targets = mutableListOf<Target>()

    /** 最近的原始事件，设置页「表冠诊断」用 */
    val log = mutableStateListOf<String>()

    private val keyStep = mapOf(
        KeyEvent.KEYCODE_DPAD_DOWN to 1,
        KeyEvent.KEYCODE_DPAD_UP to -1,
        KeyEvent.KEYCODE_NAVIGATE_NEXT to 1,
        KeyEvent.KEYCODE_NAVIGATE_PREVIOUS to -1,
        KeyEvent.KEYCODE_SYSTEM_NAVIGATION_DOWN to 1,
        KeyEvent.KEYCODE_SYSTEM_NAVIGATION_UP to -1,
    )

    fun register(owner: Any, activity: Activity?, handler: (Float) -> Unit) {
        unregister(owner)
        targets += Target(owner, activity, handler)
    }

    fun unregister(owner: Any) {
        targets.removeAll { it.owner === owner }
    }

    /** 只交给同一个窗口里的列表：后台页面的列表仍然登记着，不能被滚动 */
    fun dispatch(activity: Activity, px: Float): Boolean {
        val target = targets.lastOrNull { it.activity === activity } ?: return false
        target.handler(px)
        return true
    }

    /** 不是表冠 / 滚轮事件时返回 null */
    fun pixels(ctx: Context, ev: MotionEvent): Float? {
        if (ev.action != MotionEvent.ACTION_SCROLL) return null
        val scroll = ev.getAxisValue(MotionEvent.AXIS_SCROLL)
        val vertical = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
        record("滚动 0x${Integer.toHexString(ev.source)} ${"%.2f".format(scroll)} / ${"%.2f".format(vertical)}")
        val raw = when {
            ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER) && scroll != 0f -> scroll
            scroll != 0f -> scroll
            vertical != 0f -> vertical
            else -> return null
        }
        // Android 约定正值 = 向上（往回），取负得到「向末尾」
        return -raw * ViewConfiguration.get(ctx).scaledVerticalScrollFactor * factor(ctx)
    }

    /** 有的表冠按格发方向键；不是表冠按键时返回 null */
    fun pixels(ctx: Context, ev: KeyEvent): Float? {
        val dir = keyStep[ev.keyCode] ?: return null
        if (ev.action != KeyEvent.ACTION_DOWN) return 0f
        record("按键 ${KeyEvent.keyCodeToString(ev.keyCode)}")
        return dir * 48f * systemDensity() * factor(ctx)
    }

    private fun factor(ctx: Context): Float {
        val speed = when (WatchPrefs.crownSpeed(ctx)) {
            0 -> 0.5f
            2 -> 1.8f
            else -> 1f
        }
        return if (WatchPrefs.crownReverse(ctx)) -speed else speed
    }

    private fun record(line: String) {
        log.add(0, line)
        if (log.size > 12) log.removeAt(log.lastIndex)
    }
}

/** 当前页面是否在最上层，决定表冠滚动哪个列表 */
val LocalPageActive = compositionLocalOf { true }

@Composable
fun Modifier.crownScroll(state: ScrollableState, active: Boolean = LocalPageActive.current): Modifier {
    val maxPx = with(LocalDensity.current) { 140.dp.toPx() }
    val current = rememberUpdatedState(state)
    val activity = LocalContext.current.findActivity()
    DisposableEffect(active, activity) {
        val owner = Any()
        if (active) {
            Crown.register(owner, activity) { px -> current.value.dispatchRawDelta(px.coerceIn(-maxPx, maxPx)) }
        }
        onDispose { Crown.unregister(owner) }
    }
    return this
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
