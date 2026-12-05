package com.foodcam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.hypot

/**
 * 调色的全部算法都在这里，纯 Bitmap 进出，不依赖 Context，方便单测和对拍。
 *
 * 只做三件事 + 一个暗角：
 *   色温：R/B 通道反向增益，正数偏暖
 *   饱和：ColorMatrix.setSaturation
 *   对比：线性缩放 + 平移，围绕中灰 127.5
 *   暗角：径向渐变，边缘压暗
 *
 * 没有曲线、没有局部调整。这些留给以后的 3D LUT。
 */
object ColorPipeline {

    /** warmth: -1..1（只往暖调走）；saturation/contrast: 1.0 = 不变；vignette: 0..1 */
    data class Adjust(
        val warmth: Float,
        val saturation: Float,
        val contrast: Float,
        val vignette: Float
    )

    /**
     * 按强度把目标参数往中性拉。
     * strength = 0 完全原图，1 完全目标。滑杆就是调这个。
     */
    fun blend(target: Adjust, strength: Float): Adjust {
        val t = strength.coerceIn(0f, 1f)
        return Adjust(
            warmth = target.warmth * t,
            saturation = 1f + (target.saturation - 1f) * t,
            contrast = 1f + (target.contrast - 1f) * t,
            vignette = target.vignette * t
        )
    }

    fun matrixOf(adjust: Adjust): ColorMatrix {
        val result = ColorMatrix()
        val step = ColorMatrix()

        // 1. 色温：暖 = 抬红压蓝
        val warm = adjust.warmth.coerceIn(-1f, 1f)
        val red = 1f + warm * 0.12f
        val blue = 1f - warm * 0.12f
        step.setScale(red, 1f, blue, 1f)
        result.postConcat(step)

        // 2. 饱和度
        step.setSaturation(adjust.saturation.coerceIn(0f, 2f))
        result.postConcat(step)

        // 3. 对比度：绕中灰缩放。
        // ColorMatrix 没有 postTranslate，平移那一列要直接改数组：
        // 4x5 矩阵的第 5 列（下标 4 / 9 / 14 / 19）就是 RGB 的偏移量。
        val c = adjust.contrast.coerceIn(0.5f, 1.5f)
        val shift = (1f - c) * 127.5f
        step.setScale(c, c, c, 1f)
        val array = step.getArray()
        array[4] = shift
        array[9] = shift
        array[14] = shift
        step.set(array)
        result.postConcat(step)

        return result
    }

    /** 应用到新 Bitmap，原图不动。 */
    fun apply(source: Bitmap, adjust: Adjust): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(matrixOf(adjust))
        canvas.drawBitmap(source, 0f, 0f, paint)

        if (adjust.vignette > 0.005f) {
            drawVignette(canvas, out.width, out.height, adjust.vignette)
        }
        return out
    }

    private fun drawVignette(canvas: Canvas, width: Int, height: Int, strength: Float) {
        val alpha = (255f * strength.coerceIn(0f, 1f) * 0.8f).toInt().coerceIn(0, 255)
        val cx = width / 2f
        val cy = height / 2f
        val radius = hypot(width.toFloat(), height.toFloat()) * 0.55f

        val gradient = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(alpha, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = gradient
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}
