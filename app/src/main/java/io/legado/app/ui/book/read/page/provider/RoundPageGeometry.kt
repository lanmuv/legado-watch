package io.legado.app.ui.book.read.page.provider

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 圆屏正文几何：每一行的可用宽度等于该行所在高度的弦长。
 *
 * 坐标约定与 [TextChapterLayout] 一致：行的 y 相对正文区域顶部（不含 [paddingTop]）。
 *
 * @param viewSize 圆屏直径（px）
 * @param edge 文字离屏幕边缘至少留出的距离（px）
 */
class RoundPageGeometry(
    viewSize: Int,
    private val edge: Int,
    private val paddingLeft: Int,
    private val paddingTop: Int,
    private val visibleWidth: Int,
    private val visibleHeight: Int,
) {
    private val radius = viewSize / 2f

    /** 高度在 [top] 到 [top]+[height] 之间的内容，左右两侧各要让出多少（相对 [paddingLeft]） */
    fun insetAt(top: Float, height: Float): Int {
        val y = paddingTop + top
        val dy = max(abs(y - radius), abs(y + height - radius))
        val r = radius - edge
        val halfChord = if (dy >= r) 0f else sqrt(r * r - dy * dy)
        val inset = ceil(radius - halfChord).toInt() - paddingLeft
        // 至少留四分之一宽，极端参数下也不会出现宽度为 0 的行
        return inset.coerceIn(0, visibleWidth * 3 / 8)
    }

    /**
     * 一段文字从 [startY] 开始排时各行的缩进量，换页规则与
     * [TextChapterLayout] 的 prepareNextPageIfNeed 相同：放不下就从下一页顶部继续。
     */
    inner class LineInsets(
        startY: Float,
        private val textHeight: Float,
        private val lineSpacing: Float,
    ) {
        private val insets = ArrayList<Int>()
        private var nextY = startY

        operator fun get(line: Int): Int {
            while (insets.size <= line) {
                if (nextY + textHeight > visibleHeight) nextY = 0f
                insets.add(insetAt(nextY, textHeight))
                nextY += textHeight * lineSpacing
            }
            return insets[line]
        }

        fun widthOf(line: Int): Int = visibleWidth - 2 * get(line)
    }

    /**
     * 把宽高为 [width]×[height] 的图片等比缩小到能放进圆里（居中放置时四角不出圆）。
     */
    fun fitImage(width: Int, height: Int): Pair<Int, Int> {
        val diagonal = sqrt(width.toFloat() * width + height.toFloat() * height)
        val limit = 2 * (radius - edge)
        if (diagonal <= limit) return width to height
        val scale = limit / diagonal
        return max(1, (width * scale).toInt()) to max(1, (height * scale).toInt())
    }

    companion object {
        /** 首行弦长至少占直径的比例，决定正文上下边距 */
        private const val MIN_CHORD_RATIO = 0.52f

        /** 正文区域离屏幕顶/底的距离：再往外弦太短，留给时间和进度 */
        fun verticalPadding(viewSize: Int, edge: Int): Int {
            val radius = viewSize / 2f
            val r = radius - edge
            val halfChord = viewSize * MIN_CHORD_RATIO / 2
            return ceil(radius - sqrt(r * r - halfChord * halfChord)).toInt()
        }
    }
}
