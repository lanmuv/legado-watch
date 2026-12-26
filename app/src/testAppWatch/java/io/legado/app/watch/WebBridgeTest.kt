package io.legado.app.watch

import android.webkit.JavascriptInterface
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebBridgeTest {

    @Suppress("unused")
    interface Shared {
        @JavascriptInterface
        fun shared(text: String): String = "shared:$text"

        fun hidden(): String = "x"
    }

    @Suppress("unused")
    open class Base : Shared {
        @JavascriptInterface
        fun get(key: String): String = "one:$key"

        fun secret() = "x"
    }

    @Suppress("unused")
    class Api : Base() {
        @JavascriptInterface
        fun get(url: String, header: String?, timeout: Int?): String = "three:$url:$header:$timeout"

        @JavascriptInterface
        fun flag(on: Boolean, times: Int): Boolean = on && times == 2

        @JavascriptInterface
        fun list(): List<String> = listOf("a", "b")

        @JavascriptInterface
        fun join(parts: Array<String?>): String = parts.joinToString("|")

        @JavascriptInterface
        fun nothing() = Unit
    }

    private val methods = webMethods(Api::class.java)

    private fun call(name: String, args: String) =
        invokeWebMethod(Api(), methods[name].orEmpty(), name, JsonParser.parseString(args).asJsonArray).toString()

    @Test
    fun picksMethodByArgumentCountAndConvertsTypes() {
        assertEquals("\"one:k\"", call("get", "[\"k\"]"))
        assertEquals("\"one:12\"", call("get", "[12]"))
        assertEquals("\"three:u:null:9000\"", call("get", "[\"u\",null,9000]"))
        assertEquals("\"three:u:h:null\"", call("get", "[\"u\",\"h\",null]"))
        assertEquals("true", call("flag", "[true,2]"))
        assertEquals("[\"a\",\"b\"]", call("list", "[]"))
        assertEquals("\"a|null|3\"", call("join", "[[\"a\",null,3]]"))
        assertEquals("null", call("nothing", "[]"))
        assertEquals("\"shared:a\"", call("shared", "[\"a\"]"))
    }

    @Test
    fun onlyAnnotatedMethodsAreReachable() {
        assertFalse("secret" in methods)
        assertFalse("hidden" in methods)
        assertFalse("getClass" in methods)
        assertThrows(NoSuchMethodException::class.java) { call("secret", "[]") }
        assertThrows(NoSuchMethodException::class.java) { call("get", "[1,2]") }
    }

    @Test
    fun scriptGoesBeforePageScripts() {
        assertEquals("<!DOCTYPE html><html><head lang=\"a\">S<script>", insertIntoHead("<!DOCTYPE html><html><head lang=\"a\"><script>", "S"))
        assertEquals("<!doctype html>S<header>x</header>", insertIntoHead("<!doctype html><header>x</header>", "S"))
        assertEquals("S<p>x", insertIntoHead("<p>x", "S"))
    }

    @Test
    fun outdatedSystemWebView() {
        assertTrue(WatchMode.isOutdated("61.0.3163.98"))
        assertFalse(WatchMode.isOutdated("120.0.6099.43"))
        assertFalse(WatchMode.isOutdated(null))
        assertFalse(WatchMode.isOutdated("custom"))
    }

    @Test
    fun addedScriptIsRemovedFromResult() {
        val html = "<html><head><title>t</title></head><body>x</body></html>"
        val added = insertIntoHead(html, "<script id=\"${WebBridge.BRIDGE_ID}\">var a='<\\/script>';</script>")
        assertEquals(html, withoutAdded(added))
    }

    @Test
    fun sourcePagesFitTheScreen() {
        assertTrue("width=device-width" in withScreenWidth("<p>正文"))
        val page = "<head><meta charset=utf-8><META content='width=300' name='viewport'></head>"
        assertEquals(page, withScreenWidth(page))
    }

    @Test
    fun scriptAfterLoadCannotEndTheTagEarly() {
        assertEquals("<p>", withScriptAfterLoad("<p>", " "))
        val html = withScriptAfterLoad("<p>", "x('</script>\"')")
        assertEquals(1, Regex("</script>").findAll(html).count())
    }
}
