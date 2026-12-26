package io.legado.app.help.source

import android.content.Intent
import io.legado.app.constant.AppLog
import io.legado.app.data.entities.BaseSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.CacheManager
import io.legado.app.help.IntentData
import io.legado.app.ui.association.VerificationCodeActivity
import io.legado.app.ui.browser.WebViewActivity
import io.legado.app.utils.isMainThread
import io.legado.app.utils.startActivity
import io.legado.app.watch.WatchMode
import splitties.init.appCtx
import java.util.UUID
import java.util.concurrent.locks.LockSupport
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * 源验证
 */
object SourceVerificationHelp {

    private val waitTime = 1.minutes.inWholeNanoseconds

    /** 手表：验证页要在这么久内打开，否则当作没打开 */
    private val watchOpenLimit = 30.seconds.inWholeNanoseconds

    /** 手表：整个验证最多等这么久。等待期间别的书源都验证不了 */
    private val watchLimit = 15.minutes.inWholeNanoseconds

    /** 手表：正在等结果的那次验证。同一书源的别的网页、过期的验证页都不能替它答复 */
    @Volatile
    private var watchRequest: String? = null

    @Volatile
    private var watchOpened = false

    const val EXTRA_REQUEST = "watchVerification"

    /** 验证页打开后调用。返回 false 表示这次验证已经结束 */
    fun onWatchPageOpened(request: String?): Boolean {
        if (!isWaitingFor(request)) return false
        watchOpened = true
        return true
    }

    fun isWaitingFor(request: String?) = request != null && request == watchRequest

    private fun getVerificationResultKey(source: BaseSource) =
        getVerificationResultKey(source.getKey())

    private fun getVerificationResultKey(sourceKey: String) = "${sourceKey}_verificationResult"

    /**
     * 获取书源验证结果
     * 图片验证码 防爬 滑动验证码 点击字符 等等
     */
    @Synchronized
    fun getVerificationResult(
        source: BaseSource?,
        url: String,
        title: String,
        useBrowser: Boolean,
        refetchAfterSuccess: Boolean = true,
        html: String? = null
    ): Pair<String, String> {
        source
            ?: throw NoStackTraceException("getVerificationResult parameter source cannot be null")
        require(url.length < 64 * 1024) { "getVerificationResult parameter url too long" }
        check(!isMainThread) { "getVerificationResult must be called on a background thread" }

        clearResult(source.getKey())
        val open = {
            if (!useBrowser) {
                val config: Intent.() -> Unit = {
                    putExtra("imageUrl", url)
                    putExtra("sourceOrigin", source.getKey())
                    putExtra("sourceName", source.getTag())
                    putExtra("sourceType", source.getSourceType())
                    IntentData.put(getVerificationResultKey(source), Thread.currentThread())
                    if (WatchMode.enabled) putExtra(EXTRA_REQUEST, watchRequest)
                }
                WatchMode.ui?.openCaptcha(appCtx, config) ?: appCtx.startActivity<VerificationCodeActivity>(config)
            } else {
                startBrowser(source, url, title, true, refetchAfterSuccess, html)
            }
        }
        if (WatchMode.enabled) return watchVerificationResult(source.getKey(), open)
        open()

        var waitUserInput = false
        while (getResult(source.getKey()) == null) {
            if (!waitUserInput && html == null) {
                AppLog.putDebug("等待返回验证结果...")
                waitUserInput = true
            }
            LockSupport.parkNanos(this, waitTime)
        }
        val result = getResult(source.getKey()) ?: throw NoStackTraceException("验证结果为空")
        clearResult(source.getKey())
        if (result.second.isEmpty()) throw NoStackTraceException("验证结果为空")
        return result
    }

    /** 与上面相同，但是打不开、太久没有结果时会报错并放开锁，不影响后面的验证 */
    private fun watchVerificationResult(key: String, open: () -> Unit): Pair<String, String> {
        val start = System.nanoTime()
        watchOpened = false
        watchRequest = UUID.randomUUID().toString()
        try {
            open()
            while (true) {
                getResult(key)?.let { result ->
                    if (result.second.isEmpty()) throw NoStackTraceException("验证结果为空")
                    return result
                }
                val left = start + (if (watchOpened) watchLimit else watchOpenLimit) - System.nanoTime()
                if (left <= 0) throw NoStackTraceException(if (watchOpened) "验证超时，请重试" else "验证页没有打开，请回到腕上阅读再试")
                LockSupport.parkNanos(this, minOf(left, 1.seconds.inWholeNanoseconds))
                if (Thread.interrupted()) throw NoStackTraceException("验证已取消")
            }
        } finally {
            watchRequest = null
            IntentData.get<Thread>(getVerificationResultKey(key))
            clearResult(key)
        }
    }

    /**
     * 启动内置浏览器
     * @param saveResult 保存网页源代码到数据库
     */
    fun startBrowser(
        source: BaseSource?,
        url: String,
        title: String,
        saveResult: Boolean? = false,
        refetchAfterSuccess: Boolean? = true,
        html: String? = null
    ) {
        source ?: throw NoStackTraceException("startBrowser parameter source cannot be null")
        require(url.length < 64 * 1024) { "startBrowser parameter url too long" }
        val config: Intent.() -> Unit = {
            putExtra("title", title)
            putExtra("url", url)
            putExtra("sourceOrigin", source.getKey())
            putExtra("sourceName", source.getTag())
            putExtra("sourceType", source.getSourceType())
            putExtra("sourceVerificationEnable", saveResult)
            putExtra("refetchAfterSuccess", refetchAfterSuccess)
            putExtra("html", html)
            if (saveResult == true) putExtra(EXTRA_REQUEST, watchRequest)
            // 手表上只有等结果的网页才会来取
            if (saveResult == true || !WatchMode.enabled) {
                IntentData.put(getVerificationResultKey(source), Thread.currentThread())
            }
        }
        if (WatchMode.ui?.openWebPage(appCtx, url, config) == true) return
        appCtx.startActivity<WebViewActivity>(config)
    }


    fun checkResult(sourceKey: String) {
        getResult(sourceKey) ?: setResult(sourceKey, "")
        val thread = IntentData.get<Thread>(getVerificationResultKey(sourceKey))
        LockSupport.unpark(thread)
    }

    fun setResult(sourceKey: String, result: String, url: String = "") {
        CacheManager.putMemory(getVerificationResultKey(sourceKey), (url to result))
    }

    fun getResult(sourceKey: String): Pair<String, String>? {
        val pair = CacheManager.getFromMemory(getVerificationResultKey(sourceKey)) as? Pair<*, *>
            ?: return null
        if (pair.first is String && pair.second is  String) {
            return pair.first as String to pair.second as String
        }
        return null
    }

    fun clearResult(sourceKey: String) {
        CacheManager.delete(getVerificationResultKey(sourceKey))
    }
}
