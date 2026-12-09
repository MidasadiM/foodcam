package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/**
 * 只让文字侧躺，胶囊本身不转。
 *
 * 拍摄页横屏时要把角落控件"躺"过来，但直接把 View.rotation 设成 90° 会把背景一起转，
 * 一个 96×36 的胶囊就变成 36×96 的竖条，挂在屏幕左上方很怪。
 * 改成在 onDraw 里转画布：背景（View 的底图）照旧横着，只有文字绕自身中心转。
 */
class RotatingLabel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    /** 0 = 正常，90 = 字侧躺。只影响文字，不影响外框和布局。 */
    var glyphRotation: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (glyphRotation == 0f) {
            super.onDraw(canvas)
            return
        }
        canvas.save()
        canvas.rotate(glyphRotation, width / 2f, height / 2f)
        super.onDraw(canvas)
        canvas.restore()
    }
}
