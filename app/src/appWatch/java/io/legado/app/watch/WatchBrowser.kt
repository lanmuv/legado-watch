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
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.legado.app.help.http.CookieStore
import io.legado.app.help.source.SourceHelp
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.service.WebService
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.rss.read.ReadRssViewModel
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.QRCodeUtils
import io.legado.app.utils.isTaskSourceKey
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 打开网页时的中转页。参数与 [WebViewActivity] 相同，手表有网页组件时可以原样转过去；
 * 没有时用另外安装的网页内核（[WebEngine]）打开，或者扫码后在手机上操作。
 *
 * 另有两种用法：带 loginKey 是书源的网页登录，点完成后保存 Cookie；带 rss 是订阅文章，参数与 ReadRssActivity 相同。
 */
class WatchBrowserActivity : AppCompatActivity() {

    private val overlays = Overlays()
    private val origin get() = intent.getStringExtra("sourceOrigin").orEmpty()

    /** 书源在等结果；否则只是打开看看 */
    private val awaiting get() = intent.getBooleanExtra("sourceVerificationEnable", false)
    private var handedOver = false
    private val loginKey get() = intent.getStringExtra("loginKey")

    /** 订阅文章：参数原样来自 ReadRssActivity */
    private val isArticle get() = intent.getBooleanExtra("rss", false)
    private var heading by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // 被系统回收过，等结果的脚本已经不在了
            finish()
            return
        }
        heading = intent.getStringExtra("title")?.ifBlank { null } ?: "打开网页"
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
    private class Target(
        val html: String?,
        val link: String,
        val error: String? = null,
        val headers: Map<String, String> = emptyMap(),
        /** 书源的设置网页，手机上改好能传回来 */
        val isSettings: Boolean = false,
    )

    private suspend fun resolve(): Target = withContext(IO) {
        if (isArticle) return@withContext article()
        val url = intent.getStringExtra("url").orEmpty()
        decodeHtmlUrl(url)?.let { return@withContext Target(it, "", isSettings = true) }
        if (loginKey != null) {
            @Suppress("DEPRECATION", "UNCHECKED_CAST")
            val headers = intent.getSerializableExtra("headers") as? Map<String, String>
            return@withContext Target(null, url, headers = headers.orEmpty())
        }
        runCatching {
            val request = analyze(url)
            val headers = request.headerMap
            val html = intent.getStringExtra("html")?.ifEmpty { null }
            when {
                request.isPost() -> Target(request.getStrResponseAwait(useWebView = false).body.orEmpty(), request.url, headers = headers)
                request.url.startsWith("http", true) -> Target(html, request.url, headers = headers)
                else -> Target(html, request.url, isSettings = html != null)
            }
        }.getOrElse { Target(null, "", it.localizedMessage ?: "网址无效") }
    }

    /** 订阅文章的正文或网址，读取过程与手机版的文章页相同 */
    private suspend fun article(): Target = withContext(Main) {
        val model = ViewModelProvider(this@WatchBrowserActivity)[ReadRssViewModel::class.java]
        val result = CompletableDeferred<Target>()
        val owner = this@WatchBrowserActivity
        model.upTitleData.observe(owner) { if (!it.isNullOrBlank()) heading = it }
        model.contentLiveData.observe(owner) { content ->
            val article = model.rssArticle ?: return@observe
            val link = NetworkUtils.getAbsoluteURL(article.origin, article.link).substringBefore("@js")
            result.complete(Target(model.clHtml(content, model.rssSource?.style), link, headers = model.headerMap))
        }
        model.urlLiveData.observe(owner) { result.complete(Target(null, it.url, headers = it.headerMap)) }
        model.htmlLiveData.observe(owner) { result.complete(Target(it, model.origin.orEmpty(), headers = model.headerMap)) }
        model.initData(intent)
        withTimeoutOrNull(60_000) { result.await() } ?: Target(null, "", "文章读取超时")
    }

    /** 用网页内核打开，直到用户点完成或退出 */
    private suspend fun browse(target: Target) {
        val page = WebPage(target.link, target.html, target.headers, title = heading)
        val result = WebEngine.browse(this, page)
        if (result == null) {
            // 看完退出就直接回去；书源在等结果时留在这一页，还可以换手机操作
            if (!awaiting && loginKey == null) finish()
            return
        }
        withContext(IO) {
            result.cookies?.takeIf { it.isNotEmpty() }?.let { cookies ->
                CookieStore.setCookie(result.url, cookies)
                loginKey?.takeUnless(::isTaskSourceKey)?.let { CookieStore.setCookie(it, cookies) }
            }
        }
        if (loginKey != null) toastOnUi("登录状态已保存")
        if (!awaiting) return finish()
        // 与手机版相同：默认带着新的 Cookie 重新取一次，不用网页里被脚本改过的内容
        if (target.html == null && intent.getBooleanExtra("refetchAfterSuccess", true)) {
            val fresh = withContext(IO) {
                analyze(intent.getStringExtra("url").orEmpty()).let { it.getStrResponseAwait(useWebView = false).body.orEmpty() to it.url }
            }
            answer(fresh.first, fresh.second)
        } else {
            answer(result.body, result.url)
        }
    }

    private suspend fun analyze(url: String) = AnalyzeUrl(
        url,
        source = if (intent.hasExtra("sourceType")) {
            SourceHelp.getSource(origin, intent.getIntExtra("sourceType", 0))
        } else {
            SourceHelp.getSource(origin)
        },
        coroutineContext = kotlinx.coroutines.currentCoroutineContext(),
    )

    @Composable
    private fun Screen() {
        val overlays = LocalOverlays.current
        val scope = rememberCoroutineScope()
        var engineReady by remember { mutableStateOf(WebEngine.isReady()) }
        var opening by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        // 可能刚去装了内核
        LifecycleResumeEffect(Unit) {
            engineReady = WebEngine.isReady()
            onPauseOrDispose {}
        }

        fun open(target: Target) {
            if (opening) return
            opening = true
            error = ""
            scope.launch {
                try {
                    browse(target)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.localizedMessage ?: "网页打不开"
                } finally {
                    opening = false
                }
            }
        }

        val target by produceState<Target?>(null) {
            val ready = resolve()
            value = ready
            // 装了内核就直接打开。设置网页在手机上改更方便，留给用户选
            if (engineReady && !WatchMode.hasWebView(this@WatchBrowserActivity) && !ready.isSettings && ready.error == null) open(ready)
        }
        Page(heading) {
            val current = target
            if (error.isNotEmpty()) item { Hint(error, WColors.error) }
            if (opening) item { Hint("正在打开…", WColors.accent) }
            if (current != null && current.error == null && !WatchMode.hasWebView(this@WatchBrowserActivity)) {
                if (!engineReady) {
                    item {
                        ItemCard("下载腕上浏览器", "装上后就能在手表上打开网页", titleColor = WColors.accent) { overlays.push { WebEngineScreen() } }
                    }
                } else if (!current.isSettings) {
                    item { ItemCard("在手表上打开", titleColor = WColors.accent) { open(current) } }
                }
            }
            when {
                current == null -> item { Hint("正在准备…") }
                current.isSettings -> item { SettingsPage(current.html.orEmpty(), current.link, engineReady) }
                loginKey != null -> item { Hint("登录要在手表上进行：打开网页登录好以后，点底部的「完成」") }
                current.link.startsWith("http", true) -> {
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
    private fun SettingsPage(html: String, link: String, engineReady: Boolean) {
        val scope = rememberCoroutineScope()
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
        // 内核打开的是手表自己的网页服务，和手机上看到的是同一个网页，保存也走同一条路
        fun openLocal() {
            scope.launch {
                val local = Uri.parse(address).port.let { "http://127.0.0.1:$it$path" }
                runCatching { WebEngine.browse(this@WatchBrowserActivity, WebPage(local, title = heading)) }
                    // 点「完成」和点网页里的「保存到手表」一样
                    .onSuccess { page -> if (page != null) answer(withoutSaveBar(page.body), link) }
                    .onFailure { if (it is CancellationException) throw it else toastOnUi(it.localizedMessage ?: "网页打不开") }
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
                    if (engineReady) ItemCard("在手表上打开", titleColor = WColors.accent) { openLocal() }
                }
            }
        }
    }
}

@Composable
internal fun QrCode(text: String) {
    val image by produceState<ImageBitmap?>(null, text) {
        value = withContext(IO) { QRCodeUtils.createQRCode(text, 400)?.asImageBitmap() }
    }
    val current = image ?: return Hint(text)
    Box(Modifier.background(Color.White, RoundedCornerShape(10.dp)).padding(4.dp)) {
        Image(current, "网页二维码", Modifier.size(116.dp))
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
