package io.legado.app.watch

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.app.utils.toastOnUi

/** 书源要用户认的图片验证码。参数与 VerificationCodeActivity 相同，书源的脚本一直等到这一页关闭 */
class WatchCaptchaActivity : AppCompatActivity() {

    private val overlays = Overlays()
    private val origin get() = intent.getStringExtra("sourceOrigin").orEmpty()
    private val request get() = intent.getStringExtra(SourceVerificationHelp.EXTRA_REQUEST)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // 被系统回收过，等结果的脚本已经不在了
            finish()
            return
        }
        intent.restoreLargeTexts()
        if (!SourceVerificationHelp.onWatchPageOpened(request)) {
            toastOnUi("书源已经不再等这个验证码，请重新操作")
            finish()
            return
        }
        setContent {
            WatchTheme {
                KeepScreenOn()
                Box(Modifier.fillMaxSize().background(WColors.background)) {
                    OverlayHost(overlays) {
                        SwipeToClose(enabled = overlays.isEmpty, onClose = ::finish) { Screen() }
                    }
                }
            }
        }
    }

    override fun finish() {
        // 没有填就退出也要答复，不能让脚本一直等
        if (SourceVerificationHelp.isWaitingFor(request)) SourceVerificationHelp.checkResult(origin)
        super.finish()
    }

    private fun submit(text: String) {
        val code = text.trim()
        if (code.isEmpty()) return
        if (SourceVerificationHelp.isWaitingFor(request)) {
            SourceVerificationHelp.setResult(origin, code)
        } else {
            toastOnUi("等得太久，书源已经不再等这个结果，请重新操作")
        }
        finish()
    }

    @Composable
    private fun Screen() {
        val overlays = LocalOverlays.current
        var round by remember { mutableIntStateOf(0) }
        var image by remember { mutableStateOf<Bitmap?>(null) }
        var failed by remember { mutableStateOf(false) }
        DisposableEffect(round) {
            image = null
            failed = false
            val target = object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    // 图片归 Glide 管，换一张时可能被收回去，显示用自己的一份
                    image = resource.copy(resource.config ?: Bitmap.Config.ARGB_8888, false)
                }

                override fun onLoadFailed(errorDrawable: Drawable?) {
                    failed = true
                }

                override fun onLoadCleared(placeholder: Drawable?) = Unit
            }
            // 每次都要新的图，不能用缓存；带上书源才有它的请求头和登录状态
            ImageLoader.loadBitmap(this@WatchCaptchaActivity, intent.getStringExtra("imageUrl"))
                .apply(RequestOptions().set(OkHttpModelLoader.sourceOriginOption, origin))
                .diskCacheStrategy(DiskCacheStrategy.NONE)
                .skipMemoryCache(true)
                .into(target)
            onDispose { if (!isDestroyed) Glide.with(this@WatchCaptchaActivity).clear(target) }
        }
        fun input() = overlays.input(TextRequest("验证码", ascii = true, hint = "图片里的内容", onDone = ::submit))

        Page("输入验证码") {
            item { Hint(intent.getStringExtra("sourceName").orEmpty()) }
            item {
                val bitmap = image
                when {
                    bitmap != null -> Image(
                        bitmap.asImageBitmap(),
                        "验证码，点一下放大",
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp, max = 110.dp)
                            .background(Color.White, RoundedCornerShape(10.dp))
                            .clickable { overlays.push { Zoom(bitmap) } }
                            .padding(4.dp),
                        contentScale = ContentScale.Fit,
                    )
                    failed -> Hint("图片没有取到", WColors.error)
                    else -> Hint("正在取图片…")
                }
            }
            item { ActionButton("填写", enabled = image != null, onClick = ::input) }
            item { ItemCard("换一张", "看不清或者没有显示时") { round++ } }
            item { ItemCard("取消", titleColor = WColors.dim) { finish() } }
        }
    }

    /** 全屏看图，双指缩放。放大时右滑是移动图片，用返回键退出 */
    @Composable
    private fun Zoom(bitmap: Bitmap) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap.asImageBitmap(),
                "验证码",
                Modifier.fillMaxSize().padding(16.dp).graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                contentScale = ContentScale.Fit,
            )
        }
    }
}
