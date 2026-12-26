package io.legado.app.watch

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlin.random.Random

class WatchDownloadTest {

    private val data = Random(1).nextBytes(300_000)

    /** 每次连接只给 [perRequest] 字节就断开；[ranges] 为假时不支持续传 */
    private inner class Server(val perRequest: Int, val ranges: Boolean = true) : AutoCloseable {
        val starts = mutableListOf<Int>()
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val url = "http://127.0.0.1:${socket.localPort}/a.apk"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    client.use {
                        val lines = generateSequence(it.getInputStream().bufferedReader()::readLine).takeWhile(String::isNotEmpty).toList()
                        val range = lines.firstOrNull { line -> line.startsWith("Range:") }?.filter(Char::isDigit)?.toInt()
                        val start = if (ranges) range ?: 0 else 0
                        starts += range ?: 0
                        val status = if (ranges && range != null) "206 Partial Content" else "200 OK"
                        val out = it.getOutputStream()
                        out.write("HTTP/1.1 $status\r\nContent-Length: ${data.size - start}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(data, start, minOf(perRequest, data.size - start))
                        out.flush()
                    }
                }
            }
        }

        override fun close() = socket.close()
    }

    private fun run(server: Server, part: File) = runBlocking {
        WatchUpdater.fetchAll(server.url, part, data.size.toLong(), {}, retryDelay = 1, client = OkHttpClient())
    }

    private fun withPart(block: (File) -> Unit) {
        val part = File.createTempFile("watch", ".part")
        try {
            block(part)
        } finally {
            part.delete()
        }
    }

    @Test
    fun resumesAfterEveryDisconnect() = withPart { part ->
        Server(perRequest = 40_000).use { server ->
            run(server, part)
            assertArrayEquals(data, part.readBytes())
            assertEquals(server.starts.sorted(), server.starts)
            assertEquals(server.starts.size, server.starts.toSet().size)
        }
    }

    @Test
    fun startsOverWhenServerCannotResume() = withPart { part ->
        part.writeBytes(ByteArray(1000))
        Server(perRequest = data.size, ranges = false).use { server ->
            run(server, part)
            assertArrayEquals(data, part.readBytes())
        }
    }

    @Test
    fun keepsWhatWasDownloadedWhenNetworkIsGone() = withPart { part ->
        part.writeBytes(data.copyOf(5000))
        Server(perRequest = 0).use { server ->
            assertThrows(Exception::class.java) { run(server, part) }
            assertEquals(5000L, part.length())
        }
    }

    /** 大小一样、内容不同的旧文件不能当作下载好的安装包 */
    @Test
    fun sameSizeIsNotEnough() = withPart { part ->
        fun release(sha: String) = WatchUpdater.Release("", 1, "1", "a.apk", sha, data.size.toLong(), "")
        val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        part.writeBytes(data)
        assertTrue(WatchUpdater.matches(part, release(sha)))
        part.writeBytes(data.copyOf().also { it[0]++ })
        assertFalse(WatchUpdater.matches(part, release(sha)))
        assertThrows(Exception::class.java) { WatchUpdater.checkRelease(release("")) }
    }

    @Test
    fun saveBarCanBeRemovedAgain() {
        val html = "<html><body><p>线路</p></body></html>"
        assertEquals(html, withoutAdded(withSaveBar(html)).replace("\n", ""))
    }
}
