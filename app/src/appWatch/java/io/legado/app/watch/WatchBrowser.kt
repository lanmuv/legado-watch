package io.legado.app.watch

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import io.legado.app.help.source.SourceHelp
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.service.WebService
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.utils.QRCodeUtils
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 书源要求打开网页时的中转页：扫码后在手机上操作。
 * 参数与 [WebViewActivity] 相同，手表有网页组件时可以原样转过去。
 */
class WatchBrowserActivity : AppCompatActivity() {

    private val overlays = Overlays()
    private val origin get() = intent.getStringExtra("sourceOrigin").orEmpty()

    /** 书源在等结果；否则只是打开看看 */
    private val awaiting get() = intent.getBooleanExtra("sourceVerificationEnable", false)
    private var handedOver = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // 被系统回收过，等结果的脚本已经不在了
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            WatchTheme {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    OverlayHost(overlays) {
                        SwipeToClose(enabled = overlays.isEmpty, onClose = ::finish) { Screen() }
                    }
                }
            }
        }
    }

    override fun finish() {
        // 脚本线程一直在等，不管有没有结果都要答复
        if (!handedOver) SourceVerificationHelp.checkResult(origin)
        super.finish()
    }

    private fun answer(html: String, url: String) {
        SourceVerificationHelp.setResult(origin, html, url)
        finish()
    }

    private fun openHere() {
        handedOver = true
        startActivity(Intent(this, WebViewActivity::class.java).putExtras(intent))
        finish()
    }

    /** 要打开的内容：一段网页，或者一个网址 */
    private class Target(val html: String?, val link: String, val error: String? = null)

    private suspend fun resolve(): Target = withContext(IO) {
        val url = intent.getStringExtra("url").orEmpty()
        decodeHtmlUrl(url)?.let { return@withContext Target(it, "") }
        runCatching {
            val request = analyze(url)
            when {
                request.isPost() -> Target(request.getStrResponseAwait(useWebView = false).body.orEmpty(), request.url)
                request.url.startsWith("http", true) -> Target(null, request.url)
                else -> Target(intent.getStringExtra("html"), request.url)
            }
        }.getOrElse { Target(null, "", it.localizedMessage ?: "网址无效") }
    }

    private suspend fun analyze(url: String) = AnalyzeUrl(
        url,
        source = SourceHelp.getSource(origin, intent.getIntExtra("sourceType", 0)),
        coroutineContext = kotlinx.coroutines.currentCoroutineContext(),
    )

    @Composable
    private fun Screen() {
        val target by produceState<Target?>(null) { value = resolve() }
        Page(intent.getStringExtra("title")?.ifBlank { null } ?: "打开网页") {
            val current = target
            when {
                current == null -> item { Hint("正在准备…") }
                current.html != null -> item { SettingsPage(current.html, current.link) }
                current.link.isNotEmpty() -> {
                    item { QrCode(current.link) }
                    item { Hint("手机扫码打开这个网页") }
                    if (awaiting) {
                        item { FinishButton() }
                        item { Hint("网页里的登录状态留在手机上，带不回手表") }
                    }
                }
                else -> item { Hint(current.error ?: "这个网页打不开", WColors.error) }
            }
            if (WatchMode.hasWebView(this@WatchBrowserActivity)) {
                item { ItemCard("在手表上打开", titleColor = WColors.accent) { openHere() } }
            }
        }
    }

    /** 网页在手机上看完后，让书源重新取一次内容 */
    @Composable
    private fun FinishButton() {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        ActionButton(if (busy) "正在读取…" else "手机上已完成", enabled = !busy) {
            busy = true
            scope.launch {
                val url = intent.getStringExtra("url").orEmpty()
                val result = withContext(IO) {
                    runCatching { analyze(url).let { it.getStrResponseAwait(useWebView = false).body.orEmpty() to it.url } }
                }
                result.onSuccess { (html, link) -> answer(html, link) }.onFailure {
                    busy = false
                    toastOnUi("读取失败：${it.localizedMessage}")
                }
            }
        }
    }

    @Composable
    private fun SettingsPage(html: String, link: String) {
        val path = remember {
            WatchPages.publish(html) { result ->
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    toastOnUi("已收到手机上的设置")
                    answer(result, link)
                }
            }
        }
        val startedHere = remember { !WebService.isRun }
        DisposableEffect(path) {
            onDispose {
                WatchPages.remove(path)
                // 稍等一下再停，让手机收到「已保存」
                if (startedHere) window.decorView.postDelayed({ WebService.stop(applicationContext) }, 1500)
            }
        }
        var address by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            if (!WebService.isRun) WebService.start(this@WatchBrowserActivity)
            while (true) {
                address = if (WebService.isRun) WebService.hostAddress else ""
                delay(500)
            }
        }
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        ) {
            when {
                address.isEmpty() -> Hint("正在启动…")
                !address.startsWith("http") -> Hint("手表没有连上 Wi-Fi，手机打不开设置页。连上后会自动继续。", WColors.error)
                else -> {
                    QrCode(address.trimEnd('/') + path)
                    Hint("手机连同一个 Wi-Fi 后扫码，改好再点网页底部的「保存到手表」")
                }
            }
        }
    }

    @Composable
    private fun QrCode(text: String) {
        val image by produceState<ImageBitmap?>(null, text) {
            value = withContext(IO) { QRCodeUtils.createQRCode(text, 400)?.asImageBitmap() }
        }
        val current = image ?: return Hint(text)
        Box(Modifier.background(Color.White, RoundedCornerShape(10.dp)).padding(4.dp)) {
            Image(current, "网页二维码", Modifier.size(116.dp))
        }
    }
}

/** 取出 data:text/html 网址里的网页；不是这种网址返回 null */
private fun decodeHtmlUrl(url: String): String? {
    if (!url.startsWith("data:text/html", true)) return null
    val comma = url.indexOf(',')
    if (comma < 0) return null
    val data = url.substring(comma + 1)
    return if (url.substring(0, comma).endsWith(";base64", true)) {
        runCatching { String(Base64.decode(data.substringBefore(','), Base64.DEFAULT), Charsets.UTF_8) }.getOrNull()
    } else {
        Uri.decode(data)
    }
}
