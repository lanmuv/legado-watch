package io.legado.app.watch

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * 把书源的设置网页交给手机显示。
 *
 * 不少书源把「切换线路」「书源设置」做成一段 HTML，用 startBrowserAwait 打开，再从网页源代码里读出选择。
 * 手表系统可能没有网页组件，就算有，圆屏上也很难点。这里借网页传书的服务把同一段 HTML 发给手机，
 * 手机点「保存到手表」后把改过的源代码传回来，书源脚本得到的内容和在本机浏览器里点 ✓ 一样。
 *
 * 网址里带随机串，只有扫到二维码的设备能打开；页面关闭后立即失效。
 */
internal object WatchPages {

    private class Entry(val html: String, val onDone: (String) -> Unit)

    private const val PAGE = "/watch/page/"
    private const val DONE = "/watch/done/"
    private const val MAX_BODY = 4 * 1024 * 1024
    private val entries = ConcurrentHashMap<String, Entry>()

    /** 返回网页路径 */
    fun publish(html: String, onDone: (String) -> Unit): String {
        val bytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val key = bytes.joinToString("") { "%02x".format(it) }
        entries[key] = Entry(withSaveBar(html), onDone)
        return PAGE + key
    }

    fun remove(path: String) {
        entries.remove(path.removePrefix(PAGE))
    }

    /** 不是这里的网址返回 null，交给原来的网页服务处理 */
    fun serve(session: IHTTPSession): Response? {
        val uri = session.uri
        return when {
            uri.startsWith(PAGE) && session.method == Method.GET -> {
                val entry = entries[uri.removePrefix(PAGE)] ?: return expired()
                NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", entry.html)
                    .apply { addHeader("Cache-Control", "no-store") }
            }
            uri.startsWith(DONE) && session.method == Method.POST -> {
                val entry = entries[uri.removePrefix(DONE)] ?: return expired()
                val body = readBody(session)
                    ?: return NanoHTTPD.newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "bad request")
                entry.onDone(body)
                NanoHTTPD.newFixedLengthResponse("ok")
            }
            else -> null
        }
    }

    private fun expired() = NanoHTTPD.newFixedLengthResponse(
        Response.Status.NOT_FOUND,
        "text/html; charset=utf-8",
        "<meta name=viewport content='width=device-width'><h3>页面已失效</h3><p>请在手表上重新打开，再扫一次码。</p>",
    )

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
