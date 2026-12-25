package io.legado.app.watch.web

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.io.File

internal val main = Handler(Looper.getMainLooper())

/** 内核只启动一次，所有回调都在主线程 */
internal object Engine {
    private var runtime: GeckoRuntime? = null
    private var bridge: WebExtension? = null
    private var background: WebExtension.Port? = null
    private var waiting = mutableListOf<() -> Unit>()
    private var waitingBridge = mutableListOf<() -> Unit>()
    private val replies = HashMap<Int, (String?) -> Unit>()
    private var nextId = 0

    /** 网页发出的每个请求地址 */
    var onRequest: ((String) -> Unit)? = null
    var onReplaceFailed: (() -> Unit)? = null

    fun start(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val app = context.applicationContext
        // 手表内存小：所有网页共用一个进程，少留缓存。
        // 允许自动播放：听书类书源要等网页自己去请求音频，才能拿到地址；后台网页由扩展静音
        val config = File(app.filesDir, "gecko.yaml")
        config.writeText(
            """
            prefs:
              dom.ipc.processCount: 1
              dom.ipc.processPrelaunch.enabled: false
              fission.autostart: false
              browser.sessionhistory.max_total_viewers: 0
              browser.cache.memory.capacity: 4096
              media.autoplay.default: 0
              media.autoplay.blocking_policy: 0
              media.preload.default: 2
              media.preload.default.cellular: 2
              security.data_uri.block_toplevel_data_uri_navigations: false
            """.trimIndent(),
        )
        // 网页按至少 320 像素宽设计，手表按原密度只有 230 左右，会挤成一列
        val metrics = app.resources.displayMetrics
        val density = minOf(metrics.density, metrics.widthPixels * PageActivity.VIEW_WIDTH / 320f)
        val settings = GeckoRuntimeSettings.Builder()
            .configFilePath(config.path)
            .displayDensityOverride(density)
            .displayDpiOverride((density * 160).toInt())
            .inputAutoZoomEnabled(false)
            .forceUserScalableEnabled(true)
            .build()
        return GeckoRuntime.create(app, settings).also {
            runtime = it
            it.webExtensionController.ensureBuiltIn("resource://android/assets/bridge/", "bridge@legado.watch").accept { extension ->
                bridge = extension
                extension!!.setMessageDelegate(BackgroundPort, "background")
                val blocks = waitingBridge
                waitingBridge = mutableListOf()
                blocks.forEach { it() }
            }
        }
    }

    /** 扩展装好后执行。这时后台脚本还没运行：内核要等第一个窗口打开之后才启动它 */
    fun whenInstalled(block: () -> Unit) {
        if (bridge != null) block() else waitingBridge += block
    }

    /** 扩展的后台脚本运行起来后执行。必须先打开过窗口，否则一直等不到 */
    fun whenReady(block: () -> Unit) {
        if (background != null) block() else waiting += block
    }

    fun attach(session: GeckoSession, delegate: WebExtension.MessageDelegate) =
        session.webExtensionController.setMessageDelegate(bridge!!, delegate, "page")

    fun ask(type: String, data: JSONObject = JSONObject(), onReply: (String?) -> Unit) {
        val id = ++nextId
        replies[id] = onReply
        background?.postMessage(data.put("type", type).put("id", id))
    }

    private object BackgroundPort : WebExtension.MessageDelegate, WebExtension.PortDelegate {
        override fun onConnect(port: WebExtension.Port) {
            background = port
            port.setDelegate(this)
            val blocks = waiting
            waiting = mutableListOf()
            blocks.forEach { it() }
        }

        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val json = message as? JSONObject ?: return
            when (json.optString("type")) {
                "request" -> onRequest?.invoke(json.optString("url"))
                "replaceFailed" -> onReplaceFailed?.invoke()
                "reply" -> replies.remove(json.optInt("id"))?.invoke(if (json.isNull("result")) null else json.optString("result"))
            }
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (background === port) background = null
        }
    }
}

/** 一个网页。加载完成、出错和跳转都通过回调告知 */
internal class Page(context: Context, private val request: PageRequest, private val background: Boolean) : WebExtension.MessageDelegate, WebExtension.PortDelegate {

    var onStop: ((url: String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    /** 返回 true 表示拦下这次跳转 */
    var onNavigate: ((url: String) -> Boolean)? = null
    var onBackState: ((Boolean) -> Unit)? = null
    var onTitle: ((String) -> Unit)? = null

    var url = request.url
        private set
    var redirected = false
        private set
    var closed = false
        private set

    private val runtime = Engine.start(context)
    private var started = false
    private var port: WebExtension.Port? = null
    private val pending = HashMap<Int, (String, String?) -> Unit>()
    private var nextId = 0

    val session = GeckoSession(
        GeckoSessionSettings.Builder().userAgentOverride(request.userAgent.orEmpty()).suspendMediaWhenInactive(true).build(),
    )

    init {
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, newUrl: String) {
                started = newUrl != "about:blank"
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                // 窗口刚打开时会先加载一次空白页，不算
                if (!closed && started) onStop?.invoke(url)
            }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                newUrl: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                // 直接加载的内容，地址就是内容本身，可能有几兆
                if (newUrl == null || newUrl == "about:blank" || newUrl.startsWith("data:")) return
                url = newUrl
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                onBackState?.invoke(canGoBack)
            }

            override fun onLoadRequest(session: GeckoSession, load: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                if (load.isRedirect) redirected = true
                // 打不开应用自定义的网址（weixin:// 之类）
                val known = SCHEMES.any { load.uri.startsWith(it, true) }
                return if (onNavigate?.invoke(load.uri) == true || !known) GeckoResult.deny() else GeckoResult.allow()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                // 新窗口就在当前页打开
                session.loadUri(uri)
                return null
            }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                if (!closed) onError?.invoke(describe(error))
                return null
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                onTitle?.invoke(title.orEmpty())
            }

            override fun onCrash(session: GeckoSession) {
                onError?.invoke("网页内核崩溃了，可能是内存不够")
            }

            override fun onKill(session: GeckoSession) {
                onError?.invoke("内存不够，网页被系统关掉了")
            }
        }
    }

    fun open() = Engine.whenInstalled {
        if (closed) return@whenInstalled
        Engine.attach(session, this)
        session.open(runtime)
        Engine.whenReady { if (!closed) load() }
    }

    private fun load() {
        val web = request.url.startsWith("http", true)
        val prepare = JSONObject()
            .put("url", request.url)
            .put("sniff", request.sourceRegex != null)
            .put("cookies", request.cookies.takeIf { web })
            .put("domain", request.cookieDomain)
        if (request.html != null && web) prepare.put("html", request.html)
        Engine.onReplaceFailed = { loadData(request.html.orEmpty()) }
        Engine.ask("prepare", prepare) {
            if (closed) return@ask
            if (request.html != null && !web) return@ask loadData(request.html)
            session.load(
                GeckoSession.Loader()
                    .uri(request.url)
                    .additionalHeaders(request.headers)
                    .headerFilter(GeckoSession.HEADER_FILTER_UNRESTRICTED_UNSAFE),
            )
        }
    }

    private fun loadData(html: String) = session.load(GeckoSession.Loader().data(html.toByteArray(), "text/html;charset=utf-8"))

    /** 结果是 JSON；页面还没准备好时返回 "null" */
    fun eval(js: String, onResult: (json: String, error: String?) -> Unit) {
        val target = port ?: return onResult("null", null)
        val id = ++nextId
        pending[id] = onResult
        target.postMessage(JSONObject().put("id", id).put("js", js))
    }

    fun cookies(onResult: (String?) -> Unit) {
        if (!url.startsWith("http", true)) return onResult(null)
        Engine.ask("cookies", JSONObject().put("url", url), onResult)
    }

    fun close() {
        if (closed) return
        closed = true
        Engine.onRequest = null
        Engine.onReplaceFailed = null
        pending.clear()
        if (session.isOpen) session.close()
    }

    override fun onConnect(port: WebExtension.Port) {
        // 内嵌框架里也有一份脚本，只认最外层
        if (!port.sender.isTopLevel) return
        this.port = port
        port.setDelegate(this)
        if (background) port.postMessage(JSONObject().put("mute", true))
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        val json = message as? JSONObject ?: return
        pending.remove(json.optInt("id"))?.invoke(json.optString("result", "null"), json.optString("error").ifEmpty { null })
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (this.port !== port) return
        this.port = null
        // 页面跳走了，之前问的不会再有答复
        val lost = pending.values.toList()
        pending.clear()
        lost.forEach { it("null", null) }
    }

    private companion object {
        val SCHEMES = listOf("http:", "https:", "data:", "about:", "blob:", "javascript:")

        fun describe(error: WebRequestError) = when (error.category) {
            WebRequestError.ERROR_CATEGORY_NETWORK -> "网络不通（${error.code}）"
            WebRequestError.ERROR_CATEGORY_SECURITY -> "网站证书有问题（${error.code}）"
            WebRequestError.ERROR_CATEGORY_URI -> "网址无效（${error.code}）"
            else -> "网页打不开（${error.code}）"
        }
    }
}
