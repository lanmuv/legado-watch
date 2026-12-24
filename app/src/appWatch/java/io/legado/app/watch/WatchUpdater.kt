package io.legado.app.watch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import io.legado.app.BuildConfig
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.http.okHttpClient
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** 应用内更新：读取对象存储上公开的 latest.json，下载安装包后调起系统安装 */
object WatchUpdater {

    class Release(
        val versionCode: Long,
        val versionName: String,
        val apk: String,
        val sha256: String,
        val size: Long,
        val notes: String,
    ) {
        val isNewer get() = versionCode > BuildConfig.VERSION_CODE
    }

    val latestApkUrl get() = BuildConfig.WATCH_UPDATE_BASE + "latest.apk"

    /** 安装包大小上限：防止错误的清单把手表存储写满 */
    private const val MAX_APK_BYTES = 150L * 1024 * 1024
    private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
    private val APK_NAME = Regex("^[A-Za-z0-9._-]+\\.apk$")

    suspend fun check(): Release = withContext(IO) {
        val request = Request.Builder()
            .url(BuildConfig.WATCH_UPDATE_BASE + "latest.json?t=${System.currentTimeMillis()}")
            .build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw NoStackTraceException("检查更新失败 HTTP ${response.code}")
            val json = JSONObject(response.body.string())
            Release(
                versionCode = json.getLong("versionCode"),
                versionName = json.getString("versionName"),
                apk = json.getString("apk"),
                sha256 = json.getString("sha256"),
                size = json.getLong("size"),
                notes = json.optString("notes"),
            )
        }
    }

    suspend fun download(ctx: Context, release: Release, onProgress: (Int) -> Unit): File = withContext(IO) {
        // 没有合法校验值的安装包一律不装
        if (!SHA256_HEX.matches(release.sha256)) throw NoStackTraceException("更新信息缺少校验值，暂不能更新")
        if (!APK_NAME.matches(release.apk)) throw NoStackTraceException("更新信息里的安装包名无效")
        if (release.size !in 1..MAX_APK_BYTES) throw NoStackTraceException("安装包大小异常")
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, release.apk)
        try {
            val sha = fetch(release, file, onProgress)
            if (!sha.equals(release.sha256, ignoreCase = true) || file.length() != release.size) {
                throw NoStackTraceException("安装包校验失败，请重试")
            }
            // 防止清单和安装包不一致，装完又提示更新
            val info = ctx.packageManager.getPackageArchiveInfo(file.path, 0)
            if (info == null || info.packageName != ctx.packageName || info.longVersionCode != release.versionCode) {
                throw NoStackTraceException("安装包与本应用不匹配")
            }
            file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    /** 下载到 [file]，返回内容的 SHA-256 */
    private suspend fun fetch(release: Release, file: File, onProgress: (Int) -> Unit): String = withContext(IO) {
        val request = Request.Builder().url(BuildConfig.WATCH_UPDATE_BASE + release.apk).build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw NoStackTraceException("下载失败 HTTP ${response.code}")
            val digest = MessageDigest.getInstance("SHA-256")
            response.body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var read = 0L
                    var lastPercent = -1
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        read += n
                        if (read > release.size) throw NoStackTraceException("安装包大小与清单不符")
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        val percent = (read * 100 / release.size).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    /** 调起系统安装器；没有「安装未知应用」权限时先跳到授权页并返回 false */
    fun install(ctx: Context, file: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")),
                )
            }
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileProvider", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        return true
    }
}
