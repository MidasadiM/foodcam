package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * 一整块纯黑遮罩，只在一个圆角矩形的位置挖个洞。
 *
 * 用在哪：相机页进滤镜选择态时，把取景框外面全压黑，只剩框里那块画面还亮着
 * ——画面看上去就"缩小"成了一块，用户的注意力全落在换滤镜上。
 *
 * 为什么不用四条黑边拼：框是 18dp 圆角的，四条边拼出来只有方角，
 * 四个角上会各漏出一小片没盖住的画面。这里用 EVEN_ODD 的 Path
 * （大矩形 + 圆角矩形相减）一次画完，挖的洞和描边的圆角严丝合缝。
 */
class RoundHoleMask @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val hole = RectF()
    private val path = Path()
    private var radius = 0f
    private var hasHole = false

    /** 挖洞的位置用本 View 自己的坐标（左上角为原点），半径跟着描边的圆角走。 */
    fun setHole(left: Float, top: Float, right: Float, bottom: Float, cornerRadius: Float) {
        if (right - left < 2f || bottom - top < 2f) {
            hasHole = false
        } else {
            hole.set(left, top, right, bottom)
            radius = cornerRadius
            hasHole = true
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!hasHole) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            return
        }
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        path.addRoundRect(hole, radius, radius, Path.Direction.CW)
        canvas.drawPath(path, paint)
    }
}
