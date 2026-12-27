package io.legado.app.watch

import io.legado.app.data.entities.BookSource
import io.legado.app.ui.source.recycle.SourceRecycleBinActivity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Source
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.exception.NoStackTraceException
import io.legado.app.BuildConfig
import io.legado.app.constant.AppPattern
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.help.source.SourceHelp
import io.legado.app.lib.theme.ThemeStateStore
import io.legado.app.model.localBook.LocalBook
import io.legado.app.service.WebService
import io.legado.app.ui.association.ImportBookSourceViewModel
import io.legado.app.ui.book.source.edit.BookSourceEditActivity
import io.legado.app.ui.login.SourceLoginActivity
import io.legado.app.utils.QRCodeUtils
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ---------- 导入 ----------

@Composable
fun ImportScreen() {
    val overlays = LocalOverlays.current
    Page("导入") {
        item {
            ItemCard("用手机或电脑传", "传书、导入书源都在网页上操作", icon = Icons.Rounded.Wifi) {
                overlays.push { WebServiceScreen() }
            }
        }
        item {
            ItemCard("网址导入书源", "输入书源合集的链接", icon = Icons.Rounded.Link) {
                overlays.input(
                    TextRequest("书源网址", "https://", ascii = true) { url ->
                        if (url.length > "https://".length) overlays.push { ImportSourceScreen(url, it) }
                    },
                )
            }
        }
        item {
            ItemCard("手表里的书", "传到书籍目录的文件", icon = Icons.Rounded.Folder) { overlays.push { LocalFilesScreen() } }
        }
        item {
            ItemCard("书源管理", "启用、停用、删除", icon = Icons.Rounded.Source) { overlays.push { SourcesScreen() } }
        }
    }
}

@Composable
internal fun WebServiceScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    var running by remember { mutableStateOf(WebService.isRun) }
    var address by remember { mutableStateOf(if (WebService.isRun) WebService.hostAddress else "") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        if (!WebService.isRun) WebService.start(activity)
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                running = WebService.isRun
                address = if (running) WebService.hostAddress else ""
                // 等地址时查勤一点，之后只是留意有没有停掉或者换了网络
                delay(if (address.startsWith("http")) 3_000 else 500)
            }
        }
    }
    // 传书途中熄屏会断 Wi-Fi
    val serving = running && address.startsWith("http")
    KeepScreenOn(serving)
    val qr by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, address) {
        value = if (address.startsWith("http")) {
            withContext(IO) { QRCodeUtils.createQRCode(address, 360)?.asImageBitmap() }
        } else {
            null
        }
    }
    Page("网页传书") {
        when {
            !running -> {
                item { Hint("服务没有运行") }
                item { ActionButton("启动") { WebService.start(activity) } }
            }
            !address.startsWith("http") -> item { Hint(address.ifEmpty { "正在启动…" }) }
            else -> {
                qr?.let { image ->
                    item {
                        Box(Modifier.background(Color.White, RoundedCornerShape(10.dp)).padding(4.dp)) {
                            Image(image, "访问地址二维码", Modifier.size(112.dp))
                        }
                    }
                }
                item { Hint(address, WColors.text) }
                item { Hint("手机或电脑连同一个 Wi-Fi，扫码或输入网址。网页上可以传书、编辑和导入书源。") }
                item { Hint("离开这一页会接着传，书架上能停止。传大文件时最好留在这里，熄屏可能会断") }
                item {
                    ItemCard("停止服务", titleColor = WColors.error) {
                        WebService.stop(activity)
                        running = false
                        address = ""
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportSourceScreen(url: String, close: () -> Unit) {
    val activity = LocalContext.current.findActivity() as Activity
    val vm = pageViewModel<ImportBookSourceViewModel>()
    val error by vm.errorLiveData.watchAsState("")
    val count by vm.successLiveData.watchAsState(-1)
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.importSource(url) }
    Page("导入书源") {
        when {
            error.isNotEmpty() -> {
                item { Hint(error, WColors.error) }
                item { ItemCard("返回") { close() } }
            }
            count < 0 -> item { Hint("正在下载…") }
            count == 0 -> item { Hint("链接里没有书源") }
            else -> {
                val fresh = vm.newSourceStatus.count { it }
                val updated = vm.updateSourceStatus.count { it }
                item { Hint("共 $count 个书源：$fresh 个新的，$updated 个有更新") }
                item {
                    ActionButton(
                        when {
                            saving -> "正在保存…"
                            vm.selectCount == 0 -> "都已经是最新的"
                            else -> "导入 ${vm.selectCount} 个"
                        },
                        enabled = !saving && vm.selectCount > 0,
                    ) {
                        saving = true
                        val selected = vm.selectCount
                        vm.importSelect {
                            activity.toastOnUi("已导入 $selected 个书源")
                            close()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalFilesScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val scope = rememberCoroutineScope()
    val dir = remember { WatchInitProvider.booksDir(activity) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val files by produceState<List<Pair<File, Boolean>>?>(null, refresh) {
        value = withContext(IO) {
            dir?.walkTopDown()?.maxDepth(3)
                ?.filter { it.isFile && it.name.matches(BOOK_OR_ARCHIVE) }
                ?.sortedBy { it.name }
                ?.map { it to (appDb.bookDao.getBook(Uri.fromFile(it).toString()) != null || appDb.bookDao.getBook(it.path) != null) }
                ?.toList()
                .orEmpty()
        }
    }

    fun import(list: List<File>) {
        busy = true
        scope.launch {
            val result = withContext(IO) { runCatching { LocalBook.importFiles(list.map { Uri.fromFile(it) }) } }
            activity.toastOnUi(result.fold({ "已加入书架" }, { "导入失败：${it.localizedMessage}" }))
            busy = false
            refresh++
        }
    }

    Page("手表里的书") {
        val list = files
        when {
            list == null -> item { Hint("读取中…") }
            busy -> item { Hint("正在导入…") }
            list.isEmpty() -> item { Hint("没有找到书籍文件。可以用「用手机或电脑传」，或者把 txt、epub 等文件放进：\n${dir?.path}") }
            else -> {
                val pending = list.filterNot { it.second }.map { it.first }
                if (pending.size > 1) item { ActionButton("全部导入（${pending.size}）") { import(pending) } }
                items(list, key = { it.first.path }) { (file, added) ->
                    ItemCard(file.name, "${file.length() / 1024} KB", trailing = if (added) "已导入" else null) {
                        if (!added) import(listOf(file))
                    }
                }
            }
        }
    }
}

private val BOOK_OR_ARCHIVE = Regex("${AppPattern.bookFileRegex.pattern}|${AppPattern.archiveFileRegex.pattern}", RegexOption.IGNORE_CASE)

// ---------- 书源 ----------

/**
 * 列表用的书源快照。
 *
 * 不能直接用 BookSourcePart：它的 equals 只比较网址，启停之后 Compose 认为列表没变，界面不刷新。
 */
private data class SourceItem(
    val url: String,
    val name: String,
    val group: String?,
    val enabled: Boolean,
    val explore: Boolean,
    val hasExplore: Boolean,
    val hasLogin: Boolean,
)

@Composable
internal fun SourcesScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val sources by remember {
        appDb.bookSourceDao.flowAll().map { list ->
            list.map {
                SourceItem(
                    it.bookSourceUrl,
                    it.bookSourceName,
                    it.bookSourceGroup,
                    it.enabled,
                    it.enabledExplore,
                    it.hasExploreUrl,
                    it.hasLoginUrl,
                )
            }
        }.flowOn(IO)
    }.collectAsStateWithLifecycle(null)
    var filter by remember { mutableStateOf("") }

    fun edit(source: SourceItem, title: String, value: String, required: Boolean = false, change: BookSource.(String) -> Unit) = overlays.input(
        TextRequest(title, value) { text ->
            val new = text.trim()
            if (new == value || required && new.isEmpty()) return@TextRequest
            scope.launch(IO) {
                appDb.bookSourceDao.getBookSource(source.url)?.let { appDb.bookSourceDao.update(it.apply { change(new) }) }
            }
        },
    )

    fun menu(source: SourceItem) = overlays.menu(
        source.name,
        buildList {
            if (source.hasLogin) add(MenuEntry("登录 / 书源设置") { openLogin(activity, "bookSource", source.url) })
            if (source.hasExplore) {
                add(MenuEntry("看发现") { overlays.push { ExploreKindsScreen(source.url, source.name) } })
                add(
                    MenuEntry(if (source.explore) "在发现里隐藏" else "在发现里显示") {
                        scope.launch(IO) { appDb.bookSourceDao.enableExplore(source.url, !source.explore) }
                    },
                )
            }
            add(MenuEntry("改名") { edit(source, "书源名称", source.name, required = true) { name -> bookSourceName = name } })
            add(MenuEntry("改分组") { edit(source, "分组，多个用逗号隔开", source.group.orEmpty()) { group -> bookSourceGroup = group.ifEmpty { null } } })
            add(
                MenuEntry("编辑规则（手机版页面）") {
                    activity.startActivity(
                        Intent(activity, BookSourceEditActivity::class.java).putExtra("sourceUrl", source.url),
                    )
                },
            )
            add(
                MenuEntry("删除", danger = true) {
                    overlays.confirm("删除书源「${source.name}」？", "删除", danger = true) {
                        scope.launch(IO) { SourceHelp.deleteBookSource(source.url) }
                    }
                },
            )
        },
    )

    Page("书源") {
        val all = sources
        if (all == null) {
            item { Hint("读取中…") }
            return@Page
        }
        if (all.isEmpty()) {
            item { Hint("还没有书源") }
            item { ItemCard("去导入") { overlays.push { ImportScreen() } } }
            item { RecycleBinCard(activity) }
            return@Page
        }
        item { Hint("共 ${all.size} 个，启用 ${all.count { it.enabled }} 个\n点名称可登录、看发现、删除") }
        if (all.size > 8) {
            item {
                ItemCard(if (filter.isEmpty()) "筛选" else "筛选：$filter") {
                    overlays.input(TextRequest("筛选书源", filter, hint = "留空显示全部") { filter = it.trim() })
                }
            }
        }
        val shown = if (filter.isEmpty()) {
            all
        } else {
            all.filter { it.name.contains(filter, true) || it.group?.contains(filter, true) == true }
        }
        items(shown, key = { it.url }) { source ->
            SplitToggleCard(
                title = source.name,
                checked = source.enabled,
                subtitle = source.group,
                onLongClick = { menu(source) },
                onClick = { menu(source) },
            ) { scope.launch(IO) { appDb.bookSourceDao.enable(source.url, it) } }
        }
        if (all.any { !it.enabled }) {
            item {
                ItemCard("全部启用", titleColor = WColors.accent) {
                    val urls = all.filter { !it.enabled }.map { it.url }
                    scope.launch(IO) { appDb.runInTransaction { urls.forEach { appDb.bookSourceDao.enable(it, true) } } }
                }
            }
        }
        item { RecycleBinCard(activity) }
    }
}

@Composable
private fun RecycleBinCard(activity: Activity) =
    ItemCard("回收站", "找回误删的书源，手机版页面", titleColor = WColors.dim) { activity.open<SourceRecycleBinActivity>() }

internal fun openLogin(activity: Activity, type: String, key: String) {
    activity.startActivity(
        Intent(activity, SourceLoginActivity::class.java).putExtra("type", type).putExtra("key", key),
    )
}

// ---------- 设置 ----------

@Composable
fun SettingsScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    var version by remember { mutableIntStateOf(0) }
    // 可能刚装好或卸载了腕上浏览器
    LifecycleResumeEffect(Unit) {
        version++
        onPauseOrDispose {}
    }
    Page("设置") {
        item { SectionTitle("阅读与亮屏") }
        item {
            version
            val keep = activity.getPrefString(PreferKey.keepLight, "60")
            ItemCard("阅读时亮屏", trailing = KEEP_LIGHT.firstOrNull { it.first == keep }?.second ?: "$keep 秒") {
                overlays.pick("阅读时亮屏", KEEP_LIGHT, keep) {
                    activity.putPrefString(PreferKey.keepLight, it)
                    version++
                }
            }
        }

        item {
            version
            ToggleCard("打开就继续读", WatchPrefs.resumeReading(activity), "跳过书架，直接回到上次的书") {
                WatchPrefs.setResumeReading(activity, it)
                version++
            }
        }

        item { SectionTitle("外观") }
        item {
            ThemeStateStore.version
            ItemCard("主题", "手表界面和手机版页面一起变", trailing = themeName(activity)) { overlays.push { ThemeScreen() } }
        }
        item {
            ToggleCard("界面文字大一号", WatchPrefs.bigText(activity), "书架、菜单和设置；正文字号在阅读菜单里调") {
                WatchPrefs.setBigText(activity, it)
            }
        }

        item { SectionTitle("表冠") }
        item {
            version
            ItemCard("滚动速度", trailing = CROWN_SPEEDS[WatchPrefs.crownSpeed(activity)].second) {
                overlays.pick("滚动速度", CROWN_SPEEDS, WatchPrefs.crownSpeed(activity)) {
                    WatchPrefs.setCrownSpeed(activity, it)
                    version++
                }
            }
        }
        item {
            version
            ToggleCard("反转方向", WatchPrefs.crownReverse(activity)) {
                WatchPrefs.setCrownReverse(activity, it)
                version++
            }
        }

        item { SectionTitle("内容") }
        item { ItemCard("发现与书源", "分类榜单、订阅、书源管理", icon = Icons.Rounded.Explore) { overlays.push { FindScreen() } } }
        item { ItemCard("全部书签") { overlays.push { AllBookmarksScreen() } } }
        item { ItemCard("阅读记录") { overlays.push { ReadRecordScreen() } } }
        item { ItemCard("替换净化", "去掉正文里的广告和错字") { overlays.push { ReplaceScreen() } } }
        item { ItemCard("朗读", "语速、朗读引擎") { overlays.push { AloudScreen() } } }

        item { SectionTitle("网页") }
        item {
            version
            val ready = WebEngine.isReady()
            ToggleCard(
                "默认用浏览器打开",
                WatchPrefs.webInBrowser(activity) && ready,
                if (ready) "网页和书源设置页直接打开，不再先问" else "要先安装腕上浏览器",
            ) {
                WatchPrefs.setWebInBrowser(activity, it)
                version++
                if (it && !ready) overlays.push { WebEngineScreen() }
            }
        }
        item {
            version
            val state = when {
                WebEngine.isReady() -> "已安装"
                WatchMode.hasWebView(activity) && WatchMode.systemWebViewOutdated -> "未安装，系统的网页组件太旧，建议装上"
                WatchMode.hasWebView(activity) -> "未安装，系统自带网页组件，可以不装"
                else -> "未安装，部分书源和登录要用"
            }
            ItemCard("腕上浏览器", state) { overlays.push { WebEngineScreen() } }
        }

        item { SectionTitle("数据与其他") }
        item { ItemCard("离线缓存", "下载章节，没网也能看") { overlays.push { CacheScreen() } } }
        item { ItemCard("备份与同步", "WebDAV 同步进度和书架") { overlays.push { BackupScreen() } } }
        item { ItemCard("更多功能", "缓存、规则、封面、日志等") { overlays.push { MoreScreen() } } }
        item {
            ItemCard("检查更新", "当前 ${BuildConfig.VERSION_NAME}") { overlays.push { UpdateScreen() } }
        }
        item {
            version
            ToggleCard("有新版时提示", WatchPrefs.updateReminder(activity), "每天最多查一次") {
                WatchPrefs.setUpdateReminder(activity, it)
                version++
            }
        }
        item { ItemCard("关于") { overlays.push { AboutScreen() } } }
        item { Hint("基于 Legado Max，GPL-3.0 开源\ngithub.com/lanmuv/legado-watch") }
    }
}

/** 找书的几个入口，设置和搜索页都能进 */
@Composable
internal fun FindScreen() {
    val overlays = LocalOverlays.current
    Page("发现与书源") {
        item { ItemCard("发现", "按书源的分类和榜单找书", icon = Icons.Rounded.Explore) { overlays.push { ExploreScreen() } } }
        item { ItemCard("订阅", "资讯和网页类订阅源", icon = Icons.Rounded.RssFeed) { overlays.push { RssScreen() } } }
        item { ItemCard("书源管理", "启停、登录、改名、删除", icon = Icons.Rounded.Source) { overlays.push { SourcesScreen() } } }
    }
}

@Composable
internal fun UpdateScreen() = PackageScreen(
    title = "检查更新",
    packageName = BuildConfig.APPLICATION_ID,
    installed = { BuildConfig.VERSION_CODE.toLong() },
    check = WatchUpdater::check,
    head = { item { Hint("当前版本 ${BuildConfig.VERSION_NAME}") } },
    foot = { item { Hint("也可以在浏览器里下载：\n${WatchUpdater.downloadPage}") } },
)

/** 下载、更新和卸载腕上浏览器：它提供这个应用要用的网页内核，也能单独上网 */
@Composable
internal fun WebEngineScreen() {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    PackageScreen(
        title = "腕上浏览器",
        packageName = WebEngine.PACKAGE,
        installed = WebEngine::installedVersion,
        check = WatchUpdater::checkWebEngine,
        head = { version ->
            if (version == null && WatchMode.hasWebView(activity) && WatchMode.systemWebViewOutdated) {
                item { Hint("这块手表自带的网页组件太旧，段评等网页可能加载失败。装上腕上浏览器后会自动改用它。", WColors.accent) }
            } else if (version == null && WatchMode.hasWebView(activity)) {
                item { Hint("这块手表的系统自带网页组件，可以不装。装上后能在「设置」里改成默认用它打开网页，它也可以单独用来上网。") }
            } else if (version == null) {
                item { Hint("手表系统没有网页组件。装上腕上浏览器后，需要网页的书源、网页登录、验证和订阅文章就能在手表上用了，它也可以单独用来上网。") }
            } else {
                item { Hint("已安装，不用网页时不占内存", WColors.text) }
            }
        },
        foot = { version ->
            if (version != null) {
                activity.packageManager.getLaunchIntentForPackage(WebEngine.PACKAGE)?.let { browser ->
                    item { ItemCard("打开浏览器") { activity.startActivity(browser) } }
                }
                item {
                    ItemCard("卸载", "可以腾出两百多兆空间，浏览器的收藏和历史也会删除", titleColor = WColors.error) {
                        activity.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${WebEngine.PACKAGE}")))
                    }
                }
            } else {
                item { Hint("安装后约占 260 MB，建议连 Wi-Fi 下载") }
            }
        },
    )
}

/** 一个可下载的安装包：查版本、下载、安装。[installed] 是已装的版本号，没装为 null */
@Composable
private fun PackageScreen(
    title: String,
    packageName: String,
    installed: () -> Long?,
    check: suspend () -> WatchUpdater.Release,
    head: ScalingLazyListScope.(Long?) -> Unit,
    foot: ScalingLazyListScope.(Long?) -> Unit,
) {
    val activity = LocalContext.current.findActivity() as Activity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var release by remember { mutableStateOf<WatchUpdater.Release?>(null) }
    var error by remember { mutableStateOf("") }
    var percent by remember { mutableIntStateOf(-1) }
    var file by remember { mutableStateOf<File?>(null) }
    var needPermission by remember { mutableStateOf(false) }
    var version by remember { mutableStateOf(installed()) }

    LaunchedEffect(attempt) {
        error = ""
        try {
            val latest = check()
            file = WatchUpdater.downloaded(activity, latest, packageName)
            release = latest
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.localizedMessage ?: "检查更新失败"
        }
    }
    // 从系统安装页面回来
    LifecycleResumeEffect(Unit) {
        version = installed()
        val target = release
        if (file != null && target != null && (version ?: 0) >= target.versionCode) {
            WatchUpdater.clearDownloads(activity, packageName)
            file = null
            needPermission = false
        }
        onPauseOrDispose {}
    }
    // 下载时熄屏会断 Wi-Fi
    KeepScreenOn(percent >= 0)

    fun install(apk: File) {
        error = ""
        try {
            needPermission = !WatchUpdater.install(activity, apk)
        } catch (e: NoStackTraceException) {
            error = e.localizedMessage.orEmpty()
        }
    }

    fun download(target: WatchUpdater.Release) {
        error = ""
        percent = 0
        scope.launch {
            try {
                val apk = WatchUpdater.download(activity, target, packageName) { percent = it }
                file = apk
                install(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.localizedMessage ?: "下载失败"
            } finally {
                percent = -1
            }
        }
    }

    Page(title) {
        val latest = release
        val apk = file
        val current = version
        head(current)
        if (error.isNotEmpty()) item { Hint(error, WColors.error) }
        when {
            latest == null && error.isEmpty() -> item { Hint("正在检查…") }
            latest == null -> item { ItemCard("重试", titleColor = WColors.accent) { attempt++ } }
            current != null && latest.versionCode <= current -> item { Hint("已经是最新版", WColors.text) }
            else -> {
                item { Hint("${if (current == null) "版本" else "新版本"} ${latest.versionName}，${latest.size / 1024 / 1024} MB", WColors.text) }
                item {
                    when {
                        percent >= 0 -> ActionButton("下载 $percent%", enabled = false) {}
                        apk != null -> ActionButton("安装") { install(apk) }
                        WatchUpdater.hasPart(activity, latest, packageName) -> ActionButton("继续下载") { download(latest) }
                        else -> ActionButton("下载并安装") { download(latest) }
                    }
                }
                if (needPermission) {
                    item { Hint("先在系统页面里允许「安装未知应用」，回来再点一次安装。授权后应用可能会自己关掉，重新打开即可。", WColors.accent) }
                }
                if (latest.notes.isNotBlank()) item { Hint(latest.notes) }
                item {
                    ItemCard("装不上？", "用手机下载安装包", titleColor = WColors.dim) {
                        overlays.push { PackageLinkScreen(WatchUpdater.downloadUrl(latest)) }
                    }
                }
            }
        }
        foot(current)
    }
}

/** 有的手表不允许应用自己安装别的应用 */
@Composable
private fun PackageLinkScreen(url: String) = Page("用手机下载") {
    item { QrCode(url) }
    item { Hint("用手机扫码下载安装包，再用当初安装本应用的方法装到手表上") }
    item { Hint(url) }
}

private val CROWN_SPEEDS = listOf(0 to "慢", 1 to "标准", 2 to "快")

internal val KEEP_LIGHT = listOf(
    "0" to "跟随系统",
    "60" to "1 分钟",
    "300" to "5 分钟",
    "600" to "10 分钟",
    "-1" to "常亮",
)
