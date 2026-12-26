package io.legado.app.watch

import androidx.compose.foundation.clickable
import android.text.method.PasswordTransformationMethod
import android.os.Build
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.ComponentDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.ColorUtils
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Abc
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.delay
import kotlin.math.sqrt

data class TextRequest(
    val title: String,
    val initial: String = "",
    /** 默认打开内置英文键盘（输入网址用） */
    val ascii: Boolean = false,
    val hint: String = "",
    /** 密码：不让输入法联想和记忆 */
    val password: Boolean = false,
    val onDone: (String) -> Unit,
)

/** 输入法可能在末尾带进换行 */
internal fun String.trimNewlines() = trim('\r', '\n')

/** 用户点「显示」后，密码过这么久又遮起来 */
private const val REVEAL = 5_000L

fun Overlays.input(req: TextRequest) = push { close -> TextInputScreen(req, close) }

/** 给不是 Compose 写的页面用：全屏弹出同一套输入界面 */
fun showTextInput(activity: Activity, req: TextRequest) {
    val dialog = ComponentDialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    val view = ComposeView(activity).apply {
        setContent {
            WatchTheme {
                SwipeToClose(onClose = dialog::dismiss) { TextInputScreen(req, dialog::dismiss) }
            }
        }
    }
    dialog.setContentView(view)
    dialog.window?.decorView?.tag = DialogWindows.OWN
    dialog.show()
}

private fun clipboardText(ctx: Context): String {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = cm.primaryClip ?: return ""
    return (0 until clip.itemCount).joinToString("") { clip.getItemAt(it).coerceToText(ctx)?.toString().orEmpty() }
}

@Composable
fun TextInputScreen(req: TextRequest, close: () -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(req.initial, TextRange(req.initial.length))) }
    var ascii by remember { mutableStateOf(req.ascii) }
    // 密码默认遮住，用户点了才显示一会儿
    var revealed by remember { mutableStateOf(false) }
    val masked = req.password && !revealed
    if (revealed) LaunchedEffect(Unit) {
        delay(REVEAL)
        revealed = false
    }
    val ctx = LocalContext.current

    /** 在光标处插入（系统输入法和内置键盘共用） */
    fun insert(s: String) {
        val t = value.text
        val start = value.selection.min.coerceIn(0, t.length)
        val end = value.selection.max.coerceIn(0, t.length)
        val nt = t.substring(0, start) + s + t.substring(end)
        value = TextFieldValue(nt, TextRange(start + s.length))
    }

    fun backspace() {
        val t = value.text
        val start = value.selection.min.coerceIn(0, t.length)
        val end = value.selection.max.coerceIn(0, t.length)
        value = when {
            start != end -> TextFieldValue(t.substring(0, start) + t.substring(end), TextRange(start))
            start > 0 -> TextFieldValue(t.substring(0, start - 1) + t.substring(start), TextRange(start - 1))
            else -> value
        }
    }

    fun paste() {
        val clip = clipboardText(ctx).let { if (req.password) it.trimNewlines() else it.trim() }
        if (clip.isEmpty()) ctx.toastOnUi("剪贴板是空的") else insert(clip)
    }

    fun submit() {
        req.onDone(value.text)
        close()
    }

    if (ascii) {
        AsciiLayout(
            req = req,
            text = value.text,
            masked = masked,
            onReveal = { revealed = !revealed },
            onKey = ::insert,
            onDelete = ::backspace,
            onClear = { value = TextFieldValue("") },
            onPaste = ::paste,
            onSystemKeyboard = { ascii = false },
            onCancel = close,
            onDone = ::submit,
        )
    } else {
        ImeLayout(
            req = req,
            value = value,
            masked = masked,
            onReveal = { revealed = !revealed },
            onValue = { value = it },
            onPaste = ::paste,
            onAscii = { ascii = true },
            onCancel = close,
            onDone = ::submit,
        )
    }
}

/** 系统输入法模式：输入框和按钮都放在圆屏中部，避开四角 */
@Composable
private fun ImeLayout(
    req: TextRequest,
    value: TextFieldValue,
    masked: Boolean,
    onReveal: () -> Unit,
    onValue: (TextFieldValue) -> Unit,
    onPaste: () -> Unit,
    onAscii: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(req.title, fontSize = 12.sp, color = WColors.accent, maxLines = 1)
        Spacer(Modifier.height(6.dp))
        ImeField(
            value = value,
            onValue = onValue,
            hint = req.hint,
            password = req.password,
            masked = masked,
            accent = WColors.accent.toArgb(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp, max = 110.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(WColors.surface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Rounded.Close, "取消", size = 34.dp, onClick = onCancel)
            RoundButton(Icons.Rounded.ContentPaste, "粘贴", size = 34.dp, onClick = onPaste)
            RoundButton(Icons.Rounded.Abc, "英文键盘", size = 34.dp, onClick = onAscii)
            if (req.password) RevealButton(masked, onReveal)
        }
        Spacer(Modifier.height(8.dp))
        RoundButton(Icons.Rounded.Check, "确定", size = 40.dp, filled = true, onClick = onDone)
    }
}

@Composable
private fun RevealButton(masked: Boolean, onReveal: () -> Unit) = RoundButton(
    if (masked) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
    if (masked) "显示密码" else "遮住密码",
    size = 34.dp,
    onClick = onReveal,
)

/** 能把「仅移动光标」也报出来的 EditText（TextWatcher 只管文字变化） */
private class ImeEditText(ctx: Context) : EditText(ctx) {
    // 父类构造期间就会回调 onSelectionChanged，此时字段还没初始化，所以用可空类型
    var onSelection: (() -> Unit)? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSelection?.invoke()
    }
}

/**
 * 系统输入法输入框：用原生 EditText 而不是 Compose BasicTextField。
 * 部分手表输入法删字发的是 DEL 按键事件，BasicTextField 处理按键删字后不把新文本 / 光标回报给输入法，
 * 输入法自己的预览一直显示删之前的内容；EditText 与输入法的交互和其他应用一致。
 */
@Composable
private fun ImeField(
    value: TextFieldValue,
    onValue: (TextFieldValue) -> Unit,
    hint: String,
    password: Boolean,
    masked: Boolean,
    accent: Int,
    modifier: Modifier,
) {
    val currentOnValue by rememberUpdatedState(onValue)
    val density = LocalDensity.current
    var view by remember { mutableStateOf<ImeEditText?>(null) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            ImeEditText(ctx).apply {
                background = null
                setPadding(0, 0, 0, 0)
                gravity = Gravity.TOP or Gravity.START
                setTextColor(WColors.text.toArgb())
                setHintTextColor(WColors.faint.toArgb())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                this.hint = hint
                highlightColor = ColorUtils.setAlphaComponent(accent, 0x66)
                // 安卓 9 不能在代码里换光标，用系统默认的
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    textCursorDrawable = GradientDrawable().apply {
                        setColor(accent)
                        setSize(with(density) { 2.dp.roundToPx() }, 0)
                    }
                }
                // 多行排版，但告诉输入法的类型不带 MULTI_LINE，输入法才显示「完成」键而不是换行
                isSingleLine = false
                setRawInputType(
                    if (password) {
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    } else {
                        InputType.TYPE_CLASS_TEXT
                    },
                )
                imeOptions = EditorInfo.IME_ACTION_DONE
                setText(value.text)
                setSelection(value.selection.min.coerceIn(0, length()), value.selection.max.coerceIn(0, length()))
                fun report() = currentOnValue(TextFieldValue(text.toString(), TextRange(selectionStart.coerceAtLeast(0), selectionEnd.coerceAtLeast(0))))
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) = report()
                })
                onSelection = ::report
                // 输入法「完成」：收起键盘，回到本页再点确定
                setOnEditorActionListener { v, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_DONE) {
                        ctx.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
                        true
                    } else {
                        false
                    }
                }
                view = this
            }
        },
        update = { et ->
            if (password) {
                val shown = et.transformationMethod !is PasswordTransformationMethod
                if (shown == masked) {
                    et.transformationMethod = if (masked) PasswordTransformationMethod.getInstance() else null
                }
            }
            // 粘贴 / 语音输入等从外部改了内容时同步进来；内容相同则不动，避免打断输入法的组字
            if (et.text.toString() != value.text) {
                et.setText(value.text)
            }
            val s = value.selection.min.coerceIn(0, et.length())
            val e = value.selection.max.coerceIn(0, et.length())
            if (et.selectionStart != s || et.selectionEnd != e) et.setSelection(s, e)
        },
    )
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        delay(250)
        view?.let { et ->
            et.requestFocus()
            ctx.getSystemService(InputMethodManager::class.java)?.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            view?.let { et -> ctx.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(et.windowToken, 0) }
        }
    }
}

/** 一行按键：label 为显示文字，weight 为相对宽度 */
private class K(
    val label: String,
    val weight: Float = 1f,
    val icon: ImageVector? = null,
    val dark: Boolean = false,
    val on: Boolean = false,
    val big: Boolean = false,
    val long: (() -> Unit)? = null,
    val tap: () -> Unit,
)

/** 直径 [d] 的圆屏上，离顶部 [y] 处能用的行宽 */
private fun chordAt(d: Dp, y: Dp): Dp {
    val r = d.value / 2
    val dy = y.value - r
    return (sqrt((r * r - dy * dy).coerceAtLeast(0f)) * 2 * 0.9f).dp
}

/** 从 [top] 开始、高 [height] 的一行按键，宽度取上下两边里窄的那个，整行都在圆内 */
@Composable
private fun KeyRow(d: Dp, top: Dp, height: Dp, keys: List<K>) {
    val w = minOf(chordAt(d, top), chordAt(d, top + height))
    Row(Modifier.fillMaxWidth().padding(top = top).height(height), horizontalArrangement = Arrangement.Center) {
        Row(Modifier.width(w).fillMaxHeight().padding(vertical = 1.5.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            keys.forEach { k -> KeyCell(k, Modifier.weight(k.weight), accent = WColors.accent) }
        }
    }
}

/**
 * 输入 1 到 [max] 的序号。手表上不用再点开系统输入法，也不会按到字母。
 * [shortcuts] 是数字键上面的快捷项，点了就关闭。
 */
fun Overlays.number(title: String, max: Int, unit: String, shortcuts: List<MenuEntry> = emptyList(), onDone: (Int) -> Unit) = push { close ->
    NumberScreen(title, max, unit, shortcuts, onDone, close)
}

/** 输入的序号；没填、不是数字或者超出范围是 null */
internal fun numberIn(text: String, max: Int): Int? = text.toIntOrNull()?.takeIf { it in 1..max }

@Composable
private fun NumberScreen(title: String, max: Int, unit: String, shortcuts: List<MenuEntry>, onDone: (Int) -> Unit, close: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val number = numberIn(text, max)
    val wrong = text.isNotEmpty() && number == null
    fun digits(range: String) = range.map { c ->
        K(c.toString(), big = true) { if (text.length < 7) text = (text + c).trimStart('0') }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val d = minOf(maxWidth, maxHeight)
        Column(Modifier.fillMaxWidth().padding(top = d * 0.07f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = 12.sp, lineHeight = 15.sp, color = WColors.accent, maxLines = 1)
            Text(
                text.ifEmpty { "–" } + " $unit",
                fontSize = 20.sp,
                lineHeight = 25.sp,
                color = if (wrong) WColors.error else WColors.text,
                maxLines = 1,
            )
            Text(if (wrong) "只有 1 – $max" else "1 – $max", fontSize = 11.sp, lineHeight = 14.sp, color = if (wrong) WColors.error else WColors.dim, maxLines = 1)
        }
        val row = d * 0.145f
        if (shortcuts.isNotEmpty()) {
            KeyRow(d, d * 0.31f, d * 0.115f, shortcuts.map { K(it.label, dark = true) { close(); it.action() } })
        }
        KeyRow(d, d * 0.435f, row, digits("12345"))
        KeyRow(d, d * 0.58f, row, digits("67890"))
        KeyRow(
            d, d * 0.725f, row,
            listOf(
                K("取消", icon = Icons.Rounded.Close, dark = true, tap = close),
                K("⌫", icon = Icons.AutoMirrored.Rounded.Backspace, dark = true, long = { text = "" }) { text = text.dropLast(1) },
                K("确定", 1.3f, icon = Icons.Rounded.Check) {
                    // 超出范围时留在这里改，不悄悄跳到别的地方
                    if (number != null) {
                        close()
                        onDone(number)
                    }
                },
            ),
        )
    }
}

/**
 * 内置英文键盘（全屏）。圆屏每一行可用宽度不同：按该行中心离圆心的距离算出弦长，
 * 行宽 = 弦长 × 0.9，所以不会被圆角挡住；所有行等高。
 */
@Composable
private fun AsciiLayout(
    req: TextRequest,
    text: String,
    masked: Boolean,
    onReveal: () -> Unit,
    onKey: (String) -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit,
    onPaste: () -> Unit,
    onSystemKeyboard: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    var page by remember { mutableStateOf(0) } // 0 小写 1 大写（只管下一个字母） 2 符号 3 大写锁定
    fun chars(s: String) = s.map { c ->
        K(c.toString()) {
            onKey(c.toString())
            if (page == 1 && c.isLetter()) page = 0
        }
    }
    val letters = when (page) {
        2 -> listOf("1234567890", "!@#$%^&*()", "~`=+[]{}|\\", ";:'\",<>?")
        1, 3 -> listOf("1234567890", "QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        else -> listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
    }
    val rows: List<List<K>> = listOf(
        chars(letters[0]),
        chars(letters[1]),
        chars(letters[2]),
        listOf(K(if (page == 3) "⇪" else "⇧", 1.4f, dark = true, on = page == 1 || page == 3) {
            // 按一下只大写一个字母，再按一下锁定
            page = when (page) {
                1 -> 3
                3 -> 0
                else -> 1
            }
        }) +
            chars(letters[3]) +
            listOf(K("⌫", 1.4f, icon = Icons.AutoMirrored.Rounded.Backspace, dark = true, long = onClear, tap = onDelete)),
        listOf(K(if (page == 2) "abc" else "#+=", 1.5f, dark = true) { page = if (page == 2) 0 else 2 }) +
            chars("-_./:") + listOf(K("空格", 2f, dark = true) { onKey(" ") }),
        listOf(
            K("取消", 1f, icon = Icons.Rounded.Close, dark = true, tap = onCancel),
            K("粘贴", 1f, icon = Icons.Rounded.ContentPaste, dark = true, tap = onPaste),
            K("系统键盘", 1f, icon = Icons.Rounded.Keyboard, dark = true, tap = onSystemKeyboard),
            K("确定", 1.3f, icon = Icons.Rounded.Check, tap = onDone),
        ),
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val d = minOf(maxWidth, maxHeight)
        val r = d / 2
        val fieldTop = d * 0.11f
        val fieldH = d * 0.15f
        val rowsTop = d * 0.28f
        val rowH = d * 0.103f
        // 输入框
        val fieldW = chordAt(d, fieldTop)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = fieldTop),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier
                    .width(fieldW)
                    .height(fieldH)
                    .clip(RoundedCornerShape(12.dp))
                    .background(WColors.surface)
                    .then(if (req.password) Modifier.clickable(onClickLabel = if (masked) "显示密码" else "遮住密码", onClick = onReveal) else Modifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    when {
                        text.isNotEmpty() && masked -> "•".repeat(text.length) + "▏"
                        text.isNotEmpty() -> "$text▏"
                        req.hint.isNotEmpty() -> req.hint
                        else -> req.title
                    },
                    Modifier.weight(1f).verticalScroll(rememberScrollState(Int.MAX_VALUE)),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (text.isEmpty()) WColors.faint else WColors.text,
                )
                if (req.password) {
                    Icon(
                        if (masked) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        if (masked) "显示密码" else "遮住密码",
                        Modifier.size(16.dp),
                        tint = WColors.dim,
                    )
                }
            }
        }

        // 键盘行
        rows.forEachIndexed { i, keys ->
            val top = rowsTop + rowH * i
            // 取该行离圆心更远的那条边计算弦长，保证整行都在圆内
            val edge = if (top + rowH / 2 > r) top + rowH else top
            val w = chordAt(d, edge)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = top)
                    .height(rowH),
                horizontalArrangement = Arrangement.Center,
            ) {
                Row(Modifier.width(w).fillMaxHeight().padding(vertical = 1.5.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    keys.forEach { k -> KeyCell(k, Modifier.weight(k.weight), accent = WColors.accent) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KeyCell(k: K, modifier: Modifier, accent: Color) {
    val primary = k.label == "确定" || k.on
    Box(
        modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(6.dp))
            .background(
                when {
                    primary -> accent
                    k.dark -> WColors.track
                    else -> WColors.surface
                },
            )
            .combinedClickable(onClick = k.tap, onLongClick = k.long),
        contentAlignment = Alignment.Center,
    ) {
        if (k.icon != null) {
            Icon(k.icon, k.label, Modifier.size(14.dp), tint = if (primary) WColors.onAccent else WColors.text)
        } else {
            Text(k.label, fontSize = if (k.big) 18.sp else if (k.label.length > 1) 10.sp else 13.sp, color = if (primary) WColors.onAccent else WColors.text, maxLines = 1)
        }
    }
}
