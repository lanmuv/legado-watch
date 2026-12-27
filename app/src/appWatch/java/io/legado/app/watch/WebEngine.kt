package io.legado.app.watch

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SharedMemory
import android.system.OsConstants
import io.legado.app.exception.NoStackTraceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import splitties.init.appCtx

/**
 * 另外安装的「腕上浏览器」（单独的 watch-web 项目）提供的网页内核。内核在自己的进程里运行，
 * 这里绑定它的服务、提交网页、等结果。消息的约定与那边的 Protocol.kt 相同，改动时两边一起改。
 * 对方会核对这个应用的包名和签名，换签名或改包名时要在那边登记。
 */
internal object WebEngine {

    const val PACKAGE = "com.wristweb"

    /** 能配合使用的最低版本 */
    private const val MIN_VERSION = 1L

    /** 从 1.2 起能关掉网页脚本、清掉登录，读不到登录状态时也会说明 */
    const val NEW_PROTOCOL = 3L

    /** 没装或者不是同一个开发者的包时返回 null */
    fun installedVersion(): Long? {
        val pm = appCtx.packageManager
        if (pm.checkSignatures(appCtx.packageName, PACKAGE) != PackageManager.SIGNATURE_MATCH) return null
        return runCatching { pm.getPackageInfo(PACKAGE, 0).longVersionCode }.getOrNull()
    }

    fun isReady() = (installedVersion() ?: 0) >= MIN_VERSION

    private val main = Handler(Looper.getMainLooper())
    private val waiting = HashMap<Int, CompletableDeferred<Bundle>>()

    /** 浏览器照做了清除登录的要求以后调用 */
    private val clearing = HashMap<Int, () -> Unit>()
    private var link: Link? = null
    private var nextId = 0

    /**
     * 内核在后台一次只处理一个网页：手表内存放不下几个。排队的时间不算进各自的超时。
     * 显示给用户看的网页只在打开时排队：它可能要很久才关，期间网页自己还会要求后台打开别的网页
     */
    private val turn = Mutex()

    private val receiver = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            val data = message.data
            val key = data.getInt(ID)
            if (message.what == COOKIES_CLEARED) {
                clearing.remove(key)?.invoke()
                return@Handler true
            }
            waiting.remove(if (message.what == READY) -key else key)?.complete(data)
            true
        },
    )

    private class Link : ServiceConnection {
        val remote = CompletableDeferred<Messenger>()

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            remote.complete(Messenger(service))
        }

        override fun onServiceDisconnected(name: ComponentName) = drop("网页内核退出了，可能是内存不够")
        override fun onBindingDied(name: ComponentName) = drop("网页内核退出了")
        override fun onNullBinding(name: ComponentName) = drop("网页内核没有响应")

        fun drop(reason: String) {
            if (link !== this) return
            link = null
            runCatching { appCtx.unbindService(this) }
            val error = NoStackTraceException(reason)
            remote.completeExceptionally(error)
            val lost = waiting.values.toList()
            waiting.clear()
            lost.forEach { it.completeExceptionally(error) }
        }
    }

    private val release = Runnable {
        // 还有网页开着，等它关掉后再重新计时
        if (waiting.isNotEmpty()) return@Runnable
        link?.let {
            link = null
            runCatching { appCtx.unbindService(it) }
        }
    }

    private suspend fun connect(): Messenger {
        main.removeCallbacks(release)
        val current = link ?: Link().also {
            link = it
            warm = false
            val intent = Intent().setClassName(PACKAGE, "$PACKAGE.WebService")
            val bound = runCatching { appCtx.bindService(intent, it, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            if (!bound) it.drop("网页内核启动不了，请重新安装")
        }
        withTimeoutOrNull(20_000) { current.remote.await() }?.let { return it }
        // 不扔掉的话，后面每个网页都会接着等这个没有反应的连接
        current.drop("网页内核启动超时，请再试一次")
        throw NoStackTraceException("网页内核启动超时，请再试一次")
    }

    /** 后台打开网页，返回脚本的结果。[page] 在轮到它时才在 IO 线程调用 */
    suspend fun render(timeout: Long, page: () -> WebPage): WebResult = submit(RENDER, page) { id, _, _ ->
        // 内核刚启动时手表上要好几秒，不算在书源给的时间里
        val answer = withTimeoutOrNull(timeout + if (warm) 0 else 20_000) { waiting.getValue(id).await() }
        warm = true
        answer ?: throw NoStackTraceException("网页加载超时")
    } ?: throw NoStackTraceException("网页没有打开")

    /** 在手表上显示网页。用户点「完成」返回结果，直接退出返回 null */
    suspend fun browse(context: Context, page: WebPage): WebResult? = submit(OPEN, { page }) { id, ready, letOthers ->
        val answer = withTimeoutOrNull(20_000) { ready.await() } ?: throw NoStackTraceException("网页内核启动超时")
        val result = waiting.getValue(id)
        open(context, answer)
        withTimeoutOrNull(OPENING) { result.join() }
        letOthers()
        result.await()
    }

    /** 显示网页的页面不对外开放，只能用内核给的 PendingIntent 打开 */
    @Suppress("DEPRECATION")
    private fun open(context: Context, answer: Bundle) {
        val page = answer.getParcelable<PendingIntent>(PAGE) ?: throw NoStackTraceException("网页内核没有响应，请更新腕上浏览器")
        // 安卓 14 起，启动别的应用给的页面要明确同意用自己的前台身份
        val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        } else {
            null
        }
        context.startIntentSender(page.intentSender, null, 0, 0, 0, options)
    }

    private var warm = false

    private suspend fun submit(
        what: Int,
        page: () -> WebPage,
        wait: suspend (id: Int, ready: CompletableDeferred<Bundle>, letOthers: () -> Unit) -> Bundle,
    ): WebResult? {
        if (!isReady()) throw NoStackTraceException("这个网页要用到网页内核，请到「设置 → 腕上浏览器」里下载安装")
        val version = installedVersion() ?: 0
        // 网页可能有几兆，轮到了再准备，排队时不占内存
        turn.lock()
        var held = true
        fun letOthers() {
            if (held) turn.unlock()
            held = false
        }
        // 从这里起书源再清登录，这次带回来的就不算数了
        val mark = WebCookies.mark()
        var hadCookies = false
        val answer = try {
            val cleared = WebCookies.pending()
            val request = withContext(Dispatchers.IO) {
                val ready = page()
                if (!ready.scripts && version < NEW_PROTOCOL) {
                    throw NoStackTraceException("这个订阅源关掉了网页脚本，要先把腕上浏览器更新到 1.2 才能打开")
                }
                if (mustUpdate(version, cleared, ready.url)) {
                    throw NoStackTraceException("有网站退出了登录，旧版的腕上浏览器里还留着。更新腕上浏览器后才能完成退出登录，再打开网页")
                }
                bundle(ready, cleared)
            }
            hadCookies = !request.getString(COOKIES).isNullOrEmpty()
            withContext(Dispatchers.Main) {
                val id = ++nextId
                val ready = CompletableDeferred<Bundle>()
                var remote: Messenger? = null
                waiting[-id] = ready
                waiting[id] = CompletableDeferred()
                if (cleared.isNotEmpty()) clearing[id] = { WebCookies.onDone(cleared, mark) }
                try {
                    remote = connect()
                    request.putInt(ID, id)
                    try {
                        remote.send(Message.obtain(null, what).apply { data = request; replyTo = receiver })
                    } catch (_: RemoteException) {
                        link?.drop("网页内核退出了")
                        throw NoStackTraceException("网页内核退出了，请再试一次")
                    }
                    request.closeTexts()
                    wait(id, ready, ::letOthers)
                } finally {
                    waiting.remove(-id)
                    clearing.remove(id)
                    request.closeTexts()
                    if (waiting.remove(id) != null) {
                        val cancel = Message.obtain(null, CANCEL).apply { data = Bundle().apply { putInt(ID, id) } }
                        runCatching { remote?.send(cancel) }
                    }
                    // 等启动时被取消也要走到这里，否则连接会一直留着
                    main.removeCallbacks(release)
                    main.postDelayed(release, IDLE)
                }
            }
        } finally {
            letOthers()
        }
        return withContext(Dispatchers.IO) { parse(answer, version, hadCookies, mark) }
    }

    private fun parse(data: Bundle, version: Long, hadCookies: Boolean, mark: Int): WebResult? {
        when (val error = data.getString(ERROR)) {
            null -> Unit
            CANCELLED -> return null
            else -> throw NoStackTraceException(error)
        }
        return WebResult(
            url = data.getString(URL).orEmpty(),
            body = data.takeText(BODY).orEmpty(),
            // 旧版没读到时也给空字符串，分不出来，当作没读到
            cookies = data.getString(COOKIES)?.takeUnless { it.isEmpty() && version < NEW_PROTOCOL },
            redirected = data.getBoolean(REDIRECTED),
            hadCookies = hadCookies,
            mark = mark,
        )
    }

    private fun bundle(page: WebPage, cleared: List<String>) = Bundle().apply {
        putString(URL, page.url)
        putText(HTML, page.html)
        putBundle(HEADERS, Bundle().apply { page.plainHeaders.forEach { (key, value) -> putString(key, value) } })
        putString(USER_AGENT, page.userAgent)
        putString(COOKIES, page.cookies)
        putString(COOKIE_DOMAIN, page.cookieDomain)
        putText(JS, page.js)
        putLong(DELAY, page.delay)
        putString(SOURCE_REGEX, page.sourceRegex)
        putString(OVERRIDE_REGEX, page.overrideRegex)
        putString(TITLE, page.title)
        putStringArrayList(CLEAR_COOKIES, ArrayList(cleared))
        putBoolean(SCRIPTS, page.scripts)
        putBoolean(NEED_BODY, page.needBody)
        putBoolean(SHEET, page.sheet)
    }

    /** 网页源码可能有几兆，超过进程间一次能传的大小，所以放进共享内存 */
    private fun Bundle.putText(key: String, text: String?) {
        val bytes = text?.toByteArray() ?: return
        val memory = SharedMemory.create(null, bytes.size + 1)
        putParcelable(key, memory)
        val buffer = memory.mapReadWrite()
        try {
            buffer.put(bytes)
        } finally {
            SharedMemory.unmap(buffer)
        }
        memory.setProtect(OsConstants.PROT_READ)
    }

    /** 对方收到的是另一份句柄，自己这份不关的话要等垃圾回收 */
    @Suppress("DEPRECATION")
    private fun Bundle.closeTexts() = keySet().toList().forEach { (get(it) as? SharedMemory)?.close() }

    @Suppress("DEPRECATION")
    private fun Bundle.takeText(key: String): String? {
        classLoader = SharedMemory::class.java.classLoader
        return getParcelable<SharedMemory>(key)?.use {
            val buffer = it.mapReadOnly()
            try {
                String(ByteArray(it.size - 1).also(buffer::get))
            } finally {
                SharedMemory.unmap(buffer)
            }
        }
    }

    /** 这么久没有网页要打开就断开，内核随后自己退出，把内存还给系统 */
    private const val IDLE = 20_000L

    /** 显示的网页从打开到开始加载最多要多久，这之前后台打开别的网页会互相干扰 */
    private const val OPENING = 4_000L

    private const val RENDER = 1
    private const val OPEN = 2
    private const val CANCEL = 3
    private const val READY = 11
    private const val COOKIES_CLEARED = 12
    private const val ID = "id"
    private const val PAGE = "page"
    private const val URL = "url"
    private const val HTML = "html"
    private const val HEADERS = "headers"
    private const val USER_AGENT = "ua"
    private const val COOKIES = "cookies"
    private const val COOKIE_DOMAIN = "cookieDomain"
    private const val CLEAR_COOKIES = "clearCookies"
    private const val JS = "js"
    private const val SCRIPTS = "scripts"
    private const val NEED_BODY = "needBody"
    private const val SHEET = "sheet"
    private const val DELAY = "delay"
    private const val SOURCE_REGEX = "sourceRegex"
    private const val OVERRIDE_REGEX = "overrideRegex"
    private const val TITLE = "title"
    private const val BODY = "body"
    private const val ERROR = "error"
    private const val REDIRECTED = "redirected"
    private const val CANCELLED = "cancelled"
}

/**
 * 旧版浏览器不会清登录，也不会说明，打开网页就会把旧的登录又带回来。要清的一直留着，更新以后再清。
 * 本机的网页（书源设置等）不带网站的登录，照常打开。
 */
internal fun mustUpdate(version: Long, cleared: List<String>, url: String) =
    version < WebEngine.NEW_PROTOCOL && cleared.isNotEmpty() && !url.startsWith("http://${WatchPageServer.LOCAL}:")
