package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs
import kotlin.math.min

/**
 * 二维调色板（一颗方块色板，不是一个点阵背景 + 两条滑条）。
 *
 * 交互口径抄的是 OPPO LUMO 调色盘 / iPhone 那颗调色盘：
 * 一个方块，里面一颗可拖的点，左右滑调色彩（饱和度），上下滑调影调（明暗/对比），
 * 十字轴是中性位置，中心那颗点 = 一点不动。
 *
 * 坐标约定：valueX ∈ [-1, 1] 右为正（加饱和），valueY ∈ [-1, 1] 上为正（提影调）。
 * 这里只负责画和接手指，真正落到参数上由外面换算（×100 即显示刻度）。
 */
class TonePadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 拖动过程中持续回调，用于实时改预览。 */
    var onChanged: ((x: Float, y: Float) -> Unit)? = null

    /** 手指抬起，用于补最后一帧 + 触感。 */
    var onSettled: (() -> Unit)? = null

    private var valueX = 0f
    private var valueY = 0f

    private val density = resources.displayMetrics.density
    private val padRadius = 10f * density
    private val dotSize = 2.6f * density
    private val axisDotSize = 3.2f * density
    private val markerSize = 13f * density
    private val markerStroke = 1.6f * density
    private val markerDot = 4.6f * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_raised)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = markerStroke
    }
    private val markerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val dotDim = 0x2EFFFFFF
    private val dotAxis = 0x7AFFFFFF
    private val card = RectF()
    private val markerRect = RectF()

    /** 点阵的绘图区（不含内边距），也决定手指到数值的映射范围。 */
    private var latticeLeft = 0f
    private var latticeTop = 0f
    private var latticeWidth = 0f
    private var latticeHeight = 0f
    private var spacing = 0f

    fun setValue(x: Float, y: Float) {
        valueX = x.coerceIn(-1f, 1f)
        valueY = y.coerceIn(-1f, 1f)
        invalidate()
    }

    fun valueX(): Float = valueX

    fun valueY(): Float = valueY

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutLattice(w.toFloat(), h.toFloat())
    }

    private fun layoutLattice(w: Float, h: Float) {
        // 点阵 11 列 × 9 行（和 OPPO 那颗一样），格子用正方形，
        // 取两个方向都能塞下的边长，整体居中。
        val availableW = w - 2 * padRadius
        val availableH = h - 2 * padRadius
        spacing = min(availableW / (COLS - 1), availableH / (ROWS - 1))
        latticeWidth = spacing * (COLS - 1)
        latticeHeight = spacing * (ROWS - 1)
        latticeLeft = (w - latticeWidth) / 2f
        latticeTop = (h - latticeHeight) / 2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (latticeWidth <= 0f) layoutLattice(width.toFloat(), height.toFloat())

        card.set(0.5f, 0.5f, width - 0.5f, height - 0.5f)
        canvas.drawRoundRect(card, padRadius, padRadius, fill)

        val midCol = COLS / 2
        val midRow = ROWS / 2
        for (row in 0 until ROWS) {
            for (col in 0 until COLS) {
                val cx = latticeLeft + col * spacing
                val cy = latticeTop + row * spacing
                val onAxis = col == midCol || row == midRow
                dot.color = if (onAxis) dotAxis else dotDim
                val half = (if (onAxis) axisDotSize else dotSize) / 2f
                canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, half * 0.35f, half * 0.35f, dot)
            }
        }

        // 当前值：十字轴上的那颗点，横轴往右是加饱和，纵轴往上是提影调
        val px = latticeLeft + (latticeWidth / 2f) + valueX * (latticeWidth / 2f)
        val py = latticeTop + (latticeHeight / 2f) - valueY * (latticeHeight / 2f)
        val half = markerSize / 2f
        markerRect.set(px - half, py - half, px + half, py + half)
        marker.color = ContextCompat.getColor(context, R.color.brand)
        canvas.drawRoundRect(markerRect, half * 0.3f, half * 0.3f, marker)
        markerFill.color = ContextCompat.getColor(context, R.color.brand)
        canvas.drawCircle(px, py, markerDot / 2f, markerFill)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                moveTo(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                moveTo(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                onSettled?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun moveTo(x: Float, y: Float) {
        if (latticeWidth <= 0f) return
        val halfW = latticeWidth / 2f
        val halfH = latticeHeight / 2f
        val nx = ((x - (latticeLeft + halfW)) / halfW).coerceIn(-1f, 1f)
        val ny = (((latticeTop + halfH) - y) / halfH).coerceIn(-1f, 1f)
        // 手指在原地抖两下不值得重画，也没必要回调
        if (abs(nx - valueX) < 0.004f && abs(ny - valueY) < 0.004f) return
        valueX = nx
        valueY = ny
        invalidate()
        onChanged?.invoke(valueX, valueY)
    }

    private companion object {
        const val COLS = 11
        const val ROWS = 9
    }
}
