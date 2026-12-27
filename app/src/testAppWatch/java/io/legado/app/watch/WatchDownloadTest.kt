package io.legado.app.watch

import kotlin.io.path.createTempDirectory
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

    private fun run(server: Server, part: File, vararg backups: Server) = runBlocking {
        WatchUpdater.fetchAll(listOf(server.url) + backups.map { it.url }, part, data.size.toLong(), {}, retryDelay = 1, client = OkHttpClient())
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

    /** GitHub 连不上时换备用地址，从已有的部分接着下 */
    @Test
    fun continuesFromBackup() = withPart { part ->
        part.writeBytes(data.copyOf(5000))
        Server(perRequest = 0).use { github ->
            Server(perRequest = data.size).use { backup ->
                run(github, part, backup)
                assertArrayEquals(data, part.readBytes())
                assertEquals(listOf(5000), backup.starts)
            }
        }
    }

    /** GitHub 正常时不能去碰备用地址 */
    @Test
    fun leavesBackupAloneWhenFirstWorks() = withPart { part ->
        Server(perRequest = data.size).use { github ->
            Server(perRequest = data.size).use { backup ->
                run(github, part, backup)
                assertArrayEquals(data, part.readBytes())
                assertEquals(0, backup.starts.size)
            }
        }
    }

    @Test
    fun githubComesFirst() {
        assertEquals("https://github.com/lanmuv/legado-watch/releases/latest/download/latest.json", WatchUpdater.APP.manifestUrls()[0])
        assertEquals("https://github.com/lanmuv/watch-web/releases/download/v1.3/a.apk", WatchUpdater.BROWSER.apkUrls("1.3", "a.apk")[0])
    }

    /** 大小一样、内容不同的旧文件不能当作下载好的安装包 */
    @Test
    fun sameSizeIsNotEnough() = withPart { part ->
        fun release(sha: String) = WatchUpdater.Release(emptyList(), 1, "1", "a.apk", sha, data.size.toLong(), "")
        val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        part.writeBytes(data)
        assertTrue(WatchUpdater.matches(part, release(sha)))
        part.writeBytes(data.copyOf().also { it[0]++ })
        assertFalse(WatchUpdater.matches(part, release(sha)))
        assertThrows(Exception::class.java) { WatchUpdater.checkRelease(release("")) }
    }

    /** 先把浏览器下到一半，再更新阅读，浏览器还能接着下 */
    @Test
    fun appsKeepTheirOwnDownloads() {
        val cache = createTempDirectory("watch").toFile()
        try {
            val release = WatchUpdater.Release(emptyList(), 1, "1", "a.apk", "ab".repeat(32), 10, "")
            val parts = listOf("reader", "browser").map { name ->
                val folder = WatchUpdater.folder(cache, name).apply { mkdirs() }
                WatchUpdater.part(folder, release).apply { writeText(name) }
            }
            val old = File(parts[0].parentFile, "old.apk").apply { writeText("旧版本") }
            val before = File(cache, "updates/a.part").apply { writeText("0.1.7 留下的") }
            WatchUpdater.clear(cache, "reader", keep = parts[0])
            assertEquals(listOf("reader", "browser"), parts.map { it.readText() })
            assertFalse(old.exists() || before.exists())
            WatchUpdater.clear(cache, "reader")
            assertFalse(parts[0].exists())
            assertEquals("browser", parts[1].readText())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun saveBarCanBeRemovedAgain() {
        val html = "<html><body><p>线路</p></body></html>"
        assertEquals(html, withoutAdded(withSaveBar(html)).replace("\n", ""))
    }
}
