package io.legado.app.watch.web

import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import org.json.JSONTokener

internal class PageRequest(
    val id: Int,
    val url: String,
    val html: String?,
    val headers: Map<String, String>,
    val userAgent: String?,
    val cookies: String?,
    val cookieDomain: String?,
    val js: String?,
    val delay: Long,
    val sourceRegex: Regex?,
    val overrideRegex: Regex?,
    val title: String,
    private val replyTo: Messenger,
) {
    var answered = false
        private set

    private fun send(fill: Bundle.() -> Unit) {
        if (answered) return
        answered = true
        val message = Message.obtain(null, Protocol.RESULT)
        message.data = Bundle().apply {
            putInt(Protocol.ID, id)
            fill()
        }
        // 对方已经退出就不用答复了
        runCatching { replyTo.send(message) }
    }

    fun succeed(url: String, body: String, cookies: String?, redirected: Boolean) = send {
        putString(Protocol.URL, url)
        putText(Protocol.BODY, body)
        putString(Protocol.COOKIES, cookies)
        putBoolean(Protocol.REDIRECTED, redirected)
    }

    fun fail(reason: String) = send { putString(Protocol.ERROR, reason) }

    companion object {
        fun from(data: Bundle, replyTo: Messenger): PageRequest {
            val headers = data.getBundle(Protocol.HEADERS)
            return PageRequest(
                id = data.getInt(Protocol.ID),
                url = data.getString(Protocol.URL).orEmpty(),
                html = data.takeText(Protocol.HTML),
                headers = headers?.keySet().orEmpty().associateWith { headers!!.getString(it).orEmpty() },
                userAgent = data.getString(Protocol.USER_AGENT),
                cookies = data.getString(Protocol.COOKIES),
                cookieDomain = data.getString(Protocol.COOKIE_DOMAIN),
                js = data.takeText(Protocol.JS),
                delay = data.getLong(Protocol.DELAY),
                sourceRegex = data.getString(Protocol.SOURCE_REGEX)?.toRegex(),
                overrideRegex = data.getString(Protocol.OVERRIDE_REGEX)?.toRegex(),
                title = data.getString(Protocol.TITLE).orEmpty(),
                replyTo = replyTo,
            )
        }
    }
}

/** 腕上阅读从这里提交要打开的网页。一次只开一个，其余排队：手表内存放不下几个网页 */
class WebService : Service() {

    private val queue = ArrayDeque<PageRequest>()
    private var current: RenderJob? = null

    private val messenger = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            val replyTo = message.replyTo
            when (message.what) {
                Protocol.RENDER -> {
                    val request = PageRequest.from(message.data, replyTo)
                    queue += request
                    next()
                }
                Protocol.OPEN -> {
                    // 页面随后由 PageActivity 打开，按编号来取
                    val request = PageRequest.from(message.data, replyTo)
                    opening[request.id] = request
                    Engine.start(this)
                    val ready = Message.obtain(null, Protocol.READY)
                    ready.data = Bundle().apply { putInt(Protocol.ID, request.id) }
                    runCatching { replyTo.send(ready) }
                }
                Protocol.CANCEL -> {
                    val id = message.data.getInt(Protocol.ID)
                    queue.removeAll { it.id == id }
                    opening.remove(id)
                    PageActivity.closeRequest(id)
                    current?.takeIf { it.request.id == id }?.finish()
                }
            }
            true
        },
    )

    private fun next() {
        if (current != null) return
        val request = queue.removeFirstOrNull() ?: return
        current = RenderJob(this, request) {
            current = null
            next()
        }.also { it.start() }
    }

    override fun onBind(intent: Intent): IBinder {
        manager = applicationContext.getSystemService(ActivityManager::class.java)
        main.removeCallbacks(quit)
        return messenger.binder
    }

    override fun onRebind(intent: Intent) = main.removeCallbacks(quit)

    override fun onUnbind(intent: Intent): Boolean {
        queue.clear()
        current?.finish()
        // 内核常驻要占两百多兆内存，主应用不用了就整个退出
        main.postDelayed(quit, 15_000)
        return true
    }

    companion object {
        internal val opening = HashMap<Int, PageRequest>()
        private var manager: ActivityManager? = null
        private val quit = Runnable { if (!PageActivity.isOpen) exit() }

        private fun exit() {
            // 渲染、崩溃上报等子进程不会跟着主进程退出
            val own = Process.myPid()
            manager?.runningAppProcesses.orEmpty().map { it.pid }.filter { it != own }.forEach(Process::killProcess)
            Process.killProcess(own)
        }
    }
}

/** 后台打开一个网页，等脚本给出结果。时机和重试次数与手机版的 BackstageWebView 保持一致 */
internal class RenderJob(service: WebService, val request: PageRequest, private val onFinish: () -> Unit) {

    private val page = Page(service, request, background = true)
    private var finished = false
    private var retry = 0
    private var scriptError = ""
    private val sniffing = request.sourceRegex != null || request.overrideRegex != null
    private val evaluate = Runnable { evaluate() }

    fun start() {
        page.onError = {
            request.fail(it)
            finish()
        }
        page.onNavigate = { url ->
            (request.overrideRegex?.matches(url) == true).also { if (it) succeed(request.url, url) }
        }
        page.onStop = {
            main.removeCallbacks(evaluate)
            main.postDelayed(evaluate, 100 + request.delay)
        }
        if (request.sourceRegex != null) {
            Engine.onRequest = { url -> if (!finished && request.sourceRegex.matches(url)) succeed(request.url, url) }
        }
        page.open()
    }

    private fun evaluate() {
        if (finished) return
        if (sniffing) {
            // 只是触发网页去加载资源，结果从请求地址里等
            request.js?.takeIf { it.isNotEmpty() }?.let { js -> page.eval(js) { _, _ -> } }
            return
        }
        page.eval(request.js?.ifEmpty { null } ?: OUTER_HTML) { json, error ->
            error?.let { scriptError = "：$it" }
            if (finished) return@eval
            val text = decode(json)
            when {
                !text.isNullOrEmpty() -> succeed(page.url, text)
                retry++ > 30 -> {
                    request.fail("网页脚本没有给出结果$scriptError")
                    finish()
                }
                else -> main.postDelayed(evaluate, minOf(retry * 200L, 1000L))
            }
        }
    }

    private fun succeed(url: String, body: String) {
        if (finished) return
        page.cookies { cookies ->
            request.succeed(url, body, cookies, page.redirected)
            finish()
        }
    }

    fun finish() {
        if (finished) return
        finished = true
        main.removeCallbacks(evaluate)
        page.close()
        onFinish()
    }

    companion object {
        const val OUTER_HTML = "document.documentElement.outerHTML"

        /** 字符串去掉引号和转义，其他类型保持 JSON 原样，null 表示还没有结果 */
        fun decode(json: String): String? {
            if (json == "null") return null
            if (!json.startsWith("\"")) return json
            return JSONTokener(json).nextValue() as? String
        }
    }
}
