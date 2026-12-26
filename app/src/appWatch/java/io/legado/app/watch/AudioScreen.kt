package io.legado.app.watch

import io.legado.app.ui.book.audio.AudioPlayViewModel
import androidx.lifecycle.ViewModelProvider
import android.content.Intent
import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.legado.app.constant.EventBus
import io.legado.app.constant.ReadConstants
import io.legado.app.constant.Status
import io.legado.app.data.entities.Book
import io.legado.app.model.AudioPlay
import io.legado.app.service.AudioPlayService
import io.legado.app.ui.book.audio.AudioPlayActivity
import io.legado.app.utils.postEvent
import io.legado.app.utils.toDurationTime
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.delay

/** 听书状态的快照。播放数据是普通变量，页面可见时定时读取 */
private data class AudioState(
    val book: Book?,
    val title: String,
    val chapter: String,
    val index: Int,
    val count: Int,
    val position: Int,
    val duration: Int,
    val playing: Boolean,
    val loading: Boolean,
    val mode: AudioPlay.PlayMode,
    val speed: Float,
    val timer: Int,
) {
    companion object {
        fun now() = AudioState(
            book = AudioPlay.book,
            title = AudioPlay.book?.name.orEmpty(),
            chapter = AudioPlay.durChapter?.title.orEmpty(),
            index = AudioPlay.durChapterIndex,
            count = AudioPlay.simulatedChapterSize,
            position = AudioPlay.durChapterPos,
            duration = AudioPlay.durAudioSize,
            playing = AudioPlay.status == Status.PLAY,
            loading = AudioPlay.durChapterIndex in AudioPlay.loadingChapters.toList(),
            mode = AudioPlay.playMode,
            speed = AudioPlayService.playSpeed,
            timer = AudioPlayService.timeMinute,
        )
    }
}

/** 听书播放页。播放、换章、保存进度仍由 [AudioPlayActivity] 和播放服务负责，这里只换界面 */
@Composable
internal fun AudioScreen(activity: AudioPlayActivity) {
    val overlays = LocalOverlays.current
    var state by remember { mutableStateOf(AudioState.now()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 被别的页面盖住时不用刷新
    val active = LocalPageActive.current
    LaunchedEffect(lifecycle, active) {
        if (active) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                state = AudioState.now()
                delay(500)
            }
        }
    }
    val audio = remember { activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    var volume by remember { mutableIntStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }

    fun seek(position: Int) {
        // 时长还不知道时没有可以定位的位置
        if (state.duration <= 0) return
        AudioPlay.adjustProgress(position.coerceIn(0, state.duration))
        state = AudioState.now()
    }

    fun changeVolume(direction: Int) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    }

    fun changeSpeed(delta: Int) {
        if (!AudioPlayService.isRun) return activity.toastOnUi("开始播放后才能调")
        // 按 0.1 的整数倍加减，避免小数误差
        val tenths = Math.round(state.speed * 10) + delta
        AudioPlay.setSpeed((tenths / 10f).coerceIn(ReadConstants.MIN_PLAY_SPEED, ReadConstants.MAX_PLAY_SPEED))
    }

    Page {
        item { PageTitle(state.title.ifEmpty { "听书" }) }
        item {
            val place = if (state.count > 0) "${state.index + 1} / ${state.count}" else ""
            Hint(if (state.loading) "正在取播放地址…" else listOf(state.chapter, place).filter { it.isNotEmpty() }.joinToString("\n"))
        }
        item {
            ButtonRow {
                RoundButton(Icons.Rounded.SkipPrevious, "上一章", enabled = state.index > 0, label = "上一章") { AudioPlay.prev() }
                RoundButton(
                    if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (state.playing) "暂停" else "播放",
                    size = 56.dp,
                    filled = true,
                    label = if (state.playing) "暂停" else "播放",
                    onLongClick = { AudioPlay.stop() },
                ) { postEvent(EventBus.MEDIA_BUTTON, true) }
                RoundButton(Icons.Rounded.SkipNext, "下一章", enabled = state.index < state.count - 1, label = "下一章") { AudioPlay.next() }
            }
        }
        item { SeekBar(state.position, state.duration, ::seek) }
        item {
            ButtonRow {
                RoundButton(Icons.Rounded.FastRewind, "后退 15 秒", size = 42.dp, label = "15 秒") { seek(state.position - 15_000) }
                RoundButton(Icons.AutoMirrored.Rounded.List, "目录", size = 42.dp, label = "目录") {
                    val book = state.book ?: return@RoundButton
                    overlays.push { closeToc ->
                        TocScreen(book.bookUrl, state.index, onReload = {
                            // 没有目录时重新进一次就会去取
                            ViewModelProvider(activity)[AudioPlayViewModel::class.java].initData(
                                Intent().putExtra("bookUrl", book.bookUrl).putExtra("inBookshelf", AudioPlay.inBookshelf),
                            ) {}
                        }) {
                            closeToc()
                            AudioPlay.skipTo(it)
                        }
                    }
                }
                RoundButton(Icons.Rounded.FastForward, "前进 30 秒", size = 42.dp, label = "30 秒") { seek(state.position + 30_000) }
            }
        }
        item {
            StepperCard(
                "音量",
                "$volume / ${audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}",
                onMinus = { changeVolume(AudioManager.ADJUST_LOWER) },
                onPlus = { changeVolume(AudioManager.ADJUST_RAISE) },
            )
        }
        item { StepperCard("语速", "%.1f 倍".format(state.speed), onMinus = { changeSpeed(-1) }, onPlus = { changeSpeed(1) }) }
        item {
            ItemCard("定时停止", trailing = if (state.timer > 0) "剩 ${state.timer} 分钟" else "不定时") {
                overlays.pick("定时停止", AUDIO_TIMERS, null) { AudioPlay.setTimer(it) }
            }
        }
        item {
            ItemCard("播放顺序", trailing = PLAY_MODES[state.mode]) {
                AudioPlay.changePlayMode()
                state = AudioState.now()
            }
        }
        item { ItemCard("跳过片头片尾") { state.book?.let { book -> overlays.push { SkipCreditsScreen(book) } } } }
        item { ItemCard("缓存后面的章节", "离线时也能听") { state.book?.let { overlays.pickCacheRange(activity, it, state.index) } } }
        item {
            ItemCard("换源", state.book?.originName) {
                val book = state.book ?: return@ItemCard
                overlays.push { closeSources -> ChangeSourceScreen(book, closeSources, activity::changeTo) }
            }
        }
        if (!AudioPlay.bookSource?.loginUrl.isNullOrBlank()) {
            item { ItemCard("书源登录 / 设置") { AudioPlay.bookSource?.let { openLogin(activity, "bookSource", it.bookSourceUrl) } } }
        }
        item { ItemCard("退出播放", titleColor = WColors.accent) { AudioPlay.stop(); activity.finish() } }
    }
}

/** 点一下跳到对应位置。不做拖动：横向拖动是右滑返回 */
@Composable
private fun SeekBar(position: Int, duration: Int, onSeek: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(duration) { detectTapGestures { onSeek((it.x / size.width * duration).toInt()) } },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(WColors.track)) {
                val part = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                Box(Modifier.fillMaxWidth(part).fillMaxHeight().clip(CircleShape).background(WColors.accent))
            }
        }
        Hint(if (duration > 0) "${position.toDurationTime()} / ${duration.toDurationTime()}" else position.toDurationTime())
    }
}

@Composable
private fun SkipCreditsScreen(book: Book) {
    var version by remember { mutableIntStateOf(0) }
    fun save(block: () -> Unit) {
        block()
        AudioPlay.saveRead()
        version++
    }
    Page("跳过片头片尾") {
        item { Hint("按这本书单独记，下一章开始生效") }
        item {
            version
            val open = book.getOpenCredits()
            StepperCard("片头", "$open 秒", onMinus = { save { book.setOpenCredits((open - 5).coerceAtLeast(0)) } }, onPlus = { save { book.setOpenCredits(open + 5) } })
        }
        item {
            version
            val end = book.getCloseCredits()
            StepperCard("片尾", "$end 秒", onMinus = { save { book.setCloseCredits((end - 5).coerceAtLeast(0)) } }, onPlus = { save { book.setCloseCredits(end + 5) } })
        }
    }
}

private val AUDIO_TIMERS = listOf(0 to "不定时", 15 to "15 分钟", 30 to "30 分钟", 45 to "45 分钟", 60 to "1 小时", 90 to "1 个半小时")

private val PLAY_MODES = mapOf(
    AudioPlay.PlayMode.LIST_END_STOP to "顺序播放",
    AudioPlay.PlayMode.SINGLE_LOOP to "单章循环",
    AudioPlay.PlayMode.RANDOM to "随机播放",
    AudioPlay.PlayMode.LIST_LOOP to "全书循环",
)
