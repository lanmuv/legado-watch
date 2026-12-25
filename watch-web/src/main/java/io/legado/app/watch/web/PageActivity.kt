package io.legado.app.watch.web

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.ScreenLength

/**
 * 在手表上显示网页。网页放在圆里能完整看到的矩形区域，上面是标题，下面是返回和完成。
 * 点「完成」把当前网页的源码和 Cookie 交回腕上阅读。
 */
class PageActivity : Activity() {

    private var page: Page? = null
    private var request: PageRequest? = null
    private var canGoBack = false
    private lateinit var title: TextView
    private lateinit var backButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(Protocol.ID, -1)
        val request = WebService.opening.remove(id)
        if (request == null) {
            // 进程被系统回收过，原来的请求已经没了
            finish()
            return
        }
        this.request = request
        shown = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val size = resources.displayMetrics.widthPixels
        val height = resources.displayMetrics.heightPixels
        val bar = (height * BAR).toInt()
        val side = (size * (1 - VIEW_WIDTH) / 2).toInt()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val web = GeckoView(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1).apply { setMargins(side, bar, side, bar) })
        title = TextView(this).apply {
            text = request.title.ifEmpty { "正在打开…" }
            textSize = 12f
            setTextColor(0xFFA39C94.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(title, FrameLayout.LayoutParams((size * 0.5f).toInt(), bar, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val buttons = LinearLayout(this).apply { gravity = Gravity.CENTER }
        backButton = button("关闭", 0xFF1E1B18.toInt(), Color.WHITE) { onBackPressed() }
        buttons.addView(backButton)
        buttons.addView(button("完成", 0xFFFFB27A.toInt(), Color.BLACK) { complete() })
        root.addView(buttons, FrameLayout.LayoutParams(-1, bar, Gravity.BOTTOM))
        setContentView(root)

        val page = Page(this, request, background = false)
        this.page = page
        page.onTitle = { if (it.isNotBlank()) title.text = it }
        page.onError = { title.text = it }
        page.onBackState = {
            canGoBack = it
            backButton.text = if (it) "返回" else "关闭"
        }
        page.session.promptDelegate = Prompts(this)
        page.open()
        Engine.whenInstalled { if (!page.closed) web.setSession(page.session) }
    }

    private fun button(label: String, color: Int, textColor: Int, onClick: () -> Unit) = TextView(this).apply {
        val dp = resources.displayMetrics.density
        text = label
        textSize = 13f
        setTextColor(textColor)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = 40 * dp
            setColor(color)
        }
        setPadding((14 * dp).toInt(), (3 * dp).toInt(), (14 * dp).toInt(), (3 * dp).toInt())
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins((3 * dp).toInt(), 0, (3 * dp).toInt(), (3 * dp).toInt()) }
        setOnClickListener { onClick() }
    }

    private fun complete() {
        val page = page ?: return finish()
        page.eval(RenderJob.OUTER_HTML) { json, _ ->
            page.cookies { cookies ->
                request?.succeed(page.url, RenderJob.decode(json).orEmpty(), cookies, page.redirected)
                finish()
            }
        }
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (canGoBack) page?.session?.goBack() else finish()
    }

    /** 表冠滚动网页 */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return super.dispatchGenericMotionEvent(event)
        val scroll = event.getAxisValue(MotionEvent.AXIS_SCROLL).takeIf { it != 0f } ?: event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        scrollPage(-scroll * ViewConfiguration.get(this).scaledVerticalScrollFactor)
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_NAVIGATE_NEXT, KeyEvent.KEYCODE_SYSTEM_NAVIGATION_DOWN -> 1
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS, KeyEvent.KEYCODE_SYSTEM_NAVIGATION_UP -> -1
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) scrollPage(direction * 48 * resources.displayMetrics.density)
        return true
    }

    private fun scrollPage(px: Float) {
        page?.session?.panZoomController?.scrollBy(ScreenLength.zero(), ScreenLength.fromPixels(px.toDouble()))
    }

    override fun onDestroy() {
        // 没点完成就离开，也要答复，不然书源的脚本会一直等
        request?.fail(CANCELLED)
        page?.close()
        if (shown === this) shown = null
        super.onDestroy()
    }

    companion object {
        /** 网页区域占屏幕宽度的比例，和上下各留的比例 */
        const val VIEW_WIDTH = 0.86f
        private const val BAR = 0.15f
        const val CANCELLED = "cancelled"

        @SuppressLint("StaticFieldLeak") // 销毁时清空
        private var shown: PageActivity? = null
        val isOpen get() = shown != null

        fun closeRequest(id: Int) {
            shown?.takeIf { it.request?.id == id }?.finish()
        }
    }
}

/** 网页的提示、确认和下拉选择，用系统对话框显示 */
private class Prompts(private val activity: Activity) : GeckoSession.PromptDelegate {
    private fun <T : GeckoSession.PromptDelegate.BasePrompt> show(
        prompt: T,
        build: android.app.AlertDialog.Builder.(GeckoResult<GeckoSession.PromptDelegate.PromptResponse>) -> Unit,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        android.app.AlertDialog.Builder(activity)
            .setTitle(prompt.title)
            .apply { build(result) }
            .setOnDismissListener { if (!prompt.isComplete) result.complete(prompt.dismiss()) }
            .show()
        return result
    }

    override fun onAlertPrompt(session: GeckoSession, prompt: GeckoSession.PromptDelegate.AlertPrompt) =
        show(prompt) { setMessage(prompt.message).setPositiveButton("知道了", null) }

    override fun onButtonPrompt(session: GeckoSession, prompt: GeckoSession.PromptDelegate.ButtonPrompt) =
        show(prompt) { result ->
            setMessage(prompt.message)
            setPositiveButton("确定") { _, _ -> result.complete(prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE)) }
            setNegativeButton("取消") { _, _ -> result.complete(prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE)) }
        }

    override fun onTextPrompt(session: GeckoSession, prompt: GeckoSession.PromptDelegate.TextPrompt) =
        show(prompt) { result ->
            val input = android.widget.EditText(activity).apply { setText(prompt.defaultValue) }
            setMessage(prompt.message)
            setView(input as View)
            setPositiveButton("确定") { _, _ -> result.complete(prompt.confirm(input.text.toString())) }
        }

    override fun onChoicePrompt(session: GeckoSession, prompt: GeckoSession.PromptDelegate.ChoicePrompt) =
        show(prompt) { result ->
            // 分组下拉框的选项在里面一层
            val choices = prompt.choices.flatMap { it.items?.toList() ?: listOf(it) }.filterNot { it.disabled || it.separator }
            val labels = choices.map { it.label }.toTypedArray()
            if (prompt.type == GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE) {
                val picked = choices.map { it.selected }.toBooleanArray()
                setMultiChoiceItems(labels, picked) { _, i, on -> picked[i] = on }
                setPositiveButton("确定") { _, _ -> result.complete(prompt.confirm(choices.filterIndexed { i, _ -> picked[i] }.toTypedArray())) }
            } else {
                setSingleChoiceItems(labels, choices.indexOfFirst { it.selected }) { dialog, i ->
                    result.complete(prompt.confirm(choices[i]))
                    dialog.dismiss()
                }
            }
        }
}
