package io.legado.app.watch

import android.webkit.JavascriptInterface
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fi.iki.elonen.NanoHTTPD
import io.legado.app.data.entities.BaseSource
import io.legado.app.help.WebCacheManager
import io.legado.app.help.webView.WebJsExtensions
import io.legado.app.help.webView.WebJsExtensions.Companion.JSBridgeResult
import io.legado.app.help.webView.WebJsExtensions.Companion.JS_INJECTION
import io.legado.app.help.webView.WebJsExtensions.Companion.JS_INJECTION2
import io.legado.app.help.webView.WebJsExtensions.Companion.JS_URL
import io.legado.app.help.webView.WebJsExtensions.Companion.nameCache
import io.legado.app.help.webView.WebJsExtensions.Companion.nameJava
import io.legado.app.help.webView.WebJsExtensions.Companion.nameSource
import io.legado.app.utils.GSON
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method as JavaMethod
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 让腕上浏览器里的网页也能用阅读提供的 `java`、`source`、`cache` 对象。
 *
 * 段评、书源设置这类网页靠它们取数据。系统的 WebView 可以直接把对象交给网页，腕上浏览器在另一个应用里，做不到。
 * 这里在本机开一个只有这个网页知道地址的小服务，网页里放一份同名的对象，每次调用都转成一次请求，
 * 由同一个 [WebJsExtensions] 执行。能调用的方法与 WebView 相同：只有标了 [JavascriptInterface] 的。
 */
internal class WebBridge(
    source: BaseSource,
    private val activity: AppCompatActivity?,
    bookType: Int = 0,
    private val onClose: () -> Unit = {},
) : NanoHTTPD("127.0.0.1", 0) {

    private val path = "/" + ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** 异步调用的编号 → 有没有成功，结果本身在缓存里 */
    private val waiting = ConcurrentHashMap<String, CompletableFuture<Boolean>>()

    private inner class Extensions(source: BaseSource, bookType: Int) : WebJsExtensions(source, activity, null, bookType) {
        override fun deliver(id: String, success: Boolean) {
            waiting[id]?.complete(success)
        }

        /** 网页显示时这个应用的页面在后台，弹不出对话框，所以再开一个网页 */
        @JavascriptInterface
        override fun showBrowser(url: String, html: String?, preloadJs: String?, config: String?) {
            val context = activity ?: return
            val from = getSource() ?: return
            WatchReaderUi.openDialogPage(context, from.getKey(), this.bookType, url, html, preloadJs, null)
        }
    }

    private val targets: Map<String, Any> = mapOf(
        "java" to Extensions(source, bookType),
        "source" to source,
        "cache" to WebCacheManager,
    )

    private val methods: Map<String, Map<String, List<JavaMethod>>> = targets.mapValues { (_, target) -> webMethods(target.javaClass) }

    fun open() = apply { start(SOCKET_READ_TIMEOUT, true) }

    override fun stop() {
        super.stop()
        waiting.values.forEach { it.complete(false) }
    }

    override fun serve(session: IHTTPSession): Response {
        val body = if (session.uri == path) readBody(session) else null
        val answer = when {
            body != null -> answer(body)
            session.uri == path && session.method == Method.OPTIONS -> ""
            else -> return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", answer).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Access-Control-Allow-Private-Network", "true")
            addHeader("Cache-Control", "no-store")
        }
    }

    private fun readBody(session: IHTTPSession): String? {
        if (session.method != Method.POST) return null
        val length = session.headers["content-length"]?.toIntOrNull()?.takeIf { it in 1..MAX_BODY } ?: return null
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = session.inputStream.read(bytes, offset, length - offset)
            if (read < 0) return null
            offset += read
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun answer(body: String): String {
        val result = JsonObject()
        try {
            val call = JsonParser.parseString(body).asJsonObject
            val name = call["m"].asString
            val args = call["a"].asJsonArray
            val owner = call["o"].asString
            val value = when {
                owner == "page" -> JsonNull.INSTANCE.also { activity?.runOnUiThread(onClose) }
                owner == "java" && name == "request" -> JsonPrimitive(request(args))
                else -> invokeWebMethod(targets.getValue(owner), methods.getValue(owner)[name].orEmpty(), name, args)
            }
            result.add("v", value)
        } catch (e: Throwable) {
            val cause = (e as? InvocationTargetException)?.targetException ?: e
            result.addProperty("e", cause.localizedMessage ?: cause.javaClass.simpleName)
        }
        return result.toString()
    }

    /** `ajaxAwait` 这些异步方法：等它做完再答复 */
    private fun request(args: JsonArray): Boolean {
        val id = args[2].asString
        val done = CompletableFuture<Boolean>()
        waiting[id] = done
        try {
            val params = args[1].asJsonArray.map { if (it.isJsonNull) null else it.asText() }.toTypedArray()
            (targets.getValue("java") as Extensions).request(args[0].asString, params, id)
            return done.get(3, TimeUnit.MINUTES)
        } finally {
            waiting.remove(id)
        }
    }

    /** 放进网页最前面的脚本，建出那三个对象。对象的名字是随机的，由 [WebJsExtensions] 里的脚本取用 */
    private val objects: String by lazy {
        val names = methods.mapValues { it.value.keys }
        """(function(){
var U="http://127.0.0.1:$listeningPort$path",X=window.XMLHttpRequest,F=window.fetch.bind(window),P=JSON.parse,S=JSON.stringify;
function text(v){return v===undefined||v===null?null:Array.isArray(v)?v.map(text):typeof v==="object"||typeof v==="function"?String(v):v}
function call(o,m,a){var x=new X();x.open("POST",U,false);x.send(S({o:o,m:m,a:text(Array.prototype.slice.call(a))}));var r=P(x.responseText);if("e" in r)throw new Error(r.e);return r.v===undefined?null:r.v}
function make(o,names){var t={};names.forEach(function(m){t[m]=function(){return call(o,m,arguments)}});return t}
var N=${GSON.toJson(names)},java=make("java",N.java);
java.request=function(f,p,id){F(U,{method:"POST",body:S({o:"java",m:"request",a:[f,text(p),id]})}).then(function(r){return r.json()}).then(function(r){window.$JSBridgeResult(id,r.v===true)},function(){window.$JSBridgeResult(id,false)})};
window.$nameJava=java;window.$nameSource=make("source",N.source);window.$nameCache=make("cache",N.cache);
window.close=function(){call("page","close",[])};
})();"""
    }

    /** 弹窗网页（段评等）：书源附带的脚本能直接用 ajaxAwait 这些函数 */
    fun dialog(html: String, preloadJs: String?) = insert(html, preload(preloadJs))

    /** 订阅文章：需要这些对象的网页里已经留好了位置（[JS_URL]），没留的不用给 */
    fun article(html: String, preloadJs: String?) =
        html.replace(JS_URL, script(objects + "\n" + preload(preloadJs.orEmpty())))

    /** 书源用 startBrowser 打开的网页 */
    fun browser(html: String) = insert(html, JS_INJECTION2)

    /** 规则里的网页脚本，自己会按名字去取对象 */
    fun rule(html: String) = insert(html, null)

    private fun preload(js: String?) = js?.let { "(() => {$JS_INJECTION\n$it\n})();" }

    private fun insert(html: String, extra: String?) = insertIntoHead(html, script(objects + "\n" + extra.orEmpty()))

    private fun script(js: String) = "<script id=\"$BRIDGE_ID\">${js.replace(SCRIPT_END, "<\\\\/script")}</script>"

    companion object {
        const val BRIDGE_ID = "wrist-bridge"
        private const val MAX_BODY = 16 * 1024 * 1024
        private val SCRIPT_END = Regex("</script", RegexOption.IGNORE_CASE)
    }
}

/** 放在 `<head>` 后面；没有就放在最前面，但要在 `<!DOCTYPE>` 之后，否则网页会按很老的方式排版 */
internal fun insertIntoHead(html: String, script: String): String {
    val at = (HEAD.find(html) ?: DOCTYPE.find(html))?.range?.last?.plus(1) ?: 0
    return html.substring(0, at) + script + html.substring(at)
}

/** 网页没写宽度时，浏览器按电脑网页的宽度排，字小得看不清；手机版的 WebView 是按屏幕宽度排的 */
internal fun withScreenWidth(html: String): String =
    if (VIEWPORT.containsMatchIn(html)) html
    else insertIntoHead(html, "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")

/** 网页加载完再执行一段脚本，相当于手机版的 evaluateJavascript */
internal fun withScriptAfterLoad(html: String, js: String?): String {
    if (js.isNullOrBlank()) return html
    val text = JsonPrimitive(js).toString().replace("<", "\\u003c")
    return insertIntoHead(
        html,
        "<script>window.addEventListener(\"load\",function(){var s=document.createElement(\"script\");" +
            "s.textContent=$text;document.documentElement.appendChild(s).remove()})</script>",
    )
}

private val VIEWPORT = Regex("<meta[^>]+name\\s*=\\s*[\"']?viewport", RegexOption.IGNORE_CASE)
private val HEAD = Regex("<head(\\s[^>]*)?>", RegexOption.IGNORE_CASE)
private val DOCTYPE = Regex("^\\s*<!doctype[^>]*>", RegexOption.IGNORE_CASE)

/** 网页能调用的方法：标了 [JavascriptInterface] 的。很多标在 JsExtensions 这类接口上，编译后的类里没有，要往上找 */
internal fun webMethods(type: Class<*>): Map<String, List<JavaMethod>> {
    val allowed = HashSet<String>()
    val pending = ArrayDeque<Class<*>>().apply { add(type) }
    val seen = HashSet<Class<*>>()
    while (pending.isNotEmpty()) {
        val current = pending.removeFirst()
        if (!seen.add(current)) continue
        current.declaredMethods.filter { it.isAnnotationPresent(JavascriptInterface::class.java) }.mapTo(allowed, ::signature)
        current.superclass?.let(pending::add)
        pending.addAll(current.interfaces)
    }
    // Kotlin 为接口方法生成的转发方法带 bridge 标记，不能排除；真正重复的按签名去掉
    return type.methods.filter { !it.isSynthetic && signature(it) in allowed }
        .sortedBy { it.isBridge }
        .distinctBy(::signature)
        .groupBy { it.name }
}

private fun signature(method: JavaMethod) = method.name + method.parameterTypes.joinToString(",", "(", ")") { it.name }

/** 按参数个数选方法，再把 JSON 换成它要的类型 */
internal fun invokeWebMethod(target: Any, candidates: List<JavaMethod>, name: String, args: JsonArray): JsonElement {
    val method = candidates.firstOrNull { it.parameterCount == args.size() }
        ?: throw NoSuchMethodException("$name 没有 ${args.size()} 个参数的用法")
    val values = Array(args.size()) { convert(args[it], method.parameterTypes[it]) }
    return when (val result = method.invoke(target, *values)) {
        null, Unit -> JsonNull.INSTANCE
        is String -> JsonPrimitive(result)
        is Boolean -> JsonPrimitive(result)
        is Number -> JsonPrimitive(result)
        is Collection<*>, is Array<*>, is Map<*, *> -> GSON.toJsonTree(result)
        else -> JsonPrimitive(result.toString())
    }
}

private fun JsonElement.asText(): String = if (isJsonPrimitive) asString else toString()

private fun convert(value: JsonElement, type: Class<*>): Any? {
    val missing = value.isJsonNull
    val number = (value as? JsonPrimitive)?.let { if (it.isBoolean) null else it.asString.toDoubleOrNull() }
    return when (type) {
        Int::class.javaPrimitiveType -> number?.toInt() ?: 0
        Long::class.javaPrimitiveType -> number?.toLong() ?: 0L
        Double::class.javaPrimitiveType -> number ?: 0.0
        Float::class.javaPrimitiveType -> number?.toFloat() ?: 0f
        Boolean::class.javaPrimitiveType -> !missing && value.asText() == "true"
        Int::class.javaObjectType -> number?.toInt()
        Long::class.javaObjectType -> number?.toLong()
        Boolean::class.javaObjectType -> if (missing) null else value.asText() == "true"
        Array<String>::class.java ->
            (value as? JsonArray)?.map { if (it.isJsonNull) null else it.asText() }?.toTypedArray<String?>()
        else -> if (missing) null else value.asText()
    }
}
