package io.legado.app.watch

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import io.legado.app.data.appDb
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.DefaultData
import io.legado.app.help.IntentHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.association.ImportHttpTtsDialog
import io.legado.app.ui.book.read.config.ReadAloudConfigDialog
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.showDialogFragment
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 朗读服务的状态快照。服务用静态变量对外公布状态，页面可见时每秒读一次 */
internal data class AloudState(
    val running: Boolean,
    val playing: Boolean,
    val book: String,
    val chapter: String,
    val minutes: Int,
    val chapters: Int,
) {
    companion object {
        fun now() = AloudState(
            running = BaseReadAloudService.isRun,
            playing = BaseReadAloudService.isPlay(),
            book = BaseReadAloudService.activeBookName.orEmpty(),
            chapter = BaseReadAloudService.activeChapterTitle.orEmpty(),
            minutes = BaseReadAloudService.timeMinute,
            chapters = BaseReadAloudService.chapterCount,
        )
    }
}

@Composable
internal fun rememberAloudState(): State<AloudState> {
    val state = remember { mutableStateOf(AloudState.now()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 被别的页面盖住时不用刷新
    val active = LocalPageActive.current
    LaunchedEffect(lifecycle, active) {
        if (active) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                state.value = AloudState.now()
                delay(1000)
            }
        }
    }
    return state
}

private val TIMERS = listOf(
    0 to "不定时",
    -1 to "读完本章",
    15 to "15 分钟",
    30 to "30 分钟",
    45 to "45 分钟",
    60 to "1 小时",
    90 to "1 个半小时",
)

private fun timerText(state: AloudState) = when {
    state.chapters == 1 -> "读完本章"
    state.chapters > 1 -> "再读 ${state.chapters} 章"
    state.minutes > 0 -> "剩 ${state.minutes} 分钟"
    else -> "不定时"
}

/** 正在朗读时的控制页，书架和阅读菜单都能打开 */
@Composable
internal fun AloudControlScreen(close: () -> Unit) {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val state by rememberAloudState()
    Page("朗读") {
        if (!state.running) {
            item { Hint("没有在朗读") }
            item { ItemCard("朗读设置") { overlays.push { AloudScreen() } } }
            return@Page
        }
        item { Hint(listOf(state.book, state.chapter).filter { it.isNotBlank() }.joinToString("\n")) }
        item {
            ButtonRow {
                RoundButton(Icons.Rounded.FastRewind, "上一段", label = "上一段") { ReadAloud.prevParagraph(activity) }
                RoundButton(
                    if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (state.playing) "暂停" else "继续",
                    filled = true,
                    size = 52.dp,
                    label = if (state.playing) "暂停" else "继续",
                ) { if (state.playing) ReadAloud.pause(activity) else ReadAloud.resume(activity) }
                RoundButton(Icons.Rounded.FastForward, "下一段", label = "下一段") { ReadAloud.nextParagraph(activity) }
            }
        }
        item {
            ButtonRow {
                RoundButton(Icons.Rounded.SkipPrevious, "上一章", size = 42.dp, label = "上一章") { ReadAloud.prevChapter(activity) }
                RoundButton(Icons.Rounded.Stop, "停止朗读", size = 42.dp, label = "停止") {
                    ReadAloud.stop(activity)
                    close()
                }
                RoundButton(Icons.Rounded.SkipNext, "下一章", size = 42.dp, label = "下一章") { ReadAloud.nextChapter(activity) }
            }
        }
        item {
            ItemCard("定时停止", trailing = timerText(state)) {
                val selected = if (state.chapters == 1) -1 else if (state.minutes == 0) 0 else null
                overlays.pick("定时停止", TIMERS, selected) {
                    if (it < 0) ReadAloud.setTimerByChapter(activity, 1) else ReadAloud.setTimer(activity, it)
                }
            }
        }
        speedItems(activity)
        item { ItemCard("换朗读引擎", engineName()) { overlays.push { EngineScreen() } } }
    }
}

/** 语速两行，设置页和控制页共用 */
private fun ScalingLazyListScope.speedItems(context: Context) {
    item {
        var version by remember { mutableIntStateOf(0) }
        version
        // 与手机版同一换算：存 0~45，显示 0.5~5.0 倍。跟随系统时按正常语速显示，调了就改用自己的
        val rate = AppConfig.speechRatePlay
        fun step(delta: Int) {
            AppConfig.ttsFlowSys = false
            AppConfig.ttsSpeechRate = (rate + delta).coerceIn(0, 45)
            ReadAloud.upTtsSpeechRate(context)
            version++
        }
        StepperCard(
            "语速",
            if (AppConfig.ttsFlowSys) "跟随系统" else "%.1f 倍".format((rate + 5) / 10f),
            onMinus = { step(-1) },
            onPlus = { step(1) },
        )
    }
}

// ---------- 设置 ----------

@Composable
internal fun AloudScreen() {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val state by rememberAloudState()
    var version by remember { mutableIntStateOf(0) }
    Page("朗读") {
        if (state.running) {
            item { ItemCard("正在朗读", state.book, titleColor = WColors.accent) { overlays.push { AloudControlScreen(it) } } }
        }
        item {
            version
            ItemCard("朗读引擎", engineName()) { overlays.push { EngineScreen() } }
        }
        speedItems(activity)
        item {
            version
            if (!AppConfig.ttsFlowSys) {
                ItemCard("语速改回跟随系统") {
                    AppConfig.ttsFlowSys = true
                    ReadAloud.upTtsSpeechRate(activity)
                    version++
                }
            }
        }
        item {
            version
            ItemCard("默认定时停止", trailing = if (AppConfig.ttsTimer == 0) "不定时" else "${AppConfig.ttsTimer} 分钟") {
                overlays.pick("默认定时停止", TIMERS.filter { it.first >= 0 }, AppConfig.ttsTimer) {
                    AppConfig.ttsTimer = it
                    version++
                }
            }
        }
        item { ItemCard("其他选项", "手机版页面") { activity.showDialogFragment(ReadAloudConfigDialog()) } }
        item { ItemCard("系统语音设置") { IntentHelp.openTTSSetting() } }
    }
}

// ---------- 引擎 ----------

internal fun systemEngines(context: Context): List<SystemEngineInfo> {
    val pm = context.packageManager
    @Suppress("DEPRECATION")
    return pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
        .map { SystemEngineInfo(it.serviceInfo.packageName, it.loadLabel(pm).toString()) }
}

internal data class SystemEngineInfo(val packageName: String, val label: String)

/** 当前引擎：在线引擎存编号，系统引擎存 {"title","value"} */
private fun systemEngineOf(saved: String?): String? =
    GSON.fromJsonObject<SelectItem<String>>(saved).getOrNull()?.value

private fun isOnline(saved: String?) = saved?.toLongOrNull() != null

private fun engineName(): String {
    val saved = AppConfig.ttsEngine
    if (isOnline(saved)) return ReadAloud.httpTTS?.takeIf { it.id.toString() == saved }?.name ?: "在线语音"
    return GSON.fromJsonObject<SelectItem<String>>(saved).getOrNull()?.title?.ifBlank { null } ?: "系统默认"
}

/** 朗读不会出声：选的在线语音已经失效或删掉，或者手表上没装系统引擎 */
internal fun aloudHasNoEngine(context: Context): Boolean {
    val online = ReadAloud.ttsEngine?.toLongOrNull() ?: return systemEngines(context).isEmpty()
    return appDb.httpTTSDao.get(online)?.let(::isDead) ?: true
}

@Composable
internal fun EngineScreen() {
    val activity = LocalContext.current.findActivity() as AppCompatActivity
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(AppConfig.ttsEngine) }
    val system = remember { systemEngines(activity) }
    val online by remember {
        appDb.httpTTSDao.flowAll().map { list -> list.filterNot(::isDead) }.flowOn(IO)
    }.collectAsStateWithLifecycle(null)

    fun select(value: String) {
        // 单独给这本书设过引擎的话，会盖过这里的选择
        ReadBook.book?.setTtsEngine(null)
        AppConfig.ttsEngine = value
        selected = value
        ReadAloud.upReadAloudClass()
    }

    fun login(tts: HttpTTS) = openLogin(activity, "httpTts", tts.id.toString())

    Page("朗读引擎") {
        item { SectionTitle("手表自带") }
        if (system.isEmpty()) {
            item { Hint("这块手表没有装语音引擎，要用下面的在线语音") }
        } else {
            item {
                ItemCard("系统默认", selected = !isOnline(selected) && systemEngineOf(selected).isNullOrEmpty()) {
                    select(GSON.toJson(SelectItem("系统默认", "")))
                }
            }
            items(system, key = { it.packageName }) { engine ->
                ItemCard(engine.label, selected = systemEngineOf(selected) == engine.packageName) {
                    select(GSON.toJson(SelectItem(engine.label, engine.packageName)))
                }
            }
        }
        item { SectionTitle("在线语音") }
        item { Hint("正文会发给提供语音的网站，要一直连着网") }
        items(online.orEmpty(), key = { it.id }) { tts ->
            val hasLogin = !tts.loginUrl.isNullOrBlank()
            ItemCard(
                tts.name,
                if (hasLogin) "长按可设置或删除" else "长按可删除",
                selected = selected == tts.id.toString(),
                onLongClick = {
                    overlays.menu(
                        tts.name,
                        buildList {
                            if (hasLogin) add(MenuEntry("登录 / 选声音") { login(tts) })
                            add(
                                MenuEntry("删除", danger = true) {
                                    scope.launch(IO) { appDb.httpTTSDao.delete(tts) }
                                    if (selected == tts.id.toString()) select(GSON.toJson(SelectItem("系统默认", "")))
                                },
                            )
                        },
                    )
                },
            ) {
                select(tts.id.toString())
                scope.launch {
                    if (hasLogin && withContext(IO) { tts.getLoginInfo() }.isNullOrBlank()) login(tts)
                }
            }
        }
        item {
            ItemCard("网址导入", "输入在线语音的链接") {
                overlays.input(
                    TextRequest("语音网址", "https://", ascii = true) { url ->
                        if (url.length > "https://".length) activity.showDialogFragment(ImportHttpTtsDialog(url.trim()))
                    },
                )
            }
        }
        if (online?.none { it.id == ALIYUN } == true) {
            item {
                ItemCard("添加阿里云语音", "要填自己申请的 AppKey") {
                    scope.launch(IO) {
                        DefaultData.httpTTS.filter { it.id == ALIYUN }.forEach { appDb.httpTTSDao.insert(it) }
                    }
                }
            }
        }
    }
}

/**
 * 原项目自带、但已经用不了的语音，不显示：
 * - 百度：免密钥的演示接口已停用，返回缺少 appid；
 * - Next 引擎：2026 年 12 月逐个试过，脚本里写死的 13 个接口都连不上。用户导入的新版脚本不同，仍然显示。
 */
private fun isDead(tts: HttpTTS): Boolean = tts.id == BAIDU ||
    (tts.id == NEXT_ENGINE && tts.jsLib == DefaultData.httpTTS.firstOrNull { it.id == NEXT_ENGINE }?.jsLib)

private const val BAIDU = -100L
private const val ALIYUN = -29L
private const val NEXT_ENGINE = 1768175007437L
