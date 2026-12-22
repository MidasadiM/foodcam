package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs

/**
 * 水平参考线：只管一个自由度——手机左右歪没歪。
 *
 * 俯仰（该放平还是抬到 45°）由 levelBadge 的读数和 CompositionOverlay 的引导框负责，
 * 这条线不掺和那件事。俯拍食物最常见的失误不是角度不到位，而是桌子明明该是平的，
 * 画面里却斜了两三度——那种歪靠眼睛看不出来，只能靠这个。
 *
 * 线以画幅框中心为轴倾斜：歪着的时候是半透明白色长线，摆正（±1.5° 内）就变短、变亮、
 * 转成品牌橙，形成"咔一下对上了"的反馈。
 *
 * 姿态数据来自 CameraActivity 的旋转传感器（同 levelListener），这里只负责画。
 */
class LevelLineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /**
     * 成片的「短边 / 长边」，和 CompositionOverlay 用同一套值。
     * 线会长在成片框的正中间，跟取景框一起变形。
     */
    var aspect: Float = 3f / 4f
        set(value) {
            val v = value.coerceIn(0.2f, 1f)
            if (abs(field - v) < 0.001f) return
            field = v
            invalidate()
        }

    /** 左右歪了几度，0 = 摆正。正负方向跟设备绕机身长轴的旋转一致。 */
    var roll: Float = 0f
        set(value) {
            if (abs(field - value) < 0.05f) return
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val onColor = ContextCompat.getColor(context, R.color.brand)
    private val offColor = 0x99FFFFFF.toInt()

    /** 差这么点就算对上了：再严就永远对不上，再松就看不出歪。 */
    private val hitDeg = 1.5f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (visibility != VISIBLE) return

        // 线和成片框同源：换个画幅，线的长度和中心跟着一起变
        val r = PhotoRect.fit(w, h, aspect)
        val cx = (r[0] + r[2]) / 2f
        val cy = (r[1] + r[3]) / 2f

        val hit = abs(roll) <= hitDeg
        // 摆正后线缩短，长度差本身就是"对上了"的信号。
        // 这里给的是半个长度（画的时候往两边各伸一半），总长 = 画幅宽 × 0.44 / 0.62。
        val half = (r[2] - r[0]) * if (hit) 0.22f else 0.31f

        paint.color = if (hit) onColor else offColor
        paint.strokeWidth = dp(if (hit) 2.2f else 1.5f)

        canvas.save()
        // 画面要跟着手机的滚动反向转回来，才看得出真实世界的水平在哪
        canvas.rotate(-roll, cx, cy)
        canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        canvas.restore()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}