package io.legado.app.watch

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import io.legado.app.lib.theme.ThemeStateStore
import io.legado.app.lib.theme.ThemeStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import splitties.init.appCtx
import kotlin.math.max
import kotlin.math.roundToInt

/** 跟随当前主题的颜色。主题改动后，读过这些颜色的界面会自动重画 */
object WColors {
    private val palette by derivedStateOf {
        ThemeStateStore.version
        WatchPalette(Color(ThemeStore.backgroundColor(appCtx)), Color(ThemeStore.accentColor(appCtx)))
    }
    val dark get() = palette.dark
    val background get() = palette.background
    val text get() = palette.text
    val accent get() = palette.accent
    val onAccent get() = palette.onAccent
    val surface get() = palette.surface
    val highlight get() = palette.highlight
    val track get() = palette.track
    val dim get() = palette.dim
    val accentOnHighlight get() = palette.accentOnHighlight
    val dimOnHighlight get() = palette.dimOnHighlight
    val faint get() = palette.faint
    val error get() = palette.error
    val dangerSurface get() = palette.dangerSurface
}

@Composable
fun WatchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = (if (WColors.dark) darkColorScheme() else lightColorScheme()).copy(
            primary = WColors.accent,
            onPrimary = WColors.onAccent,
            background = WColors.background,
            onBackground = WColors.text,
            surface = WColors.surface,
            onSurface = WColors.text,
            error = WColors.error,
        ),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides WColors.text,
            LocalTextStyle provides TextStyle(color = WColors.text, fontSize = 14.sp),
            // 阅读页的 Context 密度被调低过，这里统一用屏幕真实密度
            LocalDensity provides Density(systemDensity(), if (WatchPrefs.bigText(appCtx)) 1.18f else 1f),
            content = content,
        )
    }
}

// ---------- 页面栈 ----------

@Immutable
class OverlayEntry(val id: Int, val content: @Composable (close: () -> Unit) -> Unit)

/** 二级页面、菜单、确认框、输入框都压在这里，右滑或返回键关闭 */
class Overlays {
    val stack = mutableStateListOf<OverlayEntry>()
    private var nextId = 0

    val isEmpty get() = stack.isEmpty()

    fun push(content: @Composable (close: () -> Unit) -> Unit) {
        stack += OverlayEntry(nextId++, content)
    }

    fun close(id: Int) {
        stack.removeAll { it.id == id }
    }

    fun clear() = stack.clear()
}

val LocalOverlays = staticCompositionLocalOf<Overlays> { error("没有提供 Overlays") }

@Composable
fun OverlayHost(overlays: Overlays, root: @Composable () -> Unit) {
    CompositionLocalProvider(LocalOverlays provides overlays) {
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalPageActive provides overlays.isEmpty, content = root)
            val entries = overlays.stack.toList()
            entries.forEachIndexed { index, entry ->
                key(entry.id) {
                    val top = index == entries.lastIndex
                    CompositionLocalProvider(LocalPageActive provides top) {
                        SwipeToClose(enabled = top, onClose = { overlays.close(entry.id) }) {
                            entry.content { overlays.close(entry.id) }
                        }
                    }
                    if (top) BackHandler { overlays.close(entry.id) }
                }
            }
        }
    }
}

/** 向右拖动超过三成宽度或快速一甩即关闭；同时挡住点击，不让它落到下层 */
@Composable
fun SwipeToClose(
    enabled: Boolean = true,
    background: Color = WColors.background,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    // 位移必须同步写入：放进协程里写的话，抬手时排队中的写入会打断收尾动画，页面就停在半路
    var offset by remember { mutableFloatStateOf(0f) }
    var farthest by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = with(LocalDensity.current) { maxWidth.toPx() }
        val flick = with(LocalDensity.current) { 400.dp.toPx() }
        Box(
            Modifier
                .fillMaxSize()
                .offset { IntOffset(offset.roundToInt(), 0) }
                .background(background)
                .pointerInput(Unit) { detectTapGestures { } }
                .draggable(
                    enabled = enabled,
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        settling?.cancel()
                        offset = (offset + delta).coerceIn(0f, width)
                        farthest = max(farthest, offset)
                    },
                    onDragStopped = { velocity ->
                        val closing = swipeCloses(offset, farthest, width, velocity, flick)
                        farthest = 0f
                        settling?.cancel()
                        settling = scope.launch {
                            animate(offset, if (closing) width else 0f, animationSpec = tween(160)) { value, _ -> offset = value }
                            if (closing) {
                                close()
                                // 关闭可能被拦下来（例如先问要不要加入书架），页面还在就移回来
                                delay(500)
                                offset = 0f
                            }
                        }
                    },
                ),
        ) { content() }
    }
}

// ---------- 列表页 ----------

/** 圆屏列表页：上下边缘的条目自动缩小，右侧有弧形滚动条，表冠可滚动 */
@Composable
fun Page(
    title: String? = null,
    state: ScalingLazyListState = rememberScalingLazyListState(initialCenterItemIndex = 0),
    content: ScalingLazyListScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize().crownScroll(state),
            state = state,
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 30.dp, bottom = 46.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            autoCentering = null,
            rotaryScrollableBehavior = null,
        ) {
            if (title != null) item { PageTitle(title) }
            content()
        }
        ScrollArc(state)
    }
}

@Composable
fun ScrollArc(state: ScalingLazyListState) {
    val position by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val visible = info.visibleItemsInfo
            val total = info.totalItemsCount
            if (total == 0 || visible.isEmpty() || visible.size >= total) {
                null
            } else {
                val size = (visible.size.toFloat() / total).coerceIn(0.12f, 1f)
                val range = (total - visible.size).coerceAtLeast(1)
                size to (visible.first().index.toFloat() / range).coerceIn(0f, 1f) * (1f - size)
            }
        }
    }
    val (size, start) = position ?: return
    val color = WColors.text
    Canvas(Modifier.fillMaxSize()) {
        val stroke = 3.dp.toPx()
        val inset = 4.dp.toPx()
        val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
        val sweep = 36f
        val style = Stroke(stroke, cap = StrokeCap.Round)
        drawArc(color.copy(alpha = 0.2f), -sweep / 2, sweep, false, Offset(inset, inset), arcSize, style = style)
        drawArc(color.copy(alpha = 0.8f), -sweep / 2 + sweep * start, sweep * size, false, Offset(inset, inset), arcSize, style = style)
    }
}

@Composable
fun PageTitle(text: String) {
    Text(
        text,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 2.dp),
    )
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        color = WColors.accent,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, top = 6.dp),
    )
}

@Composable
fun Hint(text: String, color: Color = WColors.dim) {
    Text(
        text,
        color = color,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Card(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    color: Color = WColors.surface,
    padding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(color)
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick)
                } else {
                    Modifier
                },
            )
            .padding(padding),
    ) { content() }
}

@Composable
fun ItemCard(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    trailing: String? = null,
    selected: Boolean = false,
    titleColor: Color = WColors.text,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Card(
        modifier = if (selected) {
            Modifier.border(1.5.dp, WColors.accent, RoundedCornerShape(20.dp))
        } else {
            Modifier
        },
        onClick = onClick,
        onLongClick = onLongClick,
    ) {
        Row(Modifier.heightIn(min = 26.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(20.dp), tint = WColors.accent)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = titleColor, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = WColors.dim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(6.dp))
                Text(trailing, color = WColors.accent, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
fun ToggleCard(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Card(onClick = { onChange(!checked) }) {
        Row(Modifier.heightIn(min = 26.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = WColors.dim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            SwitchMark(checked)
        }
    }
}

@Composable
private fun SwitchMark(checked: Boolean) {
    Box(
        Modifier
            .size(34.dp, 20.dp)
            .clip(CircleShape)
            .background(if (checked) WColors.accent else WColors.track),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .padding(2.dp)
                .size(16.dp)
                .clip(CircleShape)
                .background(if (checked) WColors.onAccent else WColors.dim),
        )
    }
}

/** 左边点开详情，右边单独是开关，避免想看详情却误关 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SplitToggleCard(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(20.dp))
            .background(WColors.surface),
    ) {
        Column(
            Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                title,
                color = if (checked) WColors.text else WColors.dim,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = WColors.dim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(
            Modifier
                .width(56.dp)
                .fillMaxHeight()
                .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
            contentAlignment = Alignment.Center,
        ) { SwitchMark(checked) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RoundButton(
    icon: ImageVector,
    desc: String,
    size: Dp = 46.dp,
    filled: Boolean = false,
    label: String? = null,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    // 按钮下面的文字也能点，按下的水波只画在圆里
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier.combinedClickable(interaction, indication = null, enabled = enabled, onClick = onClick, onLongClick = onLongClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(if (filled) WColors.accent else WColors.surface)
                .indication(interaction, ripple()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                desc,
                Modifier.size(size * 0.48f),
                tint = when {
                    !enabled -> WColors.faint
                    filled -> WColors.onAccent
                    else -> WColors.text
                },
            )
        }
        if (label != null) {
            Text(label, fontSize = 10.sp, lineHeight = 13.sp, color = WColors.dim, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
fun ButtonRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.Top,
    ) { content() }
}

@Composable
fun ActionButton(text: String, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clip(CircleShape)
            .background(
                when {
                    !enabled -> WColors.surface
                    danger -> WColors.dangerSurface
                    else -> WColors.accent
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            color = when {
                !enabled -> WColors.faint
                danger -> WColors.error
                else -> WColors.onAccent
            },
        )
    }
}

/** 一行「名称  −  数值  ＋」 */
@Composable
fun StepperCard(title: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Card(padding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton("−", "减小$title", onMinus)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, color = WColors.dim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
                Text(value, fontSize = 15.sp, lineHeight = 19.sp, maxLines = 1)
            }
            StepButton("＋", "增大$title", onPlus)
        }
    }
}

@Composable
private fun StepButton(sign: String, desc: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(WColors.track)
            .clickable(onClickLabel = desc, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(sign, fontSize = 18.sp) }
}

// ---------- 弹出菜单 ----------

data class MenuEntry(val label: String, val danger: Boolean = false, val action: () -> Unit)

fun Overlays.menu(title: String?, items: List<MenuEntry>) = push { close ->
    Page(title) {
        items.forEach { entry ->
            item {
                ItemCard(entry.label, titleColor = if (entry.danger) WColors.error else WColors.text) {
                    close()
                    entry.action()
                }
            }
        }
    }
}

fun Overlays.confirm(text: String, yes: String = "确定", danger: Boolean = false, onYes: () -> Unit) = push { close ->
    Page {
        item { Spacer(Modifier.size(24.dp)) }
        item { Text(text, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) }
        item {
            ActionButton(yes, danger = danger) {
                close()
                onYes()
            }
        }
        item { ItemCard("取消") { close() } }
    }
}

fun <T> Overlays.pick(title: String, options: List<Pair<T, String>>, selected: T?, onPick: (T) -> Unit) = push { close ->
    Page(title) {
        options.forEach { (value, label) ->
            item {
                ItemCard(label, selected = value == selected) {
                    close()
                    onPick(value)
                }
            }
        }
    }
}
