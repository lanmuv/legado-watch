package io.legado.app.watch

import android.content.Context
import android.content.res.Resources
import io.legado.app.data.entities.BookGroup
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.getPrefLong
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.putPrefLong

/** 手表版自己的设置项 */
object WatchPrefs {
    private const val CROWN_SPEED = "watchCrownSpeed"
    private const val CROWN_REVERSE = "watchCrownReverse"
    private const val SHELF_SORT = "watchShelfSort"
    private const val SHELF_GROUP = "watchShelfGroup"
    private const val RESUME_READING = "watchResumeReading"

    /** 0 慢 1 标准 2 快 */
    fun crownSpeed(ctx: Context): Int = ctx.getPrefInt(CROWN_SPEED, 1)
    fun setCrownSpeed(ctx: Context, value: Int) = ctx.putPrefInt(CROWN_SPEED, value)

    fun crownReverse(ctx: Context): Boolean = ctx.getPrefBoolean(CROWN_REVERSE, false)
    fun setCrownReverse(ctx: Context, value: Boolean) = ctx.putPrefBoolean(CROWN_REVERSE, value)

    fun shelfSort(ctx: Context): Int = ctx.getPrefInt(SHELF_SORT, 0)
    fun setShelfSort(ctx: Context, value: Int) = ctx.putPrefInt(SHELF_SORT, value)

    fun shelfGroup(ctx: Context): Long = ctx.getPrefLong(SHELF_GROUP, BookGroup.IdAll)
    fun setShelfGroup(ctx: Context, value: Long) = ctx.putPrefLong(SHELF_GROUP, value)

    /** 打开应用时直接回到上次读的书 */
    fun resumeReading(ctx: Context): Boolean = ctx.getPrefBoolean(RESUME_READING, false)
    fun setResumeReading(ctx: Context, value: Boolean) = ctx.putPrefBoolean(RESUME_READING, value)
}

/** 屏幕真实密度；手机版页面的 Context 密度被调低过，不能用 */
fun systemDensity(): Float = Resources.getSystem().displayMetrics.density
