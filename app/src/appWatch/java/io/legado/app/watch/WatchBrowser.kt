package io.legado.app.watch

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.RssSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.IntentData
import io.legado.app.help.source.SourceHelp
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.app.help.webView.WebJsExtensions
import io.legado.app.lib.permission.Permissions
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.ui.rss.read.ReadRssActivity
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
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * 打开网页时的中转页。参数与 [WebViewActivity] 相同，手表有网页组件时可以原样转过去；
 * 没有时用另外安装的网页内核（[WebEngine]）打开，或者扫码后在手机上操作。
 *
 * 另有三种用法：带 loginKey 是书源的网页登录，点完成后保存 Cookie；带 rss 是订阅文章，参数与 ReadRssActivity 相同；
 * 带 dialog 是书源脚本弹出的网页（段评等），参数与 BottomWebViewDialog 相同。
 */
open class WatchBrowserActivity : AppCompatActivity() {

    private val overlays = Overlays()
    private val origin get() = intent.getStringExtra("sourceOrigin").orEmpty()

    /** 书源在等结果；否则只是打开看看 */
    private val awaiting get() = intent.getBooleanExtra("sourceVerificationEnable", false)
    private var handedOver = false
    private var autoOpened = false
    private val loginKey get() = intent.getStringExtra("loginKey")

    /** 订阅文章：参数原样来自 ReadRssActivity */
    private val isArticle get() = intent.getBooleanExtra("rss", false)
    /** 书源脚本弹出的网页，例如段评 */
    private val isDialog get() = intent.getBooleanExtra("dialog", false)
    private var heading by mutableStateOf("")

    /** 网页里要用的 java、source、cache 对象，没有用到时是 null */
    private var bridge: WebBridge? = null

    /** 只给本机的浏览器看的网页，页面关闭时一起停 */
    private val servers = CopyOnWriteArrayList<WatchPageServer>()

    /** 书源在等的是哪一次验证 */
    private val request get() = intent.getStringExtra(SourceVerificationHelp.EXTRA_REQUEST)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // 被系统回收过，等结果的脚本已经不在了
            finish()
            return
        }
        intent.restoreLargeTexts()
        if (isDialog && !claimDialog()) {
            finish()
            return
        }
        if (awaiting && !SourceVerificationHelp.onWatchPageOpened(request)) {
            toastOnUi("书源已经不再等这个网页，请重新操作")
            finish()
            return
        }
        heading = intent.getStringExtra("title")?.ifBlank { null } ?: if (isDialog) "书源网页" else "打开网页"
        setContent {
            WatchTheme {
                // 弹窗在打开前要透出下面的正文，底色由 Screen 按情况画
                val background = if (isDialog) Color.Transparent else WColors.background
                Box(Modifier.fillMaxSize().background(background)) {
                    OverlayHost(overlays) {
                        SwipeToClose(enabled = overlays.isEmpty, background = background, onClose = ::finish) { Screen() }
                    }
                }
            }
        }
    }

    /** 浏览器的弹窗盖上来以后，这里的占位就收起来，否则那边关掉时会再露一下 */
    private var covered by mutableStateOf(false)
    private var launched = false
    private val cover = Runnable { covered = true }

    override fun onPause() {
        super.onPause()
        if (launched) window.decorView.postDelayed(cover, COVER_AFTER)
    }

    override fun onResume() {
        super.onResume()
        if (launched) covered = true
    }

    /** 连点几下段评，脚本会要求打开好几次同一个网页，只留第一个，否则关掉一个又弹出一个。网页里再弹的可以叠上去 */
    private fun claimDialog(): Boolean {
        val url = intent.getStringExtra("url").orEmpty()
        val html = intent.getStringExtra("html")
        val nested = intent.getBooleanExtra("nested", false)
        if (dialogs.values.any { (shownUrl, shownHtml) -> shownUrl == url && (!nested || shownHtml == html.hashCode()) }) return false
        dialogs[this] = url to html.hashCode()
        return true
    }

    override fun onDestroy() {
        dialogs.remove(this)
        window.decorView.removeCallbacks(cover)
        bridge?.stop()
        servers.forEach { it.stop() }
        super.onDestroy()
    }

    private fun serve(server: WatchPageServer) = server.also {
        servers += it
        // 准备好之前页面就关掉了
        if (isDestroyed) it.stop()
    }

    /** 在 IO 线程调用 */
    private fun bridge(source: BaseSource): WebBridge = bridge
        ?: WebBridge(source, this, intent.getIntExtra("bookType", 0), onClose = ::finish).open().also { bridge = it }

    override fun finish() {
        // 脚本线程一直在等，不管有没有结果都要答复。等的不是这一页时不能替别的网页答复
        if (!handedOver && SourceVerificationHelp.isWaitingFor(request)) SourceVerificationHelp.checkResult(origin)
        super.finish()
    }

    private fun answer(html: String, url: String) {
        if (SourceVerificationHelp.isWaitingFor(request)) {
            SourceVerificationHelp.setResult(origin, html, url)
        } else if (awaiting) {
            toastOnUi("等得太久，书源已经不再等这个结果，请重新操作")
        }
        finish()
    }

    /** 用系统的网页组件打开 */
    private fun openInSystem() {
        val page = if (isArticle) ReadRssActivity::class.java else WebViewActivity::class.java
        try {
            startActivity(Intent(this, page).putExtras(intent).putExtra(WatchMode.EXTRA_SYSTEM_WEB, true))
        } catch (e: Exception) {
            // 网页内容太大时系统会拒绝。留在这一页，还可以用别的办法打开
            toastOnUi("系统网页组件打不开这个网页：${e.localizedMessage}")
            return
        }
        handedOver = true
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
        /** 在手表上打开设置网页时用这一份，里面带着 java 等对象 */
        val localHtml: String? = html,
        /** 实际打开的网址，与给手机扫的 [link] 不一样时才填；空字符串表示不带网址 */
        val address: String = link,
        val scripts: Boolean = true,
    )

    private suspend fun resolve(): Target = withContext(IO) {
        if (isArticle) return@withContext article()
        if (isDialog) return@withContext runCatching { dialogPage() }.getOrElse { Target(null, "", it.localizedMessage ?: "网页打不开") }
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
            // 与手机版相同：书源自己给的网页才能用这些对象，网站的网页不行
            val bridged = html?.let { page -> source()?.let { bridge(it).browser(page) } ?: page }
            when {
                request.isPost() -> Target(request.getStrResponseAwait(useWebView = false).body.orEmpty(), request.url, headers = headers)
                request.url.startsWith("http", true) ->
                    Target(bridged, if (html == null) request.url else reachable(request.url), headers = headers)
                else -> Target(html, request.url, isSettings = html != null, localHtml = bridged)
            }
        }.getOrElse { Target(null, "", it.localizedMessage ?: "网址无效") }
    }

    /** 读取过程与手机版的网页弹窗相同 */
    private suspend fun dialogPage(): Target {
        val url = intent.getStringExtra("url").orEmpty()
        val preloadJs = intent.getStringExtra("preloadJs")?.ifBlank { null }
        val request = analyze(url)
        val html = intent.getStringExtra("html")
            ?: if (preloadJs == null && request.isSimpleGetRequest()) null else request.getStrResponseAwait().body
        if (html == null) return Target(null, request.url, headers = request.headerMap)
        if (html.isEmpty()) return Target(null, request.url, "网页没有内容")
        val page = source()?.let { bridge(it).dialog(html, preloadJs) } ?: html
        return Target(page, reachable(request.url), headers = request.headerMap)
    }

    /**
     * 书源自己给网页内容时，网址有时只是随手写的假域名。浏览器要先连上网址才能换内容，连不上就打不开，
     * 所以查不到域名时不带网址，直接显示内容。
     */
    private fun reachable(url: String): String {
        val host = Uri.parse(url).host ?: return ""
        val lookup = CompletableFuture.supplyAsync { InetAddress.getAllByName(host).isNotEmpty() }
        return if (runCatching { lookup.get(4, TimeUnit.SECONDS) }.getOrDefault(false)) url else ""
    }

    /** 订阅文章的正文或网址，读取过程与手机版的文章页相同 */
    private suspend fun article(): Target = withContext(Main) {
        val model = ViewModelProvider(this@WatchBrowserActivity)[ReadRssViewModel::class.java]
        val result = CompletableDeferred<Target>()
        val owner = this@WatchBrowserActivity
        model.upTitleData.observe(owner) { if (!it.isNullOrBlank()) heading = it }
        model.contentLiveData.observe(owner) { content ->
            val article = model.rssArticle ?: return@observe
            val source = model.rssSource
            val link = NetworkUtils.getAbsoluteURL(article.origin, article.link).substringBefore("@js")
            lifecycleScope.launch {
                val page = bridged(model.clHtml(content, source?.style), source)
                result.complete(
                    Target(
                        page,
                        link,
                        headers = model.headerMap,
                        address = if (source?.loadWithBaseUrl == false) "" else link,
                        scripts = source?.enableJs != false,
                    ),
                )
            }
        }
        model.urlLiveData.observe(owner) {
            result.complete(Target(null, it.url, headers = it.headerMap, scripts = model.rssSource?.enableJs != false))
        }
        model.htmlLiveData.observe(owner) { html ->
            val source = model.rssSource
            val origin = model.origin.orEmpty()
            lifecycleScope.launch {
                val page = bridged(html, source)
                val scripts = source?.enableJs != false
                val target = if (source?.loadWithBaseUrl != false && origin.startsWith("http", true)) {
                    Target(page, origin, headers = model.headerMap, scripts = scripts)
                } else {
                    // 启动页要存数据，得有个正常的网址，所以由本机的小服务提供
                    val address = withContext(IO) { serve(WatchPageServer.openStable(withScreenWidth(page))).url }
                    Target(null, "", headers = model.headerMap, address = address, scripts = scripts)
                }
                result.complete(target)
            }
        }
        model.initData(intent)
        withTimeoutOrNull(60_000) { result.await() } ?: Target(null, "", "文章读取超时")
    }

    private suspend fun bridged(html: String, source: RssSource?): String = withContext(IO) {
        if (source == null) return@withContext html
        // 关掉了脚本的订阅源，手机版里它的网页也拿不到这些对象
        if (!source.enableJs) return@withContext html
        val page = withScriptAfterLoad(html, source.injectJs)
        if (page.contains(WebJsExtensions.JS_URL)) bridge(source).article(page, source.preloadJs) else page
    }

    /** 用网页内核打开，直到用户点完成或退出 */
    private suspend fun browse(target: Target) {
        // 与手机版相同：默认带着新的 Cookie 重新取一次，不用网页里被脚本改过的内容
        val refetch = target.html == null && intent.getBooleanExtra("refetchAfterSuccess", true)
        val page = WebPage(
            target.address,
            target.html?.let(::withScreenWidth),
            target.headers,
            title = heading,
            scripts = target.scripts,
            needBody = awaiting && !refetch,
            sheet = isDialog,
        )
        launched = true
        val result = WebEngine.browse(this, page)
        if (result == null) {
            // 看完退出就直接回去；书源在等结果时留在这一页，还可以换手机操作
            if (!awaiting && loginKey == null) finish()
            return
        }
        val saved = withContext(IO) {
            result.saveCookies(result.url).also { loginKey?.takeUnless(::isTaskSourceKey)?.let(result::saveCookies) }
        }
        if (loginKey != null) {
            if (!saved) throw NoStackTraceException("没有读到登录状态。请重新打开网页，确认登录好了再点「完成」")
            toastOnUi("登录状态已保存")
        }
        if (!awaiting) return finish()
        if (refetch) {
            val fresh = withContext(IO) {
                analyze(intent.getStringExtra("url").orEmpty()).let { it.getStrResponseAwait(useWebView = false).body.orEmpty() to it.url }
            }
            answer(fresh.first, fresh.second)
        } else {
            answer(withoutAdded(result.body), result.url)
        }
    }

    private suspend fun analyze(url: String) = AnalyzeUrl(
        url,
        source = source(),
        coroutineContext = kotlinx.coroutines.currentCoroutineContext(),
    )

    private fun source(): BaseSource? = if (intent.hasExtra("sourceType")) {
        SourceHelp.getSource(origin, intent.getIntExtra("sourceType", 0))
    } else {
        SourceHelp.getSource(origin)
    }

    @Composable
    private fun Screen() {
        val overlays = LocalOverlays.current
        val scope = rememberCoroutineScope()
        var engineReady by remember { mutableStateOf(WebEngine.isReady()) }
        var opening by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        // 浏览器打开过又退回来，或者打不开：多给一个换系统组件的选择
        var tried by remember { mutableStateOf(false) }
        val hasSystem = remember { WatchMode.hasWebView(this@WatchBrowserActivity) }
        val preferBrowser = remember { WatchPrefs.webInBrowser(this@WatchBrowserActivity) }
        // 两种都能用时按设置选一种，页面上只放一个打开按钮
        val byBrowser = engineReady && (preferBrowser || !hasSystem)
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
                    tried = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    launched = false
                    error = e.localizedMessage ?: "网页打不开"
                } finally {
                    opening = false
                }
            }
        }

        val target by produceState<Target?>(null) {
            val ready = resolve()
            value = ready
            // 能用浏览器就直接打开。设置网页在手机上改更方便，默认留给用户选，由 SettingsPage 处理
            if (byBrowser && !ready.isSettings && ready.error == null) open(ready)
        }
        if (isDialog) {
            if (byBrowser && error.isEmpty() && target?.error == null) {
                KeepScreenOn()
                return SheetPlaceholder(shown = !covered, onClose = ::finish)
            }
            Box(Modifier.fillMaxSize().background(WColors.background))
        }
        Page(heading) {
            val current = target
            if (error.isNotEmpty()) item { Hint(error, WColors.error) }
            // 刚打开、正在忙的时候不熄屏；停在这一页没有事做时照常熄屏
            if (opening || current == null) item {
                KeepScreenOn()
                if (opening) Hint("正在打开…", WColors.accent)
            }
            if (current != null && current.error == null && (byBrowser || !hasSystem)) {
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
                current.isSettings -> item { SettingsPage(current, byBrowser, autoOpen = preferBrowser) { tried = true } }
                loginKey != null -> item { Hint("登录要在手表上进行：打开网页登录好以后，点底部的「完成」") }
                // 书源脚本做出来的网页，手机上打不开
                current.html != null && isDialog || current.link.isEmpty() && (current.html != null || current.address.isNotEmpty()) -> Unit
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
            if (hasSystem && !byBrowser && !isDialog) {
                item { ItemCard("在手表上打开", titleColor = WColors.accent) { openInSystem() } }
            } else if (hasSystem && (tried || error.isNotEmpty()) && loginKey == null && !isDialog) {
                item { ItemCard("换系统网页组件打开", titleColor = WColors.dim) { openInSystem() } }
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
    private fun SettingsPage(target: Target, byBrowser: Boolean, autoOpen: Boolean, onReturn: () -> Unit) {
        val scope = rememberCoroutineScope()
        val link = target.link
        fun onSaved(result: String, message: String?) = runOnUiThread {
            if (isFinishing) return@runOnUiThread
            message?.let { toastOnUi(it) }
            answer(result, link)
        }

        // 在手表上打开的网页只有本机能连，不用联网
        var opening by remember { mutableStateOf(false) }
        fun openLocal() {
            if (opening) return
            opening = true
            scope.launch {
                try {
                    val address = withContext(IO) {
                        serve(WatchPageServer(withSaveBar(target.localHtml.orEmpty())) { onSaved(it, null) }.open()).url
                    }
                    // 点「完成」和点网页里的「保存到手表」一样
                    val page = WebEngine.browse(this@WatchBrowserActivity, WebPage(address, title = heading))
                    if (page != null) answer(withoutAdded(page.body), link)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toastOnUi(e.localizedMessage ?: "网页打不开")
                } finally {
                    opening = false
                }
                onReturn()
            }
        }
        // 只自动打开一次：看完退回来时留在这一页，还可以改用手机
        LaunchedEffect(Unit) {
            if (!byBrowser || !autoOpen || autoOpened) return@LaunchedEffect
            autoOpened = true
            openLocal()
        }

        // 手机要从局域网连过来，用户要求时才开，离开这一页或者太久没人用就关
        var sharing by remember { mutableStateOf(false) }
        var address by remember { mutableStateOf("") }
        // 连上了 Wi-Fi，但是服务没有开起来的原因
        var problem by remember { mutableStateOf("") }
        var expired by remember { mutableStateOf(false) }
        // 手机上用不了 java 等对象，给它的是另一份
        if (sharing) LaunchedEffect(Unit) {
            var server: WatchPageServer? = null
            var host = ""
            // 从点了「用手机操作」算起，一直没连上 Wi-Fi 也会到时间
            var idleSince = System.nanoTime()
            expired = false
            problem = ""
            try {
                while (true) {
                    val current = withContext(IO) { NetworkUtils.getLocalIPAddress().firstOrNull()?.hostAddress.orEmpty() }
                    if (current != host) {
                        server?.stop()
                        server = null
                        host = current
                        if (current.isNotEmpty()) withContext(IO) {
                            runCatching {
                                server = WatchPageServer(withSaveBar(target.html.orEmpty()), current) { onSaved(it, "已收到手机上的设置") }.open()
                            }.onSuccess {
                                problem = ""
                            }.onFailure { problem = it.localizedMessage ?: "没有说明原因" }
                        } else {
                            problem = ""
                        }
                        if (server != null) idleSince = System.nanoTime()
                        // 没开成就当作没连上，下一轮再试
                        if (server == null) host = ""
                        address = server?.url.orEmpty()
                    }
                    if (System.nanoTime() - maxOf(idleSince, server?.lastUsed ?: idleSince) > SHARE_LIMIT) {
                        expired = true
                        break
                    }
                    delay(if (server == null) 1_000 else 5_000)
                }
            } finally {
                address = ""
                sharing = false
                // 稍等一下再关，让手机收到「已保存」
                server?.let { Handler(Looper.getMainLooper()).postDelayed(it::stop, 1500) }
            }
        }
        val askNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) sharing = true else toastOnUi(R.string.local_network_permission_denied)
        }
        fun share() {
            val allowed = Build.VERSION.SDK_INT < 37 ||
                ContextCompat.checkSelfPermission(this, Permissions.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
            if (allowed) sharing = true else askNetwork.launch(Permissions.ACCESS_LOCAL_NETWORK)
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (byBrowser) ItemCard(if (opening) "正在打开…" else "在手表上打开", titleColor = WColors.accent) { openLocal() }
            when {
                !sharing -> {
                    if (expired) Hint("十分钟没有操作，已经关掉手机的连接")
                    ItemCard(if (expired) "重新连接手机" else "用手机操作", "手机和手表连同一个 Wi-Fi，扫码打开") { share() }
                }
                address.isEmpty() && problem.isNotEmpty() -> Hint("手机用的网页没有开起来，正在重试：$problem", WColors.error)
                address.isEmpty() -> Hint("手表没有连上 Wi-Fi，手机打不开设置页。连上后会自动继续。", WColors.error)
                else -> {
                    QrCode(address)
                    Hint("手机连同一个 Wi-Fi 后扫码，改好再点网页底部的「保存到手表」")
                }
            }
            if (sharing) ItemCard("停止连接", titleColor = WColors.dim) { sharing = false }
        }
    }
}

/** 书源脚本弹出的网页（段评等）：盖在正文上的弹窗，和手机版一样。只有窗口是透明的，其余相同 */
class WatchDialogActivity : WatchBrowserActivity()

/** 正开着的弹窗和它们的网址、网页内容。只在主线程用 */
private val dialogs = HashMap<WatchBrowserActivity, Pair<String, Int>>()

/** 从交给浏览器到它画出弹窗，慢的手表要一秒左右 */
private const val COVER_AFTER = 1_500L

/** 浏览器画出弹窗之前的占位，大小、底色和腕上浏览器的 SheetActivity 一样，换过去时看不出接缝 */
@Composable
private fun SheetPlaceholder(shown: Boolean, onClose: () -> Unit) {
    var risen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { risen = true }
    val lowered by animateFloatAsState(if (risen) 0f else 1f, tween(220), label = "sheet")
    if (!shown) return
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(0.18f).pointerInput(Unit) { detectTapGestures { onClose() } })
        Column(
            Modifier
                .fillMaxWidth()
                .weight(0.82f)
                .graphicsLayer { translationY = size.height * lowered }
                .background(Color(0xFF1C1B20), RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.padding(top = 6.dp).size(32.dp, 4.dp).background(Color(0xFF5C5B66), RoundedCornerShape(2.dp)))
            Box(Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp), contentAlignment = Alignment.Center) {
                Text("正在打开…", color = Color.White, fontSize = 13.sp)
            }
            // 那边底部有一排按钮，占屏幕的 15%
            Spacer(Modifier.fillMaxHeight(0.15f / 0.82f))
        }
    }
}

/** 手机这么久没有动静就关掉给它开的服务 */
private const val SHARE_LIMIT = 10 * 60 * 1_000_000_000L

/** 参数里的长文字超过系统限制时会打不开页面，先放在内存里，参数只带一个编号 */
internal fun Intent.stashLargeTexts(): Intent = apply {
    val texts = extras ?: return@apply
    for (key in texts.keySet().toList()) {
        @Suppress("DEPRECATION")
        val text = texts.get(key) as? String ?: continue
        if (text.length > MAX_EXTRA) putExtra(key, STASHED + IntentData.put(UUID.randomUUID().toString(), text))
    }
}

/** 取回 [stashLargeTexts] 放起来的文字。已经被取走（页面重建）时去掉这个参数 */
internal fun Intent.restoreLargeTexts() {
    val texts = extras ?: return
    for (key in texts.keySet().toList()) {
        @Suppress("DEPRECATION")
        val id = (texts.get(key) as? String)?.takeIf { it.startsWith(STASHED) } ?: continue
        val text = IntentData.get<String>(id.removePrefix(STASHED))
        if (text == null) removeExtra(key) else putExtra(key, text)
    }
}

private const val MAX_EXTRA = 64 * 1024
private const val STASHED = "watch-stashed:"

@Composable
internal fun QrCode(text: String) {
    val image by produceState<ImageBitmap?>(null, text) {
        value = withContext(IO) { QRCodeUtils.createQRCode(text, 400)?.asImageBitmap() }
    }
    val current = image ?: return Hint(text)
    // 手机要对着扫，扫的时候不能熄屏
    KeepScreenOn()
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
