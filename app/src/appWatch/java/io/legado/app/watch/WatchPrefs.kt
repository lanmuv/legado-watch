package io.legado.app.watch

import android.content.Context
import android.content.res.Resources
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt

/** 手表版自己的设置项 */
object WatchPrefs {
    private const val CROWN_SPEED = "watchCrownSpeed"
    private const val CROWN_REVERSE = "watchCrownReverse"

    /** 0 慢 1 标准 2 快 */
    fun crownSpeed(ctx: Context): Int = ctx.getPrefInt(CROWN_SPEED, 1)
    fun setCrownSpeed(ctx: Context, value: Int) = ctx.putPrefInt(CROWN_SPEED, value)

    fun crownReverse(ctx: Context): Boolean = ctx.getPrefBoolean(CROWN_REVERSE, false)
    fun setCrownReverse(ctx: Context, value: Boolean) = ctx.putPrefBoolean(CROWN_REVERSE, value)
}

/** 屏幕真实密度；手机版页面的 Context 密度被调低过，不能用 */
fun systemDensity(): Float = Resources.getSystem().displayMetrics.density
