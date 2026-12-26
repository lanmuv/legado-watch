package io.legado.app.watch

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.compose.ui.graphics.toArgb
import androidx.core.widget.NestedScrollView
import io.legado.app.R
import io.legado.app.ui.login.SourceLoginDialog
import io.legado.app.ui.widget.text.TextInputLayout

/**
 * 书源登录页的圆屏布局。
 *
 * 登录项由书源脚本动态生成，逻辑仍用 [SourceLoginDialog]，这里只换外壳：
 * 整页滚动、底部有大号确认键；点输入框进入全屏输入页，不在小输入框里直接打字。
 */
internal object WatchLogin {

    fun adapt(activity: Activity, fragment: SourceLoginDialog) {
        val window = fragment.dialog?.window ?: return
        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val root = fragment.view as? ViewGroup ?: return
        val flexbox = root.findViewById<ViewGroup>(R.id.flexbox) ?: return
        val scroll = flexbox.parent as? NestedScrollView ?: return // 已经换过
        val card = root.findViewById<LinearLayout>(R.id.vw_bg)
        val toolbar = root.findViewById<Toolbar>(R.id.tool_bar)

        // 原来点到卡片外面就关闭页面，圆屏上很容易误触
        root.setOnClickListener(null)
        root.isClickable = false
        root.setPadding(0, 0, 0, 0)
        root.setBackgroundColor(WColors.background.toArgb())
        card.background = null
        card.layoutParams = card.layoutParams.apply { height = MATCH_PARENT }
        toolbar.visibility = View.GONE
        scroll.layoutParams = scroll.layoutParams.apply { height = MATCH_PARENT }

        val size = activity.resources.displayMetrics.widthPixels
        val gap = (6 * systemDensity()).toInt()
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((size * 0.09f).toInt(), (size * 0.13f).toInt(), (size * 0.09f).toInt(), (size * 0.24f).toInt())
        }
        scroll.removeView(flexbox)
        scroll.addView(column, MATCH_PARENT, WRAP_CONTENT)

        fun menuAction(id: Int) {
            toolbar.menu.performIdentifierAction(id, 0)
        }

        column.addView(
            label(activity, toolbar.title?.toString().orEmpty(), 15f).apply {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(size / 10, 0, size / 10, gap)
            },
        )
        column.addView(flexbox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val submit = pill(activity, "确认登录", WColors.accent.toArgb(), WColors.onAccent.toArgb()) { menuAction(R.id.menu_ok) }
        val reason = label(activity, "", 12f).apply {
            setTextColor(WColors.error.toArgb())
            maxLines = 6
            visibility = View.GONE
        }
        // 书源的登录脚本可能要联网很久，按实际的开始和结束显示
        fragment.onLogging = { running, error ->
            submit.isEnabled = !running
            submit.alpha = if (running) 0.6f else 1f
            submit.text = if (running) "正在登录…" else if (error != null) "重试登录" else "确认登录"
            // 脚本出错时后面带着一大段源码，完整内容在日志里
            reason.text = error?.let { "没有登录成功：${it.lineSequence().first()}" }.orEmpty()
            reason.visibility = if (error == null) View.GONE else View.VISIBLE
        }
        column.addView(
            submit,
            row(gap * 2),
        )
        column.addView(reason, row(gap))
        val plain = WColors.surface.toArgb()
        column.addView(pill(activity, "查看登录信息", plain, WColors.text.toArgb()) { menuAction(R.id.menu_show_login_header) }, row(gap * 2))
        column.addView(pill(activity, "清除登录信息", plain, WColors.error.toArgb()) { menuAction(R.id.menu_del_login_header) }, row(gap))
        column.addView(pill(activity, "日志", plain, WColors.text.toArgb()) { menuAction(R.id.menu_log) }, row(gap))

        // 登录项会被脚本反复重建，跟着处理每个新加进来的输入框
        flexbox.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View) {
                child.post { adaptItem(activity, child) }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
        for (i in 0 until flexbox.childCount) adaptItem(activity, flexbox.getChildAt(i))
    }

    private fun adaptItem(activity: Activity, item: View) {
        if (item is TextView) {
            // 半宽按钮留白太多，四个字就被截成省略号
            val side = (4 * systemDensity()).toInt()
            item.setPadding(side, item.paddingTop, side, item.paddingBottom)
            item.maxLines = 2
        } else {
            redirectInput(activity, item)
        }
    }

    /** 邮箱、账号这类内容用中文输入法打，标点会变成全角，直接打开英文键盘 */
    private val asciiFields = Regex("邮箱|账号|帐号|手机|token|cookie|mail|user|key|url|网址|地址", RegexOption.IGNORE_CASE)

    @SuppressLint("ClickableViewAccessibility")
    private fun redirectInput(activity: Activity, item: View) {
        val edit = item.findViewById<EditText>(R.id.editText) ?: return
        edit.isFocusable = false
        edit.isFocusableInTouchMode = false
        val tap = GestureDetector(
            activity,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    val variation = edit.inputType and InputType.TYPE_MASK_VARIATION
                    val password = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    val title = (item as? TextInputLayout)?.hint?.toString().orEmpty()
                    showTextInput(
                        activity,
                        TextRequest(title, edit.text.toString(), ascii = password || asciiFields.containsMatchIn(title), password = password) {
                            // 输入法可能在末尾带进空格或换行，账号密码多一个字符就登不上
                            // 密码本身可以带空格，只去掉换行
                            edit.setText(if (password) it.trimNewlines() else it.trim())
                        },
                    )
                    return true
                }
            },
        )
        edit.setOnTouchListener { _, event ->
            tap.onTouchEvent(event)
            true
        }
    }

    private fun row(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top }

    internal fun label(activity: Activity, text: String, dp: Float) = TextView(activity).apply {
        this.text = text
        setTextColor(WColors.text.toArgb())
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp * systemDensity())
        gravity = Gravity.CENTER
        maxLines = 2
    }

    internal fun pill(activity: Activity, text: String, color: Int, textColor: Int, onClick: (TextView) -> Unit) =
        label(activity, text, 14f).apply {
            setTextColor(textColor)
            minHeight = (42 * systemDensity()).toInt()
            background = GradientDrawable().apply {
                cornerRadius = 21 * systemDensity()
                setColor(color)
            }
            setOnClickListener { onClick(this) }
        }
}
