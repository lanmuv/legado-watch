package io.legado.app.watch

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import io.legado.app.constant.PreferKey

/**
 * 手表版启动入口，早于 [io.legado.app.App.onCreate]：
 * 首次启动写入适合手表的默认设置，并注册手表界面。
 */
class WatchInitProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        writeDefaults(ctx)
        skipPhoneHelp(ctx)
        WatchMode.ui = WatchReaderUi
        (ctx.applicationContext as? Application)?.registerActivityLifecycleCallbacks(LegacyScreenAdapter)
        LegacyScreenAdapter.watchDialogs()
        return true
    }

    private fun writeDefaults(ctx: Context) {
        // 与 PreferenceManager.getDefaultSharedPreferences 同名
        val sp = ctx.getSharedPreferences("${ctx.packageName}_preferences", Context.MODE_PRIVATE)
        val edit = sp.edit()
        if (sp.getInt(KEY_DEFAULTS_VERSION, 0) < 1) {
            edit.putString(PreferKey.themeMode, "2") // 深色，OLED 省电
            edit.putBoolean(PreferKey.hideStatusBar, true)
            edit.putBoolean(PreferKey.hideNavigationBar, true)
            edit.putBoolean(PreferKey.textBottomJustify, false)
            edit.putBoolean(PreferKey.shareLayout, true) // 换配色时字号、行距不变
            edit.putString(PreferKey.keepLight, "60") // 阅读时最后一次操作后亮屏 1 分钟
            edit.putInt(PreferKey.threadCount, 6)
            edit.putInt(PreferKey.preDownloadNum, 5)
            edit.putBoolean(PreferKey.readAloudFloatingUi, false)
        }
        if (sp.getInt(KEY_DEFAULTS_VERSION, 0) < 2) {
            edit.putInt(KEY_DEFAULTS_VERSION, 2)
            // 手表熄屏后很快休眠，不保持唤醒的话朗读和听书会断
            listOf(PreferKey.readAloudWakeLock, PreferKey.audioPlayWakeLock)
                .filterNot(sp::contains).forEach { edit.putBoolean(it, true) }
        }
        if (sp.getInt(KEY_DEFAULTS_VERSION, 0) < 3) {
            edit.putInt(KEY_DEFAULTS_VERSION, 3)
            // 手表界面从这一版起跟随主题。没选过主题的，把一直在用的橙色写进去，手机版页面也跟着统一
            if (!sp.contains(PreferKey.cNAccent) && sp.getString(PreferKey.dNThemeName, null).isNullOrBlank()) {
                edit.putString(PreferKey.dNThemeName, WATCH_THEME_NAME)
                edit.putInt(PreferKey.cNAccent, WATCH_ACCENT)
            }
        }
        if (sp.getString(PreferKey.defaultBookTreeUri, null).isNullOrBlank()) {
            // 网页传书的保存位置：应用自己的目录，不需要存储权限
            booksDir(ctx)?.let {
                edit.putString(PreferKey.defaultBookTreeUri, Uri.fromFile(it).toString())
            }
        }
        edit.commit()
    }

    /** 各页面第一次打开会先弹一篇手机版长帮助，标记成已看过；存放位置和键名见 LocalConfig */
    private fun skipPhoneHelp(ctx: Context) {
        val sp = ctx.getSharedPreferences("local_plus", Context.MODE_PRIVATE)
        val missing = HELP_KEYS.filter { sp.getInt(it, 0) < 1 }
        if (missing.isEmpty()) return
        val edit = sp.edit()
        missing.forEach { edit.putInt(it, 1) }
        edit.apply()
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private const val KEY_DEFAULTS_VERSION = "watchDefaultsVersion"
        private val HELP_KEYS = listOf(
            "readHelpVersion",
            "backupHelpVersion",
            "readMenuHelpVersion",
            "bookSourceHelpVersion",
            "webDavBookHelpVersion",
            "ruleHelpVersion",
        )

        fun booksDir(ctx: Context) = ctx.getExternalFilesDir("books")?.apply { mkdirs() }
    }
}
