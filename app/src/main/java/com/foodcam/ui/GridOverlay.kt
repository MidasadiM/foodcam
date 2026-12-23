package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/**
 * 取景三分构图线：只画在成片真实画幅内，不拦截触摸。
 *
 * 比例和 [CompositionOverlay] 用同一个 aspect（短边 / 长边），换 16:9 时线框也跟着变。
 */
class GridOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var aspect: Float = 3f / 4f
        set(value) {
            val v = value.coerceIn(0.2f, 0.98f)
            if (abs(field - v) < 0.001f) return
            field = v
            invalidate()
        }

    var linesEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
        color = 0x99F5F0E6.toInt()
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        color = 0x330B0907
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!linesEnabled) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = PhotoRect.fit(w, h, aspect)
        val frame = RectF(r[0], r[1], r[2], r[3])
        val len = min(frame.width(), frame.height())

        for (i in 1..2) {
            val x = frame.left + frame.width() * i / 3f
            canvas.drawLine(x, frame.top, x, frame.bottom, shadowPaint)
            canvas.drawLine(x, frame.top, x, frame.bottom, lightPaint)
            val y = frame.top + frame.height() * i / 3f
            canvas.drawLine(frame.left, y, frame.right, y, shadowPaint)
            canvas.drawLine(frame.left, y, frame.right, y, lightPaint)
        }
        // 线只到画幅边界，避免全屏比例下压到界面控件下面
        if (len <= 0f) return
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}