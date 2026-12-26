package io.legado.app.watch

import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import splitties.init.appCtx

/**
 * 腕上浏览器自己也存着一份登录状态，这个应用碰不到。书源清掉登录时先把域名记下来，
 * 下次打开网页时让浏览器一起清掉，否则旧的登录会跟着网页的结果又回来。
 */
object WebCookies {

    private const val PENDING = "watchClearedCookies"

    private val clearedAt = HashMap<String, Int>()
    private var count = 0

    private val pending: LinkedHashSet<String> by lazy {
        appCtx.getPrefString(PENDING).orEmpty().split('\n').filterTo(LinkedHashSet()) { it.isNotEmpty() }
    }

    /** 书源清掉了 [url] 所在网站的登录 */
    fun onCleared(url: String) {
        if (!WatchMode.enabled) return
        val domain = NetworkUtils.getSubDomain(url)
        synchronized(this) {
            clearedAt[domain] = ++count
            // 书源的标识不一定是网址
            if (isHost(domain) && pending.add(domain)) save()
        }
    }

    /** 打开网页前记下，之后用 [clearedSince] 判断这段时间里有没有清过 */
    @Synchronized
    fun mark(): Int = count

    @Synchronized
    fun clearedSince(domain: String, mark: Int): Boolean = (clearedAt[domain] ?: 0) > mark

    /** 还没让浏览器清掉的域名 */
    @Synchronized
    fun pending(): List<String> = pending.toList()

    /** 浏览器已经清掉了 [domains]。[mark] 之后又清过的还要再清一次 */
    @Synchronized
    fun onDone(domains: Collection<String>, mark: Int) {
        if (pending.removeAll(domains.filterNot { clearedSince(it, mark) }.toSet())) save()
    }

    private fun save() = appCtx.putPrefString(PENDING, pending.joinToString("\n"))

    internal fun isHost(domain: String) = domain == "localhost" || (HOST.matches(domain) && '.' in domain)

    private val HOST = Regex("[\\p{L}\\p{N}._-]+")
}
