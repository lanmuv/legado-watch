package io.legado.app.watch

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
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
        setContent {
            WatchTheme {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    OverlayHost(overlays) {
                        SwipeToClose(enabled = overlays.isEmpty, onClose = ::finish) { ShelfScreen() }
                    }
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
