package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.foodcam.R
import kotlin.math.roundToInt

/**
 * 「风格强度」滑条：OPPO 调色盘下面那一条。
 *
 * 一条细胶囊，左淡右浓，白色圆点就是当前值——和系统相机 / OPPO 那条一个样子，
 * 不用 SeekBar：SeekBar 自带的内边距和 thumb 尺寸在各家 ROM 上都不一样，
 * 这条只有 10dp 高，交给它画会溢出。
 *
 * 值取 0..100，0 = 不用这个滤镜，100 = 滤镜满强度。
 */
class StrengthBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 拖动过程中持续回调。 */
    var onChanged: ((value: Int) -> Unit)? = null

    /** 手指抬起，用来补最后一帧 + 触感。 */
    var onSettled: (() -> Unit)? = null

    var value: Int = 100
        private set

    private val density = resources.displayMetrics.density
    private val knobRadius = 6.5f * density
    private val trackHeight = 6f * density

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }
    private val knobShade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x40000000
    }
    private val rect = RectF()

    private val faint = context.getColor(R.color.divider)
    private val bright = context.getColor(R.color.text_primary)

    init {
        isClickable = true
        isFocusable = true
    }

    /** 外部回填（重置、换档、转屏后重排），不回调，避免自己触发自己。 */
    fun setValue(newValue: Int) {
        value = newValue.coerceIn(0, 100)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cy = height / 2f
        val left = knobRadius
        val right = width - knobRadius
        if (right <= left) return

        rect.set(left, cy - trackHeight / 2f, right, cy + trackHeight / 2f)
        track.shader = LinearGradient(
            left, cy, right, cy, faint, bright, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, trackHeight / 2f, trackHeight / 2f, track)
        track.shader = null

        val x = left + (right - left) * (value / 100f)
        canvas.drawCircle(x, cy + 1f, knobRadius, knobShade)
        canvas.drawCircle(x, cy, knobRadius, knob)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                moveTo(event.x)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                moveTo(event.x)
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

    private fun moveTo(x: Float) {
        val left = knobRadius
        val right = width - knobRadius
        if (right <= left) return
        val next = (((x - left) / (right - left)) * 100f).roundToInt().coerceIn(0, 100)
        if (next == value) return
        value = next
        invalidate()
        onChanged?.invoke(next)
    }
}
