package io.legado.app.watch

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb

/**
 * 书源脚本的长提示。书源常把账号信息、设置结果拼成十几行用 toast 弹出来，
 * 圆屏上放不下，几秒后又自动消失，所以改成可以滚动、手动关闭的页面。
 */
internal object WatchNotice {

    private var dialog: Dialog? = null
    private var body: TextView? = null

    fun show(activity: Activity, title: String, text: String) {
        // 连着来的提示只留最后一条
        body?.takeIf { dialog?.isShowing == true }?.let {
            it.text = text
            (it.parent.parent as ScrollView).scrollTo(0, 0)
            return
        }
        val size = activity.resources.displayMetrics.widthPixels
        val gap = (8 * systemDensity()).toInt()
        val content = WatchLogin.label(activity, text, 13f).apply {
            maxLines = Int.MAX_VALUE
            setLineSpacing(0f, 1.15f)
            gravity = Gravity.START
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((size * 0.12f).toInt(), (size * 0.13f).toInt(), (size * 0.12f).toInt(), (size * 0.22f).toInt())
            addView(
                WatchLogin.label(activity, title, 13f).apply {
                    setTextColor(WColors.accent.toArgb())
                    setPadding(size / 10, 0, size / 10, gap)
                },
            )
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val window = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        column.addView(
            WatchLogin.pill(activity, "知道了", WColors.accent.toArgb(), WColors.onAccent.toArgb()) { window.dismiss() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap * 2 },
        )
        window.window?.setBackgroundDrawable(ColorDrawable(WColors.background.toArgb()))
        window.setContentView(ScrollView(activity).apply { addView(column, MATCH_PARENT, WRAP_CONTENT) })
        window.setOnDismissListener {
            if (dialog === window) {
                dialog = null
                body = null
            }
        }
        window.show()
        window.window?.let { LegacyScreenAdapter.attachCallback(activity, it) }
        dialog = window
        body = content
    }
}

/** 超过这个长度，普通提示就看不全 */
internal fun isLongNotice(text: String): Boolean = text.length > 90 || text.count { it == '\n' } >= 5

/** 去掉书源用来画表格的线条和对齐用的空白，圆屏一行放不下这些 */
internal fun cleanNotice(raw: String): String = raw.lineSequence()
    .map { line -> line.replace(BLANKS, " ").trim() }
    .filter { line -> line.isNotEmpty() && line.any { it !in '\u2500'..'\u257F' && it != ' ' } }
    .joinToString("\n")

private val BLANKS = Regex("[\\s\\u3000\\u00A0]+")
