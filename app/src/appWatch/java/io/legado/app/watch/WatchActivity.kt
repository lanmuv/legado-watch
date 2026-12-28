package io.legado.app.watch

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.legado.app.data.appDb
import io.legado.app.utils.startActivityForBook
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 手表版主界面：书架，其余页面都压在 [Overlays] 里。
 * 继承 AppCompatActivity 是因为书源脚本和手机版弹窗要求这个类型。
 */
class WatchActivity : AppCompatActivity() {

    private val overlays = Overlays()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 只在用户点图标打开时跳转；系统回收后恢复的不算
        if (savedInstanceState == null && WatchPrefs.resumeReading(this)) resumeReading()
        if (savedInstanceState == null) remindUpdate()
        setContent {
            WatchTheme {
                Box(Modifier.fillMaxSize().background(WColors.background)) {
                    OverlayHost(overlays) {
                        SwipeToClose(enabled = overlays.isEmpty, onClose = ::finish) { ShelfScreen() }
                    }
                }
            }
        }
    }

    /** 有新版时提示一次，等用户回到书架再弹，不打断正在做的事 */
    private fun remindUpdate() {
        lifecycleScope.launch {
            val release = WatchUpdater.reminder(this@WatchActivity) ?: return@launch
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { overlays.isEmpty }.first { it }
                if (WatchPrefs.updateSeen(this@WatchActivity) < release.versionCode) {
                    WatchPrefs.setUpdateSeen(this@WatchActivity, release.versionCode)
                    // 再长就把按钮挤出屏幕了，完整的在更新页里看
                    val notes = release.notes.let { if (it.length > 40) it.take(40) + "…" else it }.ifBlank { "可以以后在「设置 → 检查更新」里装" }
                    overlays.confirm("腕上阅读有新版 ${release.versionName}\n$notes", "去更新") { overlays.push { UpdateScreen() } }
                }
            }
        }
    }

    private fun resumeReading() {
        lifecycleScope.launch {
            val book = withContext(IO) {
                val last = appDb.bookDao.flowShelfAll().first().firstOrNull { it.durChapterTitle != null }
                last?.let { appDb.bookDao.getBook(it.bookUrl) }
            }
            if (book != null) startActivityForBook(book)
        }
    }
}
