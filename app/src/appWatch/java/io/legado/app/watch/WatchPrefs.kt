package io.legado.app.watch

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.MutableState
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
    private const val WEB_IN_BROWSER = "watchWebInBrowser"
    private const val BIG_TEXT = "watchBigText"
    private const val UPDATE_REMINDER = "watchUpdateReminder"
    private const val UPDATE_CHECKED = "watchUpdateChecked"
    private const val UPDATE_SEEN = "watchUpdateSeen"
    private const val KNOWS_LONG_PRESS = "watchKnowsLongPress"

    private var bigTextState: MutableState<Boolean>? = null

    /** 手表界面用大一号的字，不影响正文。界面读了它，改动后会马上重画 */
    fun bigText(ctx: Context): Boolean = bigTextState(ctx).value
    fun setBigText(ctx: Context, value: Boolean) {
        ctx.putPrefBoolean(BIG_TEXT, value)
        bigTextState(ctx).value = value
    }

    private fun bigTextState(ctx: Context) =
        bigTextState ?: mutableStateOf(ctx.getPrefBoolean(BIG_TEXT, false)).also { bigTextState = it }

    /** 有新版时提示 */
    fun updateReminder(ctx: Context): Boolean = ctx.getPrefBoolean(UPDATE_REMINDER, true)
    fun setUpdateReminder(ctx: Context, value: Boolean) = ctx.putPrefBoolean(UPDATE_REMINDER, value)

    /** 上次自动检查更新的时间 */
    fun updateChecked(ctx: Context): Long = ctx.getPrefLong(UPDATE_CHECKED, 0)
    fun setUpdateChecked(ctx: Context, value: Long) = ctx.putPrefLong(UPDATE_CHECKED, value)

    /** 已经提示过的版本号，同一个版本只提示一次 */
    fun updateSeen(ctx: Context): Long = ctx.getPrefLong(UPDATE_SEEN, 0)
    fun setUpdateSeen(ctx: Context, value: Long) = ctx.putPrefLong(UPDATE_SEEN, value)

    /** 在书架上长按过书，不用再提示 */
    fun knowsLongPress(ctx: Context): Boolean = ctx.getPrefBoolean(KNOWS_LONG_PRESS, false)
    fun setKnowsLongPress(ctx: Context) = ctx.putPrefBoolean(KNOWS_LONG_PRESS, true)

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

    /** 网页默认直接用腕上浏览器打开，不先问，也不用系统的网页组件。没设置过时，系统的组件太旧才用浏览器 */
    fun webInBrowser(ctx: Context): Boolean = ctx.getPrefBoolean(WEB_IN_BROWSER, WatchMode.systemWebViewOutdated)
    fun setWebInBrowser(ctx: Context, value: Boolean) = ctx.putPrefBoolean(WEB_IN_BROWSER, value)
}

/** 屏幕真实密度；手机版页面的 Context 密度被调低过，不能用 */
fun systemDensity(): Float = Resources.getSystem().displayMetrics.density
