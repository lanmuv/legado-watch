package io.legado.app.watch

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class WatchPageServerTest {

    private val servers = mutableListOf<WatchPageServer>()

    @After
    fun stop() = servers.forEach { it.stop() }

    private fun WatchPageServer.started() = open().also { servers += it }

    private fun request(url: String, body: String? = null): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        return code to (if (code < 400) connection.inputStream else connection.errorStream).bufferedReader().readText()
    }

    @Test
    fun givesThePageAndTakesItBack() {
        var saved: String? = null
        val server = WatchPageServer("<p>线路</p>") { saved = it }.started()
        assertEquals(200 to "<p>线路</p>", request(server.url))
        assertEquals(200, request(server.url.replace("/page/", "/done/"), "<p>改过</p>").first)
        assertEquals("<p>改过</p>", saved)
    }

    /** 网页传书的接口、别的路径都不能从这里进去 */
    @Test
    fun servesNothingElse() {
        val server = WatchPageServer("page") {}.started()
        val root = server.url.substringBefore("/page/")
        listOf("/", "/getBookshelf", "/getBookSources", "/page/", "/page/0000", "/index.html").forEach {
            assertEquals(it, 404, request(root + it).first)
        }
        assertEquals(404, request("$root/saveBookSource", "{}").first)
    }

    @Test
    fun readOnlyPageCannotBeSaved() {
        val server = WatchPageServer("page").started()
        assertEquals(404, request(server.url.replace("/page/", "/done/"), "x").first)
    }

    @Test
    fun stopsAtOnce() {
        val server = WatchPageServer("page").started()
        val url = server.url
        server.stop()
        assertTrue(runCatching { request(url) }.isFailure)
    }

    @Test
    fun secondStartPageUsesAnotherPort() {
        val first = WatchPageServer.openStable("a").also { servers += it }
        val second = WatchPageServer.openStable("b").also { servers += it }
        assertNotEquals(first.listeningPort, second.listeningPort)
        assertEquals(200 to "b", request(second.url))
    }
}
