package io.legado.app.watch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.legado.app.BuildConfig
import io.legado.app.constant.AppLog
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.http.okHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** 应用内更新：读取公开的 latest.json，下载安装包后调起系统安装 */
object WatchUpdater {

    /**
     * 版本信息和安装包从哪里取：先用 GitHub Release，取不到再用对象存储（流量有限，只作备用）。
     * 两边是同一个文件，换来源时下到一半的可以接着下。
     */
    internal class Source(repo: String, private val backup: String, private val manifest: String) {
        private val releases = "https://github.com/$repo/releases"

        /** 给人看的下载页 */
        val page = "$releases/latest"

        fun manifestUrls() = listOf("$page/download/$manifest", "$backup$manifest?t=${System.currentTimeMillis()}")

        fun apkUrls(versionName: String, apk: String) = listOf("$releases/download/v$versionName/$apk", backup + apk)
    }

    internal val APP = Source("lanmuv/legado-watch", "https://mumu.cn-nb2.rains3.com/legado-watch/", "latest.json")

    /** 腕上浏览器 */
    internal val BROWSER = Source("lanmuv/watch-web", "https://mumu.cn-nb2.rains3.com/wristweb/", "web.json")

    /** 依次试每个地址，返回第一个成功的结果；都不行时抛出最后一个错误。取消时不再往下试 */
    internal suspend fun <T> firstWorking(urls: List<String>, block: suspend (String) -> T): T {
        for (url in urls.dropLast(1)) {
            try {
                return block(url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
            }
        }
        return block(urls.last())
    }

    class Release(
        /** 安装包的地址，按顺序试 */
        val urls: List<String>,
        val versionCode: Long,
        val versionName: String,
        val apk: String,
        val sha256: String,
        val size: Long,
        val notes: String,
    )

    val downloadPage get() = APP.page

    /** 腕上浏览器（网页内核）的清单：每种架构一个安装包，取手表优先支持的那个 */
    suspend fun checkWebEngine(): Release = fetchManifest(BROWSER) { json ->
        val files = json.getJSONObject("files")
        val abi = Build.SUPPORTED_ABIS.firstOrNull { files.has(it) }
            ?: throw NoStackTraceException("没有适合这块手表处理器的网页内核")
        val file = files.getJSONObject(abi)
        Release(
            urls = BROWSER.apkUrls(json.getString("versionName"), file.getString("apk")),
            versionCode = json.getLong("versionCode"),
            versionName = json.getString("versionName"),
            apk = file.getString("apk"),
            sha256 = file.getString("sha256"),
            size = file.getLong("size"),
            notes = json.optString("notes"),
        )
    }

    /** 读取并解析版本信息。内容不对（比如网络登录页）也换下一个来源 */
    private suspend fun fetchManifest(source: Source, parse: (JSONObject) -> Release): Release = withContext(IO) {
        firstWorking(source.manifestUrls()) { url ->
            val call = client.newCall(Request.Builder().url(url).build())
            call.timeout().timeout(20, TimeUnit.SECONDS)
            call.execute().use { response ->
                if (!response.isSuccessful) throw NoStackTraceException("读取版本信息失败 HTTP ${response.code}")
                parse(JSONObject(response.body.string())).also(::checkRelease)
            }
        }
    }

    /** 安装包大小上限：防止错误的清单把手表存储写满 */
    private const val MAX_APK_BYTES = 150L * 1024 * 1024
    private const val DIR = "updates"
    private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
    private val APK_NAME = Regex("^[A-Za-z0-9._-]+\\.apk$")

    suspend fun check(): Release = fetchManifest(APP) { json ->
        Release(
            urls = APP.apkUrls(json.getString("versionName"), json.getString("apk")),
            versionCode = json.getLong("versionCode"),
            versionName = json.getString("versionName"),
            apk = json.getString("apk"),
            sha256 = json.getString("sha256"),
            size = json.getLong("size"),
            notes = json.optString("notes"),
        )
    }

    /** 自动检查：每天最多查一次，同一个版本只提示一次。没有要提示的返回 null；连不上网不报错，下次打开再查 */
    suspend fun reminder(ctx: Context): Release? {
        val now = System.currentTimeMillis()
        if (!WatchPrefs.updateReminder(ctx) || !dueForCheck(WatchPrefs.updateChecked(ctx), now)) return null
        val release = try {
            check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        WatchPrefs.setUpdateChecked(ctx, now)
        if (release.versionCode <= BuildConfig.VERSION_CODE || release.versionCode <= WatchPrefs.updateSeen(ctx)) return null
        return release
    }

    /** 手表的时间被往回调过时，[last] 会在将来，也要查 */
    internal fun dueForCheck(last: Long, now: Long) = now - last !in 0 until TimeUnit.DAYS.toMillis(1)

    /** 每个应用的安装包各放一个文件夹，更新其中一个时不会删掉另一个下到一半的 */
    internal fun folder(cache: File, packageName: String) = File(File(cache, DIR), packageName)

    /** 没下完的部分按校验值命名，换了版本不会接错 */
    internal fun part(folder: File, release: Release) = File(folder, release.sha256.take(16) + ".part")

    /** 删掉这个应用除 [keep] 以外的文件，还有 0.1.7 以前没有分文件夹时留下的 */
    internal fun clear(cache: File, packageName: String, keep: File? = null) {
        val old = File(cache, DIR).listFiles().orEmpty().filter { it.isFile }
        (folder(cache, packageName).listFiles().orEmpty().filter { it != keep } + old).forEach { it.delete() }
    }

    /** 以前下载好、还没安装的包。要读完整个文件核对，对不上就删掉 */
    suspend fun downloaded(ctx: Context, release: Release, packageName: String): File? = withContext(IO) {
        checkRelease(release)
        val file = File(folder(ctx.cacheDir, packageName), release.apk).takeIf { it.isFile } ?: return@withContext null
        val reason = problem(ctx, file, release, packageName) ?: return@withContext file
        AppLog.put("以前下载的安装包不能用了：$reason")
        file.delete()
        null
    }

    /** 没有合法校验值的安装包一律不装 */
    internal fun checkRelease(release: Release) {
        if (!SHA256_HEX.matches(release.sha256)) throw NoStackTraceException("更新信息缺少校验值，暂不能更新")
        if (!APK_NAME.matches(release.apk)) throw NoStackTraceException("更新信息里的安装包名无效")
        if (release.size !in 1..MAX_APK_BYTES) throw NoStackTraceException("安装包大小异常")
    }

    /** 安装包与清单不一致的原因，没有问题返回 null */
    private fun problem(ctx: Context, file: File, release: Release, packageName: String): String? {
        if (!matches(file, release)) return "安装包校验失败，请重试"
        // 防止清单和安装包不一致，装完又提示更新
        val info = ctx.packageManager.getPackageArchiveInfo(file.path, 0)
        val same = info != null && info.packageName == packageName && info.longVersionCode == release.versionCode
        return if (same) null else "安装包与清单不匹配"
    }

    internal fun matches(file: File, release: Release) =
        file.length() == release.size && sha256(file).equals(release.sha256, ignoreCase = true)

    fun hasPart(ctx: Context, release: Release, packageName: String) = part(folder(ctx.cacheDir, packageName), release).length() > 0

    /** 下载并校验。中途断开会自动接着下，仍然失败时保留已下载的部分，下次继续 */
    suspend fun download(ctx: Context, release: Release, packageName: String, onProgress: (Int) -> Unit): File = withContext(IO) {
        checkRelease(release)
        val dir = folder(ctx.cacheDir, packageName).apply { mkdirs() }
        val file = File(dir, release.apk)
        val part = part(dir, release)
        clear(ctx.cacheDir, packageName, keep = part)
        // 安装时系统还要复制一份并解开
        val need = release.size * 4 - part.length()
        if (dir.usableSpace < need) throw NoStackTraceException("手表空间不够，先腾出 ${need / 1024 / 1024} MB")
        fetchAll(release.urls, part, release.size, onProgress)
        problem(ctx, part, release, packageName)?.let {
            part.delete()
            throw NoStackTraceException(it)
        }
        if (!part.renameTo(file)) throw NoStackTraceException("保存安装包失败")
        file
    }

    /** 装好以后删掉这个应用的安装包 */
    fun clearDownloads(ctx: Context, packageName: String) = clear(ctx.cacheDir, packageName)

    /** 公共客户端限定整个请求 60 秒内完成，手表网速慢时几十兆下不完。断网时连接不会报错，15 秒没数据就重连 */
    private val client by lazy {
        okHttpClient.newBuilder().callTimeout(0, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    /** 下载到 [part]，已有的部分不重复下。一个地址连续几次一点都没下到，就换 [urls] 里的下一个接着下；后面还有备用地址时早一点放弃 */
    internal suspend fun fetchAll(
        urls: List<String>,
        part: File,
        size: Long,
        onProgress: (Int) -> Unit,
        retryDelay: Long = 2_000,
        client: OkHttpClient = this.client,
    ) = firstWorking(urls) { url ->
        if (url == urls.last()) {
            fetchFrom(url, part, size, onProgress, 3, retryDelay, client)
        } else {
            // GitHub 的下载服务器有 4 个 IP，连不上时每个都要等满超时，等 10 秒就太久了
            val impatient = client.newBuilder().connectTimeout(4, TimeUnit.SECONDS).build()
            fetchFrom(url, part, size, onProgress, 1, retryDelay, impatient)
        }
    }

    private suspend fun fetchFrom(
        url: String,
        part: File,
        size: Long,
        onProgress: (Int) -> Unit,
        retries: Int,
        retryDelay: Long,
        client: OkHttpClient,
    ) = withContext(IO) {
        var failures = 0
        while (part.length() != size) {
            val before = part.length()
            try {
                fetch(client, url, part, size, onProgress)
                // 连接正常结束但没给全，也按断开处理
                if (part.length() < size) throw IOException("连接提前结束")
            } catch (e: IOException) {
                ensureActive()
                failures = if (part.length() > before) 1 else failures + 1
                if (failures > retries) throw NoStackTraceException("网络断开了，已下载的部分会保留，再点一次继续")
                delay(retryDelay * failures)
            }
        }
    }

    private suspend fun fetch(client: OkHttpClient, url: String, part: File, size: Long, onProgress: (Int) -> Unit) = withContext(IO) {
        if (part.length() > size) part.delete()
        val start = part.length()
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (start > 0) request.header("Range", "bytes=$start-")
        client.newCall(request.build()).execute().use { response ->
            if (!response.isSuccessful) throw NoStackTraceException("下载失败 HTTP ${response.code}")
            // 服务器不支持续传时会从头给
            val resumed = response.code == 206
            var read = if (resumed) start else 0L
            var lastPercent = -1
            FileOutputStream(part, resumed).use { output ->
                val input = response.body.byteStream()
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    read += n
                    if (read > size) {
                        output.close()
                        part.delete()
                        throw NoStackTraceException("安装包大小与清单不符")
                    }
                    output.write(buffer, 0, n)
                    val percent = (read * 100 / size).toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        onProgress(percent)
                    }
                }
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 调起系统安装器；没有「安装未知应用」权限时先跳到授权页并返回 false。
     * 有的手表没有授权页，直接交给安装器，由它自己询问。
     */
    fun install(ctx: Context, file: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            val asked = runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")),
                )
            }.isSuccess
            if (asked) return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileProvider", file)
        runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }.onFailure { throw NoStackTraceException("手表系统不让应用安装别的应用，请用下面的办法安装") }
        return true
    }

    /** 给手机扫码用的，只给 GitHub 的 */
    fun downloadUrl(release: Release) = release.urls.first()
}
