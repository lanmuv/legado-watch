package io.legado.app.watch

import fi.iki.elonen.NanoHTTPD
import java.net.BindException
import java.security.SecureRandom

/**
 * 只提供一个网页的小服务。
 *
 * 不少书源把「切换线路」「书源设置」做成一段 HTML，用 startBrowserAwait 打开，再从网页源代码里读出选择。
 * 这里把同一段 HTML 交给腕上浏览器（[LOCAL]，只有本机能连）或者手机（局域网地址，用户要求时才开），
 * 点「保存到手表」后把改过的源代码传回来，书源脚本得到的内容和在本机浏览器里点 ✓ 一样。
 *
 * 网址里带随机串，只有扫到二维码的设备能打开；[stop] 以后立即失效。它与「网页传书」无关，不会带出那边的接口。
 */
internal class WatchPageServer(
    private val html: String,
    host: String = LOCAL,
    port: Int = 0,
    /** 不为空时能把改过的网页传回来 */
    private val onDone: ((String) -> Unit)? = null,
) : NanoHTTPD(host, port) {

    private val key = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val address = host

    /** 上次有人打开或保存的时间 */
    @Volatile
    var lastUsed = System.nanoTime()
        private set

    val url get() = "http://$address:$listeningPort$PAGE$key"

    fun open() = apply { start(SOCKET_READ_TIMEOUT, true) }

    override fun serve(session: IHTTPSession): Response = when {
        session.uri == PAGE + key && session.method == Method.GET -> {
            lastUsed = System.nanoTime()
            newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
                .apply { addHeader("Cache-Control", "no-store") }
        }
        session.uri == DONE + key && session.method == Method.POST && onDone != null -> {
            lastUsed = System.nanoTime()
            val body = readBody(session)
            if (body == null) {
                newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "bad request")
            } else {
                onDone.invoke(body)
                newFixedLengthResponse("ok")
            }
        }
        else -> newFixedLengthResponse(
            Response.Status.NOT_FOUND,
            "text/html; charset=utf-8",
            "<meta name=viewport content='width=device-width'><h3>页面已失效</h3><p>请在手表上重新打开，再扫一次码。</p>",
        )
    }

    private fun readBody(session: IHTTPSession): String? {
        val length = session.headers["content-length"]?.toIntOrNull() ?: return null
        if (length !in 1..MAX_BODY) return null
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = session.inputStream.read(buffer, offset, length - offset)
            if (read == -1) return null
            offset += read
        }
        return String(buffer, Charsets.UTF_8)
    }

    companion object {
        const val LOCAL = "127.0.0.1"
        private const val PAGE = "/page/"
        private const val DONE = "/done/"
        private const val MAX_BODY = 4 * 1024 * 1024

        /** 固定用一个端口，网页存在浏览器里的数据下次打开还在；被占用时随便换一个 */
        private const val STABLE_PORT = 18763

        /** 订阅源的启动页：没有自己的网址，又要能存数据 */
        fun openStable(html: String): WatchPageServer = try {
            WatchPageServer(html, port = STABLE_PORT).open()
        } catch (_: BindException) {
            WatchPageServer(html).open()
        }
    }
}

/** 在网页底部加上「保存到手表」；提交时先去掉这一条，书源读到的还是原来的结构 */
internal fun withSaveBar(html: String): String {
    // 没有声明按屏幕宽度排版的网页，在手机和手表上字都会小得看不清
    val bar = if (html.contains("viewport", ignoreCase = true)) SAVE_BAR else VIEWPORT + SAVE_BAR
    val at = html.lastIndexOf("</body>", ignoreCase = true)
    return if (at < 0) html + bar else html.substring(0, at) + bar + html.substring(at)
}

/** 从网页内核带回的源代码里去掉 [withSaveBar] 和 [WebBridge] 加的内容 */
internal fun withoutAdded(html: String) = html.replace(ADDED, "")

private const val VIEWPORT = """<meta id="wrist-save-vp" name="viewport" content="width=device-width,initial-scale=1">"""

private val ADDED = Regex(
    """<meta id="wrist-save-vp"[^>]*>|<div id="wrist-save".*?</div>\s*|<script id="wrist-(?:save-js|bridge)">.*?</script>""",
    RegexOption.DOT_MATCHES_ALL,
)

private val SAVE_BAR = """
<div id="wrist-save" style="position:fixed;left:0;right:0;bottom:0;z-index:2147483647;padding:12px 16px calc(12px + env(safe-area-inset-bottom));background:rgba(20,20,20,.92)"><button type="button" style="display:block;width:100%;padding:14px;border:0;border-radius:24px;background:#ffb27a;color:#000;font-size:17px;font-weight:700">保存到手表</button></div>
<script id="wrist-save-js">(function(){
var bar=document.getElementById('wrist-save'),btn=bar.querySelector('button');
document.body.style.paddingBottom='96px';
btn.onclick=function(){
btn.disabled=true;btn.textContent='正在保存…';
var copy=document.documentElement.cloneNode(true);
['wrist-save','wrist-save-js','wrist-save-vp','wrist-bridge'].forEach(function(id){var n=copy.querySelector('#'+id);if(n)n.remove();});
fetch(location.pathname.replace('/page/','/done/'),{method:'POST',headers:{'Content-Type':'text/plain;charset=utf-8'},body:copy.outerHTML})
.then(function(r){if(!r.ok)throw new Error(r.status);btn.textContent='已保存，可以关掉这个页面';})
.catch(function(){btn.disabled=false;btn.textContent='没有连上手表，点此重试';});
};
})();</script>
""".trim()
