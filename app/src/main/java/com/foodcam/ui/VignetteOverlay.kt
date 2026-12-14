package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.hypot

/**
 * 取景器上的暗角层。
 *
 * 成片的暗角是在 ColorPipeline.apply() 里画的；预览只靠 RenderEffect 的
 * ColorMatrix，套不出暗角，所以八个滤镜在取景器里看着差不多。
 * 这里补一层，让预览和成片一致——渐变参数和 ColorPipeline.drawVignette 对齐。
 *
 * 位置不能直接按 View 的尺寸算：取景器里成片是按比例完整显示、上下留黑的，
 * 直接把暗角铺满整块 View 的话，多出来的黑边也一起吃暗角，预览看着比成片暗一圈。
 * 所以先算出成片在屏幕坐标里占的那块（PhotoRect），再按那块画。
 */
class VignetteOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var strength: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /**
     * 成片的「短边 / 长边」：4:3 是 0.75、16:9 是 0.5625、全屏跟着屏幕走。
     * 跟取景框同一个数，两层的边才对得上。
     */
    var aspect: Float = 3f / 4f
        set(value) {
            val v = value.coerceIn(0.2f, 0.98f)
            if (field == v) return
            field = v
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (strength <= 0.005f || width == 0 || height == 0) return

        val alpha = (255f * strength.coerceIn(0f, 1f) * 0.8f).toInt().coerceIn(0, 255)

        // 成片在取景器里占的那块，和构图框用的是同一个矩形
        val r = PhotoRect.fit(width.toFloat(), height.toFloat(), aspect)
        val left = r[0]
        val top = r[1]
        val photoW = r[2] - r[0]
        val photoH = r[3] - r[1]
        val radius = hypot(photoW, photoH) * 0.55f

        paint.shader = RadialGradient(
            left + photoW / 2f,
            top + photoH / 2f,
            radius,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(alpha, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(left, top, left + photoW, top + photoH, paint)
    }
}
