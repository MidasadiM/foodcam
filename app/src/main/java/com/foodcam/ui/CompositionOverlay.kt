package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs
import kotlin.math.min

/**
 * 构图引导框。
 *
 * 三种模板：
 * - 俯拍：九宫格 + 外框，用来摆盘
 * - 斜拍：外框 + 一条 45° 斜线，用来找那个"看得到侧面"的角度
 * - 特写：小方框，让主体填满它
 *
 * 框的颜色跟着俯角走：角度到位就是暖橙，没到位是半透明白。
 * 角度从 CameraActivity 的旋转传感器来，不测距离——靠框的大小提示远近。
 */
class CompositionOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode(val labelRes: Int, val targetTilt: Int) {
        NONE(R.string.compose_off, -1),
        FLAT(R.string.compose_flat, 0),
        ANGLE(R.string.compose_angle, 45),
        CLOSE(R.string.compose_close, -1);

        fun next(): Mode = when (this) {
            NONE -> FLAT
            FLAT -> ANGLE
            ANGLE -> CLOSE
            CLOSE -> NONE
        }
    }

    var mode: Mode = Mode.NONE
        set(value) {
            field = value
            invalidate()
        }

    /** 当前俯角（0 = 平视，90 = 垂直往下）。 */
    var tilt: Double = 0.0
        set(value) {
            if (abs(field - value) < 0.5) return
            field = value
            invalidate()
        }

    /**
     * 成片的「短边 / 长边」，0.75 = 4:3、0.5625 = 16:9、0.46 左右是全屏。
     * 框的形状跟着它走，用户选的什么比例，框就是什么比例。
     */
    var aspect: Float = 3f / 4f
        set(value) {
            val v = value.coerceIn(0.2f, 0.98f)
            if (abs(field - v) < 0.001f) return
            field = v
            invalidate()
        }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }

    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        strokeCap = Paint.Cap.ROUND
    }

    private val onColor = ContextCompat.getColor(context, R.color.brand)
    private val offColor = 0xB3FFFFFF.toInt()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == Mode.NONE) return

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val portrait = h > w
        val short = min(w, h)

        // 框按照片比例画（用户选的 4:3 / 16:9 / 全屏），特写是正方形小框
        val frameW: Float
        val frameH: Float
        when {
            mode == Mode.CLOSE -> {
                frameW = short * 0.5f
                frameH = frameW
            }
            portrait -> {
                frameW = short * 0.78f
                frameH = frameW / aspect
            }
            else -> {
                frameH = short * 0.78f
                frameW = frameH / aspect
            }
        }

        // 比例特别竖（比如全屏在超长屏上）时框会伸出屏幕，等比缩回来看得见整圈
        val fit = min(1f, min(w / frameW, h / frameH))
        val fitW = frameW * fit
        val fitH = frameH * fit

        val frame = RectF(
            (w - fitW) / 2f,
            (h - fitH) / 2f,
            (w + fitW) / 2f,
            (h + fitH) / 2f
        )

        val hit = mode.targetTilt >= 0 && abs(tilt - mode.targetTilt) <= 5.0
        val color = if (hit) onColor else offColor
        linePaint.color = color
        cornerPaint.color = color

        canvas.drawRect(frame, linePaint)
        drawCorners(canvas, frame)

        when (mode) {
            Mode.FLAT -> drawGrid(canvas, frame)
            Mode.ANGLE -> drawAngleHint(canvas, frame)
            else -> Unit
        }
    }

    private fun drawCorners(canvas: Canvas, frame: RectF) {
        val len = min(frame.width(), frame.height()) * 0.1f
        val l = frame.left
        val t = frame.top
        val r = frame.right
        val b = frame.bottom

        canvas.drawLine(l, t, l + len, t, cornerPaint)
        canvas.drawLine(l, t, l, t + len, cornerPaint)
        canvas.drawLine(r, t, r - len, t, cornerPaint)
        canvas.drawLine(r, t, r, t + len, cornerPaint)
        canvas.drawLine(l, b, l + len, b, cornerPaint)
        canvas.drawLine(l, b, l, b - len, cornerPaint)
        canvas.drawLine(r, b, r - len, b, cornerPaint)
        canvas.drawLine(r, b, r, b - len, cornerPaint)
    }

    private fun drawGrid(canvas: Canvas, frame: RectF) {
        val thin = Paint(linePaint).apply {
            strokeWidth = dp(0.8f)
            alpha = 80
        }
        for (i in 1..2) {
            val x = frame.left + frame.width() * i / 3f
            canvas.drawLine(x, frame.top, x, frame.bottom, thin)
            val y = frame.top + frame.height() * i / 3f
            canvas.drawLine(frame.left, y, frame.right, y, thin)
        }
    }

    /** 一条对角线，提示 45° 斜拍时画面里该有的斜度。 */
    private fun drawAngleHint(canvas: Canvas, frame: RectF) {
        val thin = Paint(linePaint).apply {
            strokeWidth = dp(0.8f)
            alpha = 80
        }
        canvas.drawLine(frame.left, frame.bottom, frame.right, frame.top, thin)
        val mid = frame.top + frame.height() / 2f
        canvas.drawLine(frame.left, mid, frame.right, mid, thin)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
