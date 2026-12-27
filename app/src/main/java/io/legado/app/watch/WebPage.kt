package io.legado.app.watch

import io.legado.app.constant.AppConst
import io.legado.app.help.config.AppConfig
import io.legado.app.help.http.CookieStore
import io.legado.app.utils.NetworkUtils

/** 交给网页内核打开的网页。[html] 不为空时用它代替 [url] 的内容 */
data class WebPage(
    val url: String,
    val html: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val js: String? = null,
    val delay: Long = 0,
    val sourceRegex: String? = null,
    val overrideRegex: String? = null,
    val title: String = "",
    /** 网页自己的脚本能不能运行 */
    val scripts: Boolean = true,
    /** 要不要网页源码。取源码要在应用之间传几兆数据，不用就别取 */
    val needBody: Boolean = true,
    /** 从底部弹出，上面还看得到正文。腕上浏览器 1.5 起才有，旧版照旧占满屏幕 */
    val sheet: Boolean = false,
) {
    val userAgent: String
        get() = headers.entries.firstOrNull { it.key.equals(AppConst.UA_NAME, true) }?.value ?: AppConfig.userAgent

    /** 请求头里的 Cookie 单独交给内核保存，这样网页里的后续请求也会带上 */
    val plainHeaders: Map<String, String>
        get() = headers.filterKeys { !it.equals(AppConst.UA_NAME, true) && !it.equals("Cookie", true) }

    val cookies: String
        get() {
            if (!url.startsWith("http", true)) return ""
            val saved = CookieStore.cookieToMap(CookieStore.getCookie(url))
            headers.entries.firstOrNull { it.key.equals("Cookie", true) }?.let { saved += CookieStore.cookieToMap(it.value) }
            return CookieStore.mapToCookie(saved).orEmpty()
        }

    /** Cookie 归到主域名下，手机、电脑版子域名之间跳转时不会丢；IP 地址不能设域名 */
    val cookieDomain: String?
        get() = NetworkUtils.getSubDomainOrNull(url)?.takeIf { it.contains('.') && !NetworkUtils.isIPAddress(it) }
}

/**
 * [cookies] 空字符串表示网站确实没有 Cookie，null 表示没有读到。
 * [hadCookies] 打开网页时带过登录状态；[mark] 见 [WebCookies.mark]
 */
class WebResult(
    val url: String,
    val body: String,
    val cookies: String?,
    val redirected: Boolean,
    private val hadCookies: Boolean = false,
    private val mark: Int = 0,
) {
    /** 把网页里的登录状态存到 [key] 名下，存了返回 true */
    fun saveCookies(key: String): Boolean {
        val found = cookies ?: return false
        val domain = NetworkUtils.getSubDomain(url)
        val owner = NetworkUtils.getSubDomain(key)
        // 网页开着的时候书源清掉了登录，这份就过期了
        if (WebCookies.clearedSince(domain, mark) || WebCookies.clearedSince(owner, mark)) return false
        if (found.isEmpty()) {
            if (hadCookies && owner == domain) CookieStore.saveCookie(key, "")
            return false
        }
        CookieStore.saveCookie(key, found)
        return true
    }
}
