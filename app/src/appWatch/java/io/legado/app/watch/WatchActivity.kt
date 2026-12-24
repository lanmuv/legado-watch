package io.legado.app.watch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** 手表版主界面：书架，其余页面都压在 [Overlays] 里 */
class WatchActivity : ComponentActivity() {

    private val overlays = Overlays()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            WatchTheme {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    OverlayHost(overlays) { ShelfScreen() }
                }
            }
        }
    }
}
