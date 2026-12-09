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
 * 位置不能直接按 View 的尺寸算：取景是拿成片中心裁一刀铺满屏幕的（20:9 的屏配 4:3 的
 * 成片），按屏幕比例画的话暗角圈在小框上，预览看着比成片暗一圈。
 * 所以先按 4:3 反推成片在屏幕坐标里占的那块，再按那块画。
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

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (strength <= 0.005f || width == 0 || height == 0) return

        val alpha = (255f * strength.coerceIn(0f, 1f) * 0.8f).toInt().coerceIn(0, 255)

        // 相机成片是 4:3；竖屏时在屏幕坐标里是 3:4
        val photoAspect = if (height >= width) 3f / 4f else 4f / 3f
        val photoW: Float
        val photoH: Float
        if (width.toFloat() / height < photoAspect) {
            // 屏比成片窄：高度撑满，左右两边溢出屏幕外
            photoH = height.toFloat()
            photoW = photoH * photoAspect
        } else {
            photoW = width.toFloat()
            photoH = photoW / photoAspect
        }
        val left = (width - photoW) / 2f
        val top = (height - photoH) / 2f
        val radius = hypot(photoW, photoH) * 0.55f

        paint.shader = RadialGradient(
            width / 2f,
            height / 2f,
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
