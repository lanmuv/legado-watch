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

class WebResult(val url: String, val body: String, val cookies: String?, val redirected: Boolean)
