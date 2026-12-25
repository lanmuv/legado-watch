package io.legado.app

import com.script.buildScriptBindings
import com.script.rhino.RhinoScriptEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Rhino 的 Context 与 ScriptRuntime 静态初始化互相依赖，冷启动时预热与加载正文并发会死锁。
 * 类初始化在一个进程里只发生一次，所以每次都另起一个 JVM。
 */
class RhinoInitDeadlockTest {

    @Test
    fun warmUpAndFirstRuleCanRunTogether() {
        val classPath = listOf(
            System.getProperty("java.class.path").orEmpty(),
            *listOf(
                RhinoInitDeadlockTest::class.java,
                RhinoScriptEngine::class.java,
                org.htmlunit.corejs.javascript.Context::class.java,
                androidx.collection.LruCache::class.java,
                kotlinx.coroutines.Job::class.java,
                Unit::class.java,
            ).mapNotNull { it.protectionDomain?.codeSource?.location?.let { url -> File(url.toURI()).path } }
                .toTypedArray(),
        ).joinToString(File.pathSeparator)
        val java = File(System.getProperty("java.home"), "bin/java").path
        repeat(5) {
            val process = ProcessBuilder(java, "-cp", classPath, Main::class.java.name)
                .redirectErrorStream(true).start()
            val finished = process.waitFor(20, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            assertEquals("ok", if (finished) process.inputStream.bufferedReader().readText().trim() else "死锁")
        }
    }

    object Main {
        @JvmStatic
        fun main(args: Array<String>) {
            val barrier = CyclicBarrier(2)
            val warmUp = thread {
                barrier.await()
                RhinoScriptEngine.initialize()
                Class.forName("org.htmlunit.corejs.javascript.NativeJavaObject")
            }
            val rule = thread {
                barrier.await()
                buildScriptBindings { it["a"] = 1 }
            }
            warmUp.join()
            rule.join()
            println("ok")
        }
    }
}
