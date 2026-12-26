package io.legado.app.watch

import java.util.WeakHashMap
import android.view.WindowManager
import android.app.Activity
import android.app.Application
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.bumptech.glide.Glide
import io.legado.app.model.BookCover

/** 跟随当前页面的 ViewModel：页面关闭即清理，再次打开是全新的 */
@Composable
inline fun <reified VM : ViewModel> pageViewModel(): VM {
    val app = LocalContext.current.applicationContext as Application
    val store = remember { ViewModelStore() }
    DisposableEffect(store) { onDispose { store.clear() } }
    return remember {
        ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[VM::class.java]
    }
}

@Composable
fun <T> LiveData<T>.watchAsState(initial: T): State<T> {
    // 数据层常常改完字段再发同一个对象，按「永远不相等」处理才会刷新
    val state = remember(this) { mutableStateOf(value ?: initial, neverEqualPolicy()) }
    DisposableEffect(this) {
        val observer = Observer<T> { state.value = it }
        observeForever(observer)
        onDispose { removeObserver(observer) }
    }
    return state
}

/** 封面；没有封面时显示应用的默认封面 */
@Composable
fun Cover(path: String?, origin: String?, width: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(width, width * 4 / 3)
            .clip(RoundedCornerShape(6.dp))
            .background(WColors.track),
    ) {
        // 路径变了就换一个 ImageView，避免列表复用时闪出别的封面
        key(path, origin) {
            AndroidView(
                modifier = Modifier.size(width, width * 4 / 3),
                factory = { ctx ->
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        BookCover.load(ctx, path, sourceOrigin = origin).into(this)
                    }
                },
                onRelease = { view ->
                    if (view.context.findActivity()?.isDestroyed == false) {
                        Glide.with(view.context).clear(view)
                    }
                },
            )
        }
    }
}

private val awake = WeakHashMap<Activity, Int>()

/** 显示着的时候不熄屏。几处可能同时要求，都不要了才恢复 */
@Composable
internal fun KeepScreenOn(on: Boolean = true) {
    val activity = LocalContext.current.findActivity() ?: return
    if (on) DisposableEffect(activity) {
        fun hold(change: Int) {
            val count = (awake[activity] ?: 0) + change
            awake[activity] = count
            val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            if (count > 0) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
        }
        hold(1)
        onDispose { hold(-1) }
    }
}
